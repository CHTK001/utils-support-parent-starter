package com.chua.common.support.task.script;

import com.chua.common.support.lang.script.marker.listener.FileScriptListener;
import com.chua.common.support.lang.script.marker.listener.Listener;
import com.chua.common.support.utils.StringUtils;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 脚本引擎统一生命周期基类。
 *
 * <p>把「源码监听、编译产物缓存、热重载、卸载释放」收敛到一处：</p>
 * <ul>
 *   <li>加载：首次读取源码并编译，编译产物按路径缓存；</li>
 *   <li>执行：先检查 {@link Listener#isChange()}，源码变了才释放旧产物并重新编译；</li>
 *   <li>卸载：释放编译产物并移除缓存；</li>
 *   <li>线程安全：同一脚本的加载 / 执行 / 卸载在同一把锁内完成。</li>
 * </ul>
 *
 * <p>子类只需实现 {@link #compile(Path, String)} 与 {@link #doExecute(Object, Object)}；
 * 需要释放类加载器等资源时覆写 {@link #release(Object)}。</p>
 *
 * @author CH
 * @since 4.0.0.53
 */
public abstract class AbstractScriptProvider implements ScriptProvider {

    /**
     * 脚本路径 -> 监听器与编译产物
     */
    private final Map<Path, State> states = new ConcurrentHashMap<>();

    @Override
    public boolean loadScript(Path scriptPath) {
        State state = stateOf(scriptPath);
        synchronized (state) {
            ensureCompiled(scriptPath, state);
            return true;
        }
    }

    @Override
    public Object executeScript(Path scriptPath, Object context) {
        State state = stateOf(scriptPath);
        synchronized (state) {
            ensureCompiled(scriptPath, state);
            return doExecute(state.compiled, context);
        }
    }

    @Override
    public void unloadScript(Path scriptPath) {
        if (scriptPath == null) {
            return;
        }
        State state = states.remove(scriptPath);
        if (state == null) {
            return;
        }
        synchronized (state) {
            releaseQuietly(state.compiled);
            state.compiled = null;
        }
    }

    @Override
    public boolean isLoaded(Path scriptPath) {
        State state = scriptPath == null ? null : states.get(scriptPath);
        return state != null && state.compiled != null;
    }

    /**
     * 取（或创建）脚本状态。
     *
     * @param scriptPath 脚本路径
     * @return 脚本状态
     */
    private State stateOf(Path scriptPath) {
        if (scriptPath == null) {
            throw new IllegalArgumentException(engineName() + " 脚本路径不能为 null");
        }
        return states.computeIfAbsent(scriptPath, State::new);
    }

    /**
     * 保证当前脚本有可用的编译产物：源码变化时先释放旧产物再重新编译。
     *
     * @param scriptPath 脚本路径
     * @param state      脚本状态
     */
    private void ensureCompiled(Path scriptPath, State state) {
        if (state.compiled != null && !state.listener.isChange()) {
            return;
        }
        String source = state.listener.getSource();
        if (StringUtils.isEmpty(source)) {
            throw new IllegalStateException("脚本源码为空: " + scriptPath);
        }
        releaseQuietly(state.compiled);
        state.compiled = compile(scriptPath, source);
    }

    /**
     * 释放编译产物，异常不向上抛（释放是尽力而为）。
     *
     * @param compiled 编译产物
     */
    private void releaseQuietly(Object compiled) {
        if (compiled == null) {
            return;
        }
        try {
            release(compiled);
        } catch (Exception ignored) {
            // 释放失败不影响加载 / 执行 / 卸载
        }
    }

    /**
     * 编译脚本源码。
     *
     * @param scriptPath 脚本路径
     * @param source     脚本源码
     * @return 编译产物（由子类的 {@link #doExecute(Object, Object)} 解释）
     */
    protected abstract Object compile(Path scriptPath, String source);

    /**
     * 执行编译产物。
     *
     * @param compiled 编译产物
     * @param context  执行上下文
     * @return 执行结果
     */
    protected abstract Object doExecute(Object compiled, Object context);

    /**
     * 释放编译产物占用的资源（类加载器、缓存等）。
     *
     * @param compiled 编译产物
     */
    protected void release(Object compiled) {
    }

    /**
     * 单个脚本的监听器与编译产物。
     */
    private static final class State {

        /**
         * 源码监听器：负责变更检测与源码读取
         */
        private final Listener listener;

        /**
         * 当前编译产物
         */
        private Object compiled;

        private State(Path scriptPath) {
            this.listener = new FileScriptListener(scriptPath);
        }
    }
}
