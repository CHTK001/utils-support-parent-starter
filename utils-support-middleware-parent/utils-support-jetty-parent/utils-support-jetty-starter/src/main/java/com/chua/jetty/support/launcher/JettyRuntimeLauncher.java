package com.chua.jetty.support.launcher;

import com.chua.common.support.lang.cmd.CmdResult;
import com.chua.common.support.network.container.DeployUnitType;
import com.chua.common.support.network.container.WebContainer;
import com.chua.common.support.network.container.WebContainerSetting;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.runtime.core.manager.RuntimeLauncher;
import com.chua.runtime.core.model.RuntimeArtifact;
import com.chua.runtime.core.model.RuntimeStatus;
import lombok.extern.slf4j.Slf4j;

import java.nio.file.Path;
import java.util.List;

/**
 * Jetty 运行时启动器 —— 通过 {@link WebContainer} SPI 内嵌部署 WAR。
 *
 * <p>artifact 约定（与 Tomcat 启动器保持一致，切换容器只需换 args[2]）：
 * <ul>
 *   <li>{@code executable} — WAR / 可执行 JAR 路径</li>
 *   <li>{@code args[0]} — 部署上下文路径（默认 {@code /}）</li>
 *   <li>{@code args[1]} — 端口（默认 8080）</li>
 *   <li>{@code args[2]} — WebContainer SPI 名称（默认 {@code jetty}）</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("JETTY")
public class JettyRuntimeLauncher implements RuntimeLauncher {

    /**
     * 当前托管的 Web 容器（单工件模型，与 Tomcat 启动器一致）
     */
    private volatile WebContainer container;

    /**
     * 类型名。
     *
     * @return 固定返回 {@code JETTY}
     */
    @Override
    public String type() {
        return "JETTY";
    }

    /**
     * 启动工件。
     *
     * @param artifact 工件描述
     * @return 启动结果
     */
    @Override
    public CmdResult start(RuntimeArtifact artifact) {
        if (container != null && container.isRunning()) {
            return CmdResult.builder()
                    .exitCode(0)
                    .command(artifact.getName() + " 已在运行")
                    .build();
        }

        try {
            Path archive = artifact.getExecutable();
            if (archive == null) {
                return CmdResult.builder()
                        .exitCode(CmdResult.EXIT_CODE_ERROR)
                        .stderr("JETTY artifact 缺少部署文件路径")
                        .command(artifact.getName())
                        .build();
            }

            List<String> args = artifact.getArgs();
            String contextPath = (args != null && !args.isEmpty() && args.get(0) != null) ? args.get(0) : "/";
            int port = (args != null && args.size() > 1 && args.get(1) != null)
                    ? Integer.parseInt(args.get(1)) : 8080;
            String containerName = (args != null && args.size() > 2 && args.get(2) != null)
                    ? args.get(2) : "jetty";

            container = ServiceProvider.of(WebContainer.class).getExtension(containerName);
            if (container == null) {
                return CmdResult.builder()
                        .exitCode(CmdResult.EXIT_CODE_ERROR)
                        .stderr("未找到 WebContainer SPI: " + containerName)
                        .command(artifact.getName())
                        .build();
            }

            WebContainerSetting setting = new WebContainerSetting();
            setting.setPort(port);
            setting.setHost("0.0.0.0");
            WebContainerSetting.DeployUnit unit = new WebContainerSetting.DeployUnit();
            unit.setPath(archive.toAbsolutePath().toString());
            unit.setContextPath(contextPath);
            unit.setType(DeployUnitType.WAR);
            unit.setAutoDeploy(true);
            setting.addDeployUnit(unit);

            container.initialize(setting);
            container.start();

            log.info("JettyRuntimeLauncher 启动成功: port={} contextPath={} archive={}", port, contextPath, archive);
            return CmdResult.builder()
                    .exitCode(0)
                    .stdout("工件[" + artifact.getId() + "] 启动成功，端口: " + port)
                    .command(artifact.getName())
                    .build();
        } catch (Exception e) {
            log.error("JettyRuntimeLauncher 启动失败", e);
            return CmdResult.builder()
                    .exitCode(CmdResult.EXIT_CODE_ERROR)
                    .stderr(e.getMessage())
                    .command(artifact.getName())
                    .throwable(e)
                    .build();
        }
    }

    /**
     * 停止工件。
     *
     * @param artifact 工件描述
     * @return 停止结果
     */
    @Override
    public CmdResult stop(RuntimeArtifact artifact) {
        if (container == null) {
            return CmdResult.builder().exitCode(0).command(artifact.getName() + " 未在运行").build();
        }
        try {
            container.stop();
            container = null;
            log.info("JettyRuntimeLauncher 已停止");
            return CmdResult.builder().exitCode(0).command(artifact.getName()).build();
        } catch (Exception e) {
            log.error("JettyRuntimeLauncher 停止失败", e);
            return CmdResult.builder()
                    .exitCode(CmdResult.EXIT_CODE_ERROR)
                    .stderr(e.getMessage())
                    .throwable(e)
                    .build();
        }
    }

    /**
     * 当前状态。
     *
     * @return 运行中返回 {@link RuntimeStatus#RUNNING}，否则 {@link RuntimeStatus#STOPPED}
     */
    @Override
    public RuntimeStatus status() {
        if (container != null && container.isRunning()) {
            return RuntimeStatus.RUNNING;
        }
        return RuntimeStatus.STOPPED;
    }
}
