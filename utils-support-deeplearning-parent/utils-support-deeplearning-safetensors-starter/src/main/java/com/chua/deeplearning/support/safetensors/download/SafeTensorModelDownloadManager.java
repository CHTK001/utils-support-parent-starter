package com.chua.deeplearning.support.safetensors.download;

import com.chua.common.support.lang.cmd.CmdExecutors;
import com.chua.common.support.lang.cmd.CmdResult;
import com.chua.deeplearning.support.safetensors.SafeTensorServiceClient;
import lombok.extern.slf4j.Slf4j;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import com.chua.common.support.utils.StringUtils;

/**
 * safetensor 模型下载管理器。
 * <p>
 * 自动从 模型scope / huggingface 等来源下载模型 safetensor 文件。
 * 优先通过 Python 推理服务下载，失败时回退到本地 Java 直接下载。
 * </p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
public class SafeTensorModelDownloadManager {

    /**
     * 客户端
    */
    private final SafeTensorServiceClient client;

    /**
     * 模型根目录
    */
    private final Path modelRoot;

    /**
     * 创建 safetensor模型download管理器 实例
     * @param client 客户端
     */
    public SafeTensorModelDownloadManager(SafeTensorServiceClient client) {
        String root = System.getProperty("safetensor.model.root", "D:/safetensor_models");
        this.modelRoot = Path.of(root);
        this.client = client;
    }

    /**
     * 创建 safetensor模型download管理器 实例
     * @param client 客户端
     * @param modelRoot 路径
     */
    public SafeTensorModelDownloadManager(SafeTensorServiceClient client, Path modelRoot) {
        this.modelRoot = modelRoot;
        this.client = client;
    }

    /**
     * 确保模型已下载，如果不存在则自动下载。
     *
     * @param modelName 模型名称
     * @param source 来源（modelscope / huggingface）
     * @param revision 版本（可选）
     * @return 模型本地路径
     */
    public String ensureModel(String modelName, String source, String revision) {
        String localName = modelName.replace("/", "_");
        Path modelPath = modelRoot.resolve(localName);

        if (Files.isDirectory(modelPath)) {
            log.info("[SafeTensor] 模型已存在: {}", modelPath);
            return modelPath.toString();
        }

        log.info("[SafeTensor] 开始下载模型: {} ({})", modelName, source);
        try {
            var result = client.downloadModel(modelName, source, revision);
            log.info("[SafeTensor] 模型下载成功: {}", result.get("path"));
            return String.valueOf(result.get("path"));
        } catch (Exception e) {
            log.warn("[SafeTensor] 自动下载失败，尝试 Python 直接下载: {}", e.getMessage(), e);
            return downloadDirect(modelName, source, revision, modelPath);
        }
    }

    /**
     * 通过 Python 命令行直接下载模型。
     * @param modelName 模型名称
     * @param source 源
     * @param revision revision
     * @param targetPath Target路径
     * @return downloadDirect的结果
     */
    private String downloadDirect(String modelName, String source, String revision, Path targetPath) {
        try {
            Files.createDirectories(targetPath);
            if (!"modelscope".equals(source)) {
                log.warn("[SafeTensor] 不支持的下载来源: {}，返回目标路径", source);
                return targetPath.toString();
            }
            log.info("[SafeTensor] Python 直接下载: {} -> {}", modelName, targetPath);
            List<String> cmd = new ArrayList<>(List.of("python", "-m", "modelscope.hub.snapshot_download",
                    modelName, "--cache-dir", modelRoot.toString()));
            if (StringUtils.isNotBlank(revision)) {
                cmd.add("--revision");
                cmd.add(revision);
            }
            CmdResult result = CmdExecutors.execute(cmd.toArray(String[]::new));
            int exit = result.getExitCode();
            if (exit == 0) {
                log.info("[SafeTensor] 直接下载成功: {}", modelName);
                return targetPath.toString();
            }
            log.warn("[SafeTensor] 直接下载失败 exit={}: {}", exit, result.getStdout() + result.getStderr());
        } catch (Exception e) {
            log.warn("[SafeTensor] 直接下载失败: {}", e.getMessage(), e);
        }
        return targetPath.toString();
    }
}
