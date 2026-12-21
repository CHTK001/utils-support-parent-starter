package com.chua.common.support.network.server.filter;

import com.chua.common.support.network.server.handler.ServerHandler;
import com.chua.common.support.network.server.handler.ReactiveServerHandler;
import com.chua.common.support.network.server.request.ServerRequest;
import com.chua.common.support.network.server.response.ServerResponse;
import com.chua.common.support.utils.ThreadUtils;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import com.chua.common.support.utils.CollectionUtils;

/**
 * 榛樿鍝嶅簲寮忚繃婊ゅ櫒閾惧疄鐜般€? *
 * <p>鎸夐『搴忓紓姝ユ墽琛屾墍鏈夊尮閰嶇殑杩囨护鍣紝鏈€缁堣皟鐢ㄧ洰鏍囧鐞嗗櫒銆? * 姣忎釜 {@link ReactiveServerFilter} 閫氳繃璋冪敤 {@link ReactiveFilterChain#doFilter} 鏀捐銆?/p>
 *
 * <p>杩囨护鍣ㄦ墽琛岄€昏緫锛? * <ol>
 *   <li>璺緞鍖归厤妫€鏌ワ細{@link ReactiveServerFilter#supportPath()} 涓嶄负绌烘椂锛? *       浠呭綋璇锋眰璺緞鍖归厤鏃舵墠鎵ц璇ヨ繃婊ゅ櫒</li>
 *   <li>鎵ц杩囨护鍣?{@link ReactiveServerFilter#doFilter} 骞剁瓑寰呭叾瀹屾垚</li>
 *   <li>鍏ㄩ儴杩囨护鍣ㄦ墽琛屽畬姣曞悗锛岃皟鐢ㄧ洰鏍囧鐞嗗櫒 {@link ServerHandler#handle}</li>
 * </ol></p>
 *
 * <p>閾捐矾鐩戝惉鍣細鑻ヨ姹備笂鎸傝浇浜?{@code _chainListeners}锛堢敱 {@link TracingServerFilter}
 * 鍐欏叆锛夛紝姣忎釜杩囨护鍣ㄦ墽琛屽墠鍚庝細鍥炶皟 {@link FilterChainListener}锛涙湭鎸傝浇鏃跺彧澶氫竴娆¤姹? * 灞炴€ц鍙栵紝涓嶄骇鐢熷洖璋冨紑閿€銆?/p>
 *
 * @author CH
 * @since 2026/07/16
 */
@Slf4j
public class DefaultReactiveFilterChain implements ReactiveFilterChain {

    /**
     * 杩囨护鍣ㄩ摼鐩戝惉鍣ㄥ湪璇锋眰涓婄殑灞炴€ч敭锛堢敱 {@link TracingServerFilter} 鍐欏叆锛夈€?     */
    private static final String LISTENERS_KEY = "_chainListeners";

    /**
     * 鍏变韩鐨勩€屽凡瀹屾垚銆嶄俊鍙枫€?     *
     * <p>鍚屾杩囨护鍣ㄤ笌鍚屾 handler 鏄父鎬侊紝姣忎釜璇锋眰銆佹瘡涓€姝ユ斁琛岄兘浼氳繑鍥炰竴涓畬鎴愭€侊紱
     * 姣忔 {@code CompletableFuture.completedFuture(null)} 閮借鏂板垎閰嶄竴涓璞★紝
     * 瀹炴祴鍗犲叏閮ㄧ敵璇风殑 8.5%锛堢櫨涓囩骇 QPS 涓嬫槸绾?GC 璐熸媴锛夈€傚畬鎴愭€佷笉鍙啀鍙橈紝
     * 鍥犳鍏ㄨ繘绋嬪叡浜竴涓疄渚嬪嵆鍙細璋冪敤鏂瑰彧鍋?{@code whenComplete}/{@code join}锛?     * 涓よ€呴兘涓嶄細淇敼璇ュ疄渚嬨€?/p>
     */
    private static final CompletableFuture<Void> COMPLETED = CompletableFuture.completedFuture(null);

    /**
     * 鍝嶅簲寮忚繃婊ゅ櫒鍒楄〃
     */
    private final List<ReactiveServerFilter> filters;

    /**
     * 鐩爣澶勭悊鍣紙杩囨护鍣ㄩ摼鏈锛?     */
    private final ServerHandler handler;

    /**
     * 褰撳墠鎵ц绱㈠紩
     */
    private int index;

    /**
     * 褰撳墠璇锋眰鐨勯摼璺洃鍚櫒锛堟儼鎬цВ鏋愪竴娆★級銆?     *
     * <p>閾惧璞℃湰韬瘡璇锋眰鏂板缓锛堟父鏍囨槸璇锋眰绾х姸鎬侊級锛屽洜姝ゅ湪閾惧疄渚嬪唴缂撳瓨鐩戝惉鍣?     * 涓嶄細璺ㄨ姹備覆鎵帮紱鏃у疄鐜板湪姣忎釜杩囨护鍣ㄦ閲嶅璇讳竴娆¤姹傚睘鎬э紝閾句笂鏈?N 涓?     * 杩囨护鍣ㄥ氨澶氬仛 N-1 娆″搱甯屾煡鎵俱€?/p>
     */
    private List<FilterChainListener> resolvedListeners;

    /**
     * 鏄惁宸茶В鏋愯繃閾捐矾鐩戝惉鍣ㄣ€?     */
    private boolean listenersResolved;

    /**
     * 鍚屾杩囨护鍣ㄦ斁琛屾椂鐨勪笅娓稿畬鎴愪俊鍙锋殏瀛樻Ы锛堟瘡璇锋眰鏂板缓閾惧璞★紝鏃犺法璇锋眰涓叉壈锛夈€?     *
     * <p>{@link ServerFilterManager.StaticReactiveFilterAdapter} 鎶婂悓姝ヨ繃婊ゅ櫒鐨?     * {@code chain.doFilter(...)} 杩斿洖鐨勪笅娓?stage 鏆傚瓨鍦ㄨ繖閲岋紝浠ｆ浛姣忚繃婊ゅ櫒姝ュ垎閰嶄竴涓?     * {@code AtomicReference}銆倂olatile 鍐欒淇濊瘉銆屽悓姝ヨ繃婊ゅ櫒鎶婃斁琛岃皟鐢ㄦ尓鍒板叾瀹冪嚎绋嬫墽琛屻€?     * 杩欑被灏戣鍐欐硶涓嬬殑鍙鎬э紱宓屽鍚屾杩囨护鍣ㄦ寜銆屽唴灞傚厛璇汇€佸灞傚悗鍐欍€嶇殑椤哄簭浜掍笉韪╄笍銆?/p>
     */
    volatile CompletionStage<Void> downstreamStage;

    /**
     * 鍚屾杩囨护鍣ㄦ斁琛岀敤鐨勯摼瑙嗗浘锛堟瘡璇锋眰浠呭垱寤轰竴娆★級銆?     *
     * <p>{@link ServerFilterManager.StaticReactiveFilterAdapter} 鍘熸湰鍦ㄦ瘡涓繃婊ゅ櫒姝ラ兘
     * 鏂板缓涓€涓?lambda 鎹曡幏鏈摼鏉ユ壙鎺ヤ笅娓?stage锛堝唴缃繃婊ゅ櫒 7~8 涓?璇锋眰锛孞FR 鍒嗛厤閲囨牱
     * 鍗?~16%锛屾槸鍓╀綑鏈€澶х殑搴旂敤渚у垎閰嶆簮锛夈€傛湰閾剧殑
     * {@link #doFilter(ServerRequest, ServerResponse)} 涓?     * {@link ServerFilterChain#doFilter(ServerRequest, ServerResponse)} 鍚岀鍚嶆摝闄ゅ啿绐侊紝
     * 鏃犳硶鐩存帴瀹炵幇璇ユ帴鍙ｏ紝鏁呬互鏂规硶寮曠敤棰勫缓涓€涓瘡璇锋眰澶嶇敤鐨勬斁琛岃鍥撅紝
     * 璇箟涓庡師 lambda 瀹屽叏涓€鑷达細鎶婁笅娓稿畬鎴愪俊鍙峰啓鍥?{@link #downstreamStage} 妲戒綅銆?/p>
     */
    final ServerFilterChain syncChain;

    /**
     * 鏋勯€犲搷搴斿紡杩囨护鍣ㄩ摼銆?     *
     * @param filters 杩囨护鍣ㄥ垪琛?     * @param handler 鐩爣澶勭悊鍣?     */
    public DefaultReactiveFilterChain(List<ReactiveServerFilter> filters, ServerHandler handler) {
        this(filters, handler, false);
    }

    /**
     * 鐢ㄣ€屽凡瀹屾垚鍘婚噸銆嶇殑杩囨护鍣ㄥ垪琛ㄦ瀯閫犻摼锛屼笉鍐嶉噸澶嶆墽琛?{@link #dedupe}銆?     *
     * <p>渚?{@link ServerFilterManager#buildReactiveChain(ServerHandler)} 浣跨敤锛?     * 鍘婚噸缁撴灉鍙緷璧栬繃婊ゅ櫒鍒楄〃鏈韩锛岀敱绠＄悊鍣ㄦ寜浠ｇ紦瀛橈紱閾惧璞″洜娓告爣 {@code index}
     * 鏄姹傜骇鐘舵€佷粛闇€姣忚姹傛柊寤猴紝浣嗗彲闆舵垚鏈鐢ㄦ寜浠ｇ紦瀛樼殑鍘婚噸缁撴灉锛?     * 鐪佸幓姣忚姹備竴娆＄殑 {@code IdentityHashMap} + {@code ArrayList} 鍒嗛厤涓?N 娆℃彃鍏ャ€?/p>
     *
     * @param preDedupedFilters 宸插幓閲嶇殑杩囨护鍣ㄥ垪琛?     * @param handler           鐩爣澶勭悊鍣?     * @return 杩囨护鍣ㄩ摼
     */
    static DefaultReactiveFilterChain ofPrecomputed(List<ReactiveServerFilter> preDedupedFilters,
                                                    ServerHandler handler) {
        return new DefaultReactiveFilterChain(preDedupedFilters, handler, true);
    }

    /**
     * 鍐呴儴缁熶竴鏋勯€犲叆鍙ｃ€?     *
     * @param filters    杩囨护鍣ㄥ垪琛?     * @param handler    鐩爣澶勭悊鍣?     * @param preDeduped true 琛ㄧず {@code filters} 宸插幓閲嶏紝鐩存帴鎸佹湁寮曠敤
     */
    private DefaultReactiveFilterChain(List<ReactiveServerFilter> filters, ServerHandler handler,
                                       boolean preDeduped) {
        this.filters = preDeduped ? filters : dedupe(filters);
        this.handler = handler;
        this.index = 0;
        this.syncChain = this::passToDownstream;
    }

    /**
     * 鍚屾杩囨护鍣ㄧ殑鏀捐鍏ュ彛锛氭帹杩涢摼娓告爣骞舵妸涓嬫父瀹屾垚淇″彿鍐欏洖妲戒綅銆?     *
     * <p>涓庨€傞厤鍣ㄥ師鍏堟瘡杩囨护鍣ㄦ鏂板缓鐨?lambda 閫愯涔変竴鑷达細鍚屾杩囨护鍣ㄤ笉鏀捐鏃舵湰鏂规硶
     * 涓嶄細琚皟鐢紝{@link #downstreamStage} 淇濇寔 null锛岄€傞厤鍣ㄦ嵁姝よ繑鍥炲叡浜畬鎴愪俊鍙凤紱
     * 宓屽鍚屾杩囨护鍣ㄤ粛鎸夈€屽唴灞傚厛鍐欍€佸灞傝鐩栥€嶇殑椤哄簭浜掍笉韪╄笍銆?/p>
     */
    private void passToDownstream(ServerRequest request, ServerResponse response) {
        this.downstreamStage = this.doFilter(request, response);
    }

    /**
     * 鎸夊簳灞傝繃婊ゅ櫒瀹炰緥鍘婚噸锛屼繚璇佷竴娆¤姹傞噷鍚屼竴杩囨护鍣ㄥ彧鎵ц涓€娆°€?     *
     * <p>{@link ServerFilterManager#getMergedReactiveFilters()} 涓轰簡璁╅潤鎬侀摼涓庡搷搴斿紡閾?     * 鍚勮嚜鍙敤锛屼細璁╁弻鎺ュ彛杩囨护鍣ㄥ悓鏃跺嚭鐜般€岄潤鎬佸寘瑁呴潰銆嶄笌銆屽師濮嬪搷搴斿紡闈€嶃€傚悓涓€鏉￠摼閲?     * 鎵ц涓ら亶鏄湁瀹崇殑锛氭湁鐘舵€佽繃婊ゅ櫒锛堝苟鍙戦绠椼€侀檺娴侊級浼氱畻閿欍€傚幓閲嶄繚鐣欏厛鍑虹幇鐨勯偅浠?     * 锛堝悎骞跺垪琛ㄥ厛鏀鹃潤鎬佸寘瑁呴潰锛夛紝杩欐牱 handler 浠嶅湪璋冪敤绾跨▼鍐呭悓姝ュ畬鎴愶紝NIO 鍐呰仈蹇矾寰?     * 涓嶄細鍑虹幇銆屽搷搴斿厛浠?200 绌轰綋鍐欏嚭銆乭andler 涔嬪悗鎵嶈窇銆嶃€傚寘鍐呭叡浜細
     * {@link ServerFilterManager} 鎸変唬缂撳瓨鍘婚噸缁撴灉鏃跺鐢ㄥ悓涓€绠楁硶銆?/p>
     *
     * @param filters 鍘熷杩囨护鍣ㄥ垪琛?     * @return 鍘婚噸鍚庣殑鍒楄〃
     */
    static List<ReactiveServerFilter> dedupe(List<ReactiveServerFilter> filters) {
        if (CollectionUtils.isEmpty(filters)) {
            return List.of();
        }
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        List<ReactiveServerFilter> result = new ArrayList<>(filters.size());
        for (ReactiveServerFilter filter : filters) {
            Object key = filter instanceof ServerFilterManager.StaticReactiveFilterAdapter adapter
                    ? adapter.delegate() : filter;
            if (seen.add(key)) {
                result.add(filter);
            }
        }
        return result;
    }

    /**
     * Do杩囨护
     */
    @Override
    public CompletionStage<Void> doFilter(ServerRequest request, ServerResponse response) {
        // 鍏ㄩ儴杩囨护鍣ㄥ凡鎵ц瀹岋紝璋冪敤鐩爣澶勭悊鍣?        if (index >= filters.size()) {
            if (handler != null && !response.isEnded()) {
                try {
                    if (handler instanceof ReactiveServerHandler reactive) {
                        return reactive.handleReactive(request, response);
                    }
                    // 鍚屾鎵ц锛氶伩鍏嶄笌 whenComplete 绔炰簤瀵艰嚧 404 鐘舵€佷涪澶?                    handler.handle(request, response);
                    return COMPLETED;
                } catch (Exception e) {
                    log.warn("鍝嶅簲寮忓鐞嗗櫒鎵ц寮傚父: {}", e.getMessage(), e);
                    if (!response.isEnded()) {
                        try {
                            response.sendError(500, "Internal Server Error");
                        } catch (Exception ex) {
                            log.warn("鍙戦€?500 閿欒澶辫触: {}", ex.getMessage(), ex);
                        }
                    }
                }
            }
            return COMPLETED;
        }

        ReactiveServerFilter filter = filters.get(index++);

        // 濂戠害锛氳繃婊ゅ櫒鍋滅敤鍚庡繀椤昏璺宠繃銆傚悓姝?{@link ServerFilter} 鐩存帴鍒ゅ畾 isEnabled()锛?        // 杩囨护閾惧垪琛ㄨ ServerFilterManager 缂撳瓨锛岃€屻€岃繃婊ゅ櫒鐑惎鍋溿€嶅彧鏀瑰疄渚嬫爣蹇椼€佷笉閲嶅缓
        // 鍒楄〃锛屽洜姝ゅ繀椤婚€愯姹傚垽瀹氾紝鍚﹀垯鐑垏鎹㈠舰鍚岃櫄璁俱€傚搷搴斿紡鍘熺敓杩囨护鍣ㄤ笉鍙備笌璇ュ紑鍏筹紝
        // 瑙嗕负鎭掑惎鐢紙浠呭寘瑁呯殑鍚屾杩囨护鍣ㄤ笌 DelegatingServerFilter 鏀寔鐑惎鍋滐級銆?        if (filter instanceof ServerFilter syncFilter && !syncFilter.isEnabled()) {
            if (response.isEnded()) {
                return COMPLETED;
            }
            return doFilter(request, response);
        }

        // 璺緞鍖归厤妫€鏌ワ細Endpoint Filter 浠呭湪璺緞鍖归厤鏃舵墽琛?        String path = filter.supportPath();
        if (path != null && !matchPath(path, request.getPath())) {
            // 璺緞涓嶅尮閰嶏紝璺宠繃姝?filter 缁х画涓嬩竴涓?            if (response.isEnded()) {
                return COMPLETED;
            }
            return doFilter(request, response);
        }

        try {
            List<FilterChainListener> listeners = listeners(request);
            long start = listeners != null ? System.nanoTime() : 0L;
            if (listeners != null) {
                notifyBefore(listeners, filter, request, response);
            }
            try {
                CompletionStage<Void> stage = filter.doFilter(request, response, this);
                if (stage == null) {
                    return COMPLETED;
                }
                return stage;
            } finally {
                if (listeners != null) {
                    notifyAfter(listeners, filter, System.nanoTime() - start, request, response);
                }
            }
        } catch (Exception e) {
            log.warn("鍝嶅簲寮忚繃婊ゅ櫒鎵ц寮傚父: {}", filter.getClass().getSimpleName(), e);
            if (!response.isEnded()) {
                try {
                    response.sendError(500, "Internal Server Error");
                } catch (Exception ex) {
                    log.warn("鍙戦€?500 閿欒澶辫触: {}", ex.getMessage(), ex);
                }
            }
            return COMPLETED;
        }
    }

    /**
     * 璇诲彇褰撳墠璇锋眰鎸傝浇鐨勯摼璺洃鍚櫒锛堟瘡鏉￠摼鍙В鏋愪竴娆★級銆?     *
     * <p>鏃犵洃鍚櫒鏃惰繑鍥?null锛氭湭寮€鍚摼璺拷韪殑璇锋眰鍦ㄤ笅娓镐笉浼氫骇鐢熶换浣曢澶栧洖璋冨紑閿€锛?     * 鍙涓€娆¤姹傚睘鎬ц鍙栥€?/p>
     *
     * @param request 褰撳墠璇锋眰
     * @return 鐩戝惉鍣ㄥ垪琛紝鏈寕杞芥椂杩斿洖 null
     */
    private List<FilterChainListener> listeners(ServerRequest request) {
        if (!listenersResolved) {
            listenersResolved = true;
            resolvedListeners = listenersOf(request);
        }
        return resolvedListeners;
    }

    /**
     * 浠庤姹傚睘鎬цВ鏋愰摼璺洃鍚櫒銆?     *
     * @param request 褰撳墠璇锋眰
     * @return 鐩戝惉鍣ㄥ垪琛紝鏈寕杞芥椂杩斿洖 null
     */
    @SuppressWarnings("unchecked")
    private static List<FilterChainListener> listenersOf(ServerRequest request) {
        Object value = request.getAttribute(LISTENERS_KEY);
        if (value instanceof List<?>) {
            return (List<FilterChainListener>) value;
        }
        return null;
    }

    /**
     * 閫氱煡 filter 鎵ц鍓嶃€?     *
     * @param listeners 鐩戝惉鍣ㄥ垪琛?     * @param filter    灏嗚鎵ц鐨?filter
     * @param request   褰撳墠璇锋眰
     * @param response  褰撳墠鍝嶅簲
     */
    private static void notifyBefore(List<FilterChainListener> listeners, ReactiveServerFilter filter,
                                     ServerRequest request, ServerResponse response) {
        // 閾句笂鐨勯潤鎬佽繃婊ゅ櫒閮借 ServerFilterManager 鍖呮垚 StaticReactiveFilterAdapter(鍚屾椂瀹炵幇
        // ServerFilter)锛屽師鐢熷搷搴斿紡杩囨护鍣ㄤ笉鍙備笌鍥炶皟锛氱洃鍚櫒濂戠害浠?ServerFilter 涓烘爣璇嗐€?        if (!(filter instanceof ServerFilter syncFilter)) {
            return;
        }
        for (FilterChainListener listener : listeners) {
            try {
                listener.beforeFilter(syncFilter, request, response);
            } catch (Exception ignored) {
                // 鐩戝惉鍣ㄥ紓甯镐笌璇锋眰澶勭悊鏃犲叧锛屽拷鐣?            }
        }
    }

    /**
     * 閫氱煡 filter 鎵ц鍚庛€?     *
     * @param listeners 鐩戝惉鍣ㄥ垪琛?     * @param filter    宸叉墽琛岀殑 filter
     * @param elapsed   鎵ц鑰楁椂锛堢撼绉掞級
     * @param request   褰撳墠璇锋眰
     * @param response  褰撳墠鍝嶅簲
     */
    private static void notifyAfter(List<FilterChainListener> listeners, ReactiveServerFilter filter, long elapsed,
                                    ServerRequest request, ServerResponse response) {
        if (!(filter instanceof ServerFilter syncFilter)) {
            return;
        }
        for (FilterChainListener listener : listeners) {
            try {
                listener.afterFilter(syncFilter, elapsed, request, response);
            } catch (Exception ignored) {
                // 鍚屼笂
            }
        }
    }

    /**
     * 璺緞鍖归厤銆?     *
     * <p>鏀寔绮剧‘鍖归厤銆佸墠缂€鍖归厤鍜屽崟绾у尮閰嶃€?/p>
     *
     * @param pattern     杩囨护鍣ㄧ粦瀹氱殑璺緞妯″紡
     * @param requestPath 璇锋眰璺緞
     * @return 鍖归厤杩斿洖 true
     */
    private boolean matchPath(String pattern, String requestPath) {
        if (requestPath == null) {
            return false;
        }
        if (pattern.equals(requestPath)) {
            return true;
        }
        if (pattern.endsWith("/**")) {
            String base = pattern.substring(0, pattern.length() - 3);
            return requestPath.startsWith(base);
        }
        if (pattern.endsWith("/*")) {
            String base = pattern.substring(0, pattern.length() - 2);
            return requestPath.startsWith(base) && requestPath.indexOf('/', base.length()) < 0;
        }
        int patternLen = pattern.length();
        return requestPath.length() > patternLen
                && requestPath.charAt(patternLen) == '/'
                && requestPath.startsWith(pattern);
    }
}
