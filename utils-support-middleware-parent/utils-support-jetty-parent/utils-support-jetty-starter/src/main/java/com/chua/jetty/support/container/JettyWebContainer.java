package com.chua.jetty.support.container;

import com.chua.common.support.network.container.AbstractWebContainer;
import com.chua.common.support.network.container.DeployUnitType;
import com.chua.common.support.network.container.WebContainerSetting;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.jetty.ee10.webapp.WebAppContext;
import org.eclipse.jetty.http2.server.HTTP2CServerConnectionFactory;
import org.eclipse.jetty.http2.server.HTTP2ServerConnectionFactory;
import org.eclipse.jetty.server.CustomRequestLog;
import org.eclipse.jetty.server.HttpConfiguration;
import org.eclipse.jetty.server.HttpConnectionFactory;
import org.eclipse.jetty.server.RequestLogWriter;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.handler.ContextHandlerCollection;
import org.eclipse.jetty.util.Callback;
import org.eclipse.jetty.util.ssl.SslContextFactory;
import org.eclipse.jetty.util.thread.QueuedThreadPool;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 基于 Eclipse Jetty 12（ee10）的嵌入式 Web 容器实现。
 *
 * <p>实现 {@link com.chua.common.support.network.container.WebContainer} 契约：
 * 生命周期（initialize / start / stop / restart）由 {@link AbstractWebContainer} 统一管理，
 * 本类只负责 Jetty 引擎的构建、连接器配置、WAR 部署与上下文热卸载。</p>
 *
 * <p>协议能力：
 * <ul>
 *   <li>HTTP/1.1 与 h2c（明文 HTTP/2 升级）默认同时开启</li>
 *   <li>启用 TLS 时按 ALPN 协商 HTTP/2</li>
 *   <li>WAR / 解压目录 / 可执行 JAR 均按 Web 应用上下文部署</li>
 * </ul>
 *
 * <p>版本口径：Jetty 12.1 整族（server / ee10 / http2）同版，禁止与 Jetty 11 混用；
 * 本模块的坐标由父 POM {@code utils-support-middleware-parent} 统一托管。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi({"jetty", "eclipse-jetty"})
public class JettyWebContainer extends AbstractWebContainer {

    /**
     * classpath 资源前缀
     */
    private static final String CLASSPATH_PREFIX = "classpath:";

    /**
     * 根上下文路径
     */
    private static final String ROOT_CONTEXT_PATH = "/";

    /**
     * Jetty 引擎
     */
    private Server server;

    /**
     * 连接器（用于回读实际监听端口）
     */
    private ServerConnector connector;

    /**
     * 上下文集合（支持运行时装卸）
     */
    private ContextHandlerCollection contexts;

    /**
     * 上下文路径 → Web 应用
     */
    private final Map<String, WebAppContext> webApps = new ConcurrentHashMap<>();

    /**
     * 已处理过的部署上下文（防重复部署）
     */
    private final Set<String> deployedContextPaths = ConcurrentHashMap.newKeySet();

    /**
     * 获取容器名称。
     *
     * @return 固定返回 {@code jetty}
     */
    @Override
    public String getName() {
        return "jetty";
    }

    /**
     * 获取实际监听端口。
     *
     * @return 连接器已启动时返回真实端口，否则返回配置端口
     */
    @Override
    public int getPort() {
        if (connector != null) {
            int localPort = connector.getLocalPort();
            if (localPort > 0) {
                return localPort;
            }
        }
        return setting != null ? setting.getPort() : 0;
    }

    /**
     * 部署归档文件到 Jetty 上下文。
     *
     * <p>WAR / JAR / EAR 一律按 Web 应用部署（与 Tomcat 实现口径一致）。</p>
     *
     * @param archivePath 归档文件路径（支持文件系统路径与 {@code classpath:} 前缀）
     * @param contextPath 上下文路径
     * @param type        部署单元类型
     */
    @Override
    protected void doDeploy(String archivePath, String contextPath, DeployUnitType type) {
        switch (type) {
            case WAR:
            case JAR:
            case EAR:
                deployWebApp(archivePath, contextPath, type);
                break;
            default:
                throw new ContainerException("不支持的部署类型: " + type);
        }
    }

    /**
     * 启动 Jetty 引擎。
     */
    @Override
    protected void doStart() {
        QueuedThreadPool pool = new QueuedThreadPool(
                Math.max(setting.getMaxThreads(), 10),
                Math.max(setting.getMinSpareThreads(), 2),
                Math.max(setting.getConnectionTimeout(), 1000));
        pool.setName("jetty-web-container");

        server = new Server(pool);
        server.setStopTimeout(Math.max(setting.getGracefulShutdownTimeout(), 0) * 1000L);

        HttpConfiguration httpConfig = new HttpConfiguration();
        httpConfig.setSendServerVersion(false);
        httpConfig.setSendXPoweredBy(false);
        httpConfig.setIdleTimeout(setting.getConnectionTimeout());

        contexts = new ContextHandlerCollection();
        server.setHandler(contexts);

        SslContextFactory.Server ssl = buildSslContextFactory();
        if (ssl != null) {
            httpConfig.setSecureScheme("https");
            httpConfig.setSecurePort(setting.getPort());
            connector = new ServerConnector(server, ssl,
                    new HttpConnectionFactory(httpConfig),
                    new HTTP2ServerConnectionFactory(httpConfig));
        } else {
            connector = new ServerConnector(server,
                    new HttpConnectionFactory(httpConfig),
                    new HTTP2CServerConnectionFactory(httpConfig));
        }
        connector.setHost(setting.getHost());
        connector.setPort(setting.getPort());
        connector.setIdleTimeout(setting.getConnectionTimeout());
        server.addConnector(connector);

        if (setting.isAccessLogEnabled()) {
            RequestLogWriter writer = new RequestLogWriter();
            writer.setFilename(setting.getAccessLogDirectory() + "/yyyy_mm_dd.request.log");
            writer.setAppend(true);
            server.setRequestLog(new CustomRequestLog(writer, CustomRequestLog.EXTENDED_NCSA_FORMAT));
        }

        deployPendingUnits();
        try {
            server.start();
        } catch (Exception e) {
            throw new ContainerException("Jetty 启动失败", e);
        }
        log.info("Jetty 引擎已启动，监听 {}:{}（HTTP/1.1 + h2c{}）",
                setting.getHost(), getPort(), ssl == null ? "" : " + TLS/HTTP2");
    }

    /**
     * 停止 Jetty 引擎。
     */
    @Override
    protected void doStop() {
        try {
            if (server != null) {
                server.stop();
            }
        } catch (Exception e) {
            throw new ContainerException("Jetty 停止失败", e);
        } finally {
            webApps.clear();
            deployedContextPaths.clear();
            contexts = null;
            connector = null;
            server = null;
        }
    }

    /**
     * 卸载指定上下文的应用。
     *
     * @param contextPath 上下文路径
     */
    @Override
    protected void doUndeploy(String contextPath) {
        String ctxPath = normalizeContextPath(contextPath);
        WebAppContext webApp = webApps.remove(ctxPath);
        if (webApp == null || contexts == null) {
            log.warn("Jetty 未找到待卸载的上下文: {}", ctxPath);
            return;
        }
        try {
            contexts.undeployHandler(webApp, Callback.from(
                    () -> log.info("Jetty 卸载完成: contextPath={}", ctxPath),
                    failure -> log.warn("Jetty 卸载失败: contextPath={}, error={}", ctxPath, failure.getMessage(), failure)));
        } catch (Exception e) {
            throw new ContainerException("Jetty 卸载失败: " + ctxPath, e);
        }
    }

    /**
     * 部署一个 Web 应用上下文。
     *
     * <p>部署只允许发生在容器启动前：{@link AbstractWebContainer#deploy(String, String, DeployUnitType)}
     * 在运行中会直接拒绝，因此这里拿不到 {@code contexts} 时说明引擎还没构建，
     * 由 {@link #doStart()} 的 {@link #deployPendingUnits()} 统一补部署。</p>
     *
     * @param archivePath 归档文件路径
     * @param contextPath 上下文路径
     * @param type        部署单元类型（仅用于日志）
     */
    private void deployWebApp(String archivePath, String contextPath, DeployUnitType type) {
        if (contexts == null) {
            log.info("Jetty 引擎尚未启动，{} 部署将延迟到启动时执行: contextPath={}", type, contextPath);
            return;
        }
        String ctxPath = normalizeContextPath(contextPath);
        if (!deployedContextPaths.add(ctxPath)) {
            log.warn("Jetty 上下文已部署，跳过重复部署: {}", ctxPath);
            return;
        }
        File war = resolveFile(archivePath);
        if (!war.exists()) {
            deployedContextPaths.remove(ctxPath);
            throw new ContainerException("Jetty 部署文件不存在: " + war.getAbsolutePath());
        }

        WebAppContext webApp = new WebAppContext();
        webApp.setContextPath(ctxPath);
        webApp.setWar(war.getAbsolutePath());
        webApp.setParentLoaderPriority(true);
        webApp.setExtractWAR(setting.isUnpackWar());
        webApp.setThrowUnavailableOnStartupException(true);
        webApp.setDisplayName(ctxPath);
        contexts.addHandler(webApp);
        webApps.put(ctxPath, webApp);
        log.info("Jetty 部署完成: contextPath={}, type={}, war={}", ctxPath, type, war.getAbsolutePath());
    }

    /**
     * 部署启动阶段积压的单元：显式 {@code deploy()} 的单元 + 配置里的自动部署单元。
     */
    private void deployPendingUnits() {
        List<DeployUnitInfo> pending = new ArrayList<>(deployedUnits);
        if (setting.getDeployUnits() != null) {
            for (WebContainerSetting.DeployUnit unit : setting.getDeployUnits()) {
                if (!unit.isAutoDeploy()) {
                    continue;
                }
                String ctxPath = unit.getContextPath();
                if (StringUtils.isEmpty(ctxPath)) {
                    ctxPath = resolveContextPath(unit.getPath(), unit.getType());
                }
                pending.add(new DeployUnitInfo(unit.getPath(), ctxPath, unit.getType()));
            }
        }

        for (DeployUnitInfo info : pending) {
            if (StringUtils.isEmpty(info.getPath())) {
                continue;
            }
            try {
                deployWebApp(info.getPath(), info.getContextPath(), info.getType());
            } catch (Exception e) {
                log.warn("Jetty 延迟部署失败: path={}, error={}", info.getPath(), e.getMessage(), e);
            }
        }
    }

    /**
     * 构建 TLS 上下文工厂。
     *
     * <p>只接受 KeyStore（JKS/PKCS12）形式：HTTP/3、ALPN 与 WebTransport 都要求真实证书，
     * 缺少 KeyStore 时直接失败而不是静默降级成明文。</p>
     *
     * @return TLS 上下文工厂；未启用 TLS 时返回 {@code null}
     */
    private SslContextFactory.Server buildSslContextFactory() {
        WebContainerSetting.SslConfig ssl = setting.getSsl();
        if (ssl == null || !ssl.isEnabled()) {
            return null;
        }
        if (StringUtils.isEmpty(ssl.getKeyStorePath())) {
            throw new ContainerException("Jetty 启用 TLS 需要 KeyStore 路径（JKS/PKCS12），当前配置为空");
        }
        SslContextFactory.Server factory = new SslContextFactory.Server();
        factory.setKeyStorePath(ssl.getKeyStorePath());
        factory.setKeyStorePassword(ssl.getKeyStorePassword());
        factory.setKeyStoreType(StringUtils.isEmpty(ssl.getKeyStoreType()) ? "PKCS12" : ssl.getKeyStoreType());
        factory.setKeyManagerPassword(StringUtils.isEmpty(ssl.getKeyPassword())
                ? ssl.getKeyStorePassword() : ssl.getKeyPassword());
        return factory;
    }

    /**
     * 规范化上下文路径：去掉结尾斜杠，补前导斜杠。
     *
     * @param contextPath 原始上下文路径
     * @return 规范化后的上下文路径
     */
    private String normalizeContextPath(String contextPath) {
        if (StringUtils.isEmpty(contextPath) || ROOT_CONTEXT_PATH.equals(contextPath)) {
            return ROOT_CONTEXT_PATH;
        }
        String ctxPath = contextPath.startsWith(ROOT_CONTEXT_PATH) ? contextPath : ROOT_CONTEXT_PATH + contextPath;
        while (ctxPath.length() > 1 && ctxPath.endsWith(ROOT_CONTEXT_PATH)) {
            ctxPath = ctxPath.substring(0, ctxPath.length() - 1);
        }
        return ctxPath;
    }

    /**
     * 解析部署文件路径，支持文件系统路径与 {@code classpath:} 前缀。
     *
     * @param path 原始路径
     * @return 解析后的文件
     */
    private File resolveFile(String path) {
        if (path.startsWith(CLASSPATH_PREFIX)) {
            String resourcePath = path.substring(CLASSPATH_PREFIX.length());
            var url = getClass().getClassLoader().getResource(resourcePath);
            if (url != null) {
                return new File(url.getFile());
            }
            throw new ContainerException("classpath 资源未找到: " + resourcePath);
        }
        return new File(path);
    }
}
