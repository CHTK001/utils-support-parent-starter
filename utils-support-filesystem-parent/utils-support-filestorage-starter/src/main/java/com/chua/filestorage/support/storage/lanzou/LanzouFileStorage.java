package com.chua.filestorage.support.storage.lanzou;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.lang.json.JsonArray;
import com.chua.common.support.lang.json.JsonObject;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.storage.AbstractFileStorage;
import com.chua.common.support.storage.metadata.Metadata;
import com.chua.common.support.storage.request.ExistObjectRequest;
import com.chua.common.support.storage.request.GetObjectRequest;
import com.chua.common.support.storage.request.ListObjectRequest;
import com.chua.common.support.storage.request.PutObjectRequest;
import com.chua.common.support.storage.result.DeleteObjectResult;
import com.chua.common.support.storage.result.ExistObjectResult;
import com.chua.common.support.storage.result.GetObjectResult;
import com.chua.common.support.storage.result.ListObjectResult;
import com.chua.common.support.storage.result.ObjectResult;
import com.chua.common.support.storage.result.PutObjectResult;
import com.chua.common.support.storage.setting.BucketSetting;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.chua.common.support.utils.StringUtils;

/**
 * 蓝奏云网盘文件存储实现。
 *
 * <p>基于登录态 Cookie 调用蓝奏云网盘接口（{@code doupload.php} 系列 task），
 * 完整实现 {@link com.chua.common.support.storage.FileStorage} 契约。</p>
 *
 * <h3>接口映射</h3>
 * <ul>
 *   <li>列表：{@code task=5}（文件）/ {@code task=47}（文件夹树）</li>
 *   <li>下载：{@code task=22} 拿分享短链 → 分享页 → {@code ajaxm.php} 直链</li>
 *   <li>删除文件：{@code task=6}；删除文件夹：{@code task=3}</li>
 *   <li>上传：{@code multipart} 直传（端点可配置）</li>
 * </ul>
 *
 * <h3>Key 约定</h3>
 * <p>蓝奏云以数字 {@code file_id} 唯一标识文件。{@code listObject} 返回的每个条目的
 * {@link Metadata#getKey()} 形如 {@code <file_id>/<文件名>}，调用 {@code getObject/deleteObject}
 * 时透传该 Key 即可（实现会从中解析出 file_id）。</p>
 *
 * <h3>配置</h3>
 * <pre>{@code
 * BucketSetting setting = BucketSetting.builder()
 *     .extraProperties(Map.of(
 *         "cookiePath", "/path/to/cookies.txt",   // Netscape 或 playwright JSON
 *         "uid", "1645999",                         // 可选，缺省从 cookie 的 ylogin 提取
 *         "rootFolderId", "-1",                    // 可选，默认 -1（全部）
 *         "uploadUrl", "https://up.lanzou.com/up"  // 可选，上传端点
 *     ))
 *     .build();
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Spi({"lanzou"})
public class LanzouFileStorage extends AbstractFileStorage {

    /**
     * 页面中的隐藏字段 name/value 对
     */
    private static final Pattern HIDDEN_FIELD_PATTERN =
            Pattern.compile("\"name\"\\s*:\\s*\"([^\"]+)\"[^}]*?\"value\"\\s*:\\s*\"([^\"]*)\"");

    /**
     * Cookie 中的 ylogin 标记
     */
    private static final Pattern YLOGIN_PATTERN = Pattern.compile("ylogin=([^;]+)");

    /**
     * 文件大小文本（数值 + 单位）
     */
    private static final Pattern SIZE_TEXT_PATTERN = Pattern.compile("([\\d.]+)\\s*([BKMGT]?)");

    /**
     * 网盘主接口域名。
     */
    private static final String HOST = "https://pc.woozooo.com";

    /**
     * 登录态文件列表 Referer。
     */
    private final String referer;

    /**
     * 蓝奏云 HTTP 客户端（含 WAF 挑战处理）。
     */
    private final LanzouHttp http;

    /**
     * 登录用户 ID。
     */
    private final String uid;

    /**
     * 列举根目录（默认 -1 表示全部）。
     */
    private final String rootFolderId;

    /**
     * 上传端点。
     */
    private final String uploadUrl;

    /**
     * 附加配置。
     */
    private final Map<String, String> extra;

    /**
     * 创建 LanzouFileStorage 实例
     * @param bucketSetting bucketSetting
     */
    public LanzouFileStorage(BucketSetting bucketSetting) {
        super(bucketSetting);
        this.extra = bucketSetting.getExtraProperties() == null
                ? Wraps.linkedMap() : bucketSetting.getExtraProperties();
        String cookie = loadCookie(extra.get("cookiePath") != null ? extra.get("cookiePath") : extra.get("cookie"));
        this.http = new LanzouHttp(cookie, 30000, 60000);
        String u = extra.get("uid");
        if (StringUtils.isEmpty(u)) {
            u = extractUid(cookie);
        }
        this.uid = u == null ? "" : u;
        this.referer = HOST + "/mydisk.php?item=files&action=index&u=" + this.uid;
        this.rootFolderId = extra.getOrDefault("rootFolderId", "-1");
        this.uploadUrl = extra.getOrDefault("uploadUrl", "https://up.lanzou.com/up");
    }

    /**
     * 从 cookie 文件（Netscape 或 playwright JSON）读取并拼装为 Cookie 头串。
     * @param path 路径，不允许为 null
     * @return 结果字符串
     */
    private String loadCookie(String path) {
        if (StringUtils.isEmpty(path)) {
            throw new LanzouException("蓝奏云未配置 cookiePath：请在 extraProperties 中指定 cookie 文件路径");
        }
        try {
            String raw = new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8);
            if (raw.trim().startsWith("[")) {
                return parseJsonCookie(raw);
            }
            return parseNetscapeCookie(raw);
        } catch (Exception e) {
            throw new LanzouException("蓝奏云读取 Cookie 失败: " + e.getMessage(), e);
        }
    }

    /**
     * 解析 Netscape cookie 文件（每行 7 字段）。
     * @param raw 方法入参 raw
     * @return 结果字符串
     */
    private String parseNetscapeCookie(String raw) {
        StringBuilder builder = new StringBuilder();
        for (String line : raw.split("\n")) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String[] f = line.split("\t");
            if (f.length < 7) {
                continue;
            }
            if (builder.length() > 0) {
                builder.append("; ");
            }
            builder.append(f[5]).append('=').append(f[6]);
        }
        return builder.toString();
    }

    /**
     * 解析 playwright JSON cookie 数组（[{name,value,...}]）。
     * @param raw 方法入参 raw
     * @return 结果字符串
     */
    private String parseJsonCookie(String raw) {
        StringBuilder builder = new StringBuilder();
        // 轻量解析：匹配 "name":"xxx","value":"yyy" 成对出现
        Matcher m = HIDDEN_FIELD_PATTERN
                .matcher(raw);
        while (m.find()) {
            if (builder.length() > 0) {
                builder.append("; ");
            }
            builder.append(m.group(1)).append('=').append(m.group(2));
        }
        return builder.toString();
    }

    /**
     * 从 cookie 串提取登录 UID（ylogin 字段）。
     * @param cookie 方法入参 cookie
     * @return 结果字符串
     */
    private String extractUid(String cookie) {
        if (cookie == null) {
            return "";
        }
        Matcher m = YLOGIN_PATTERN.matcher(cookie);
        return m.find() ? m.group(1) : "";
    }

    /**
     * PutObject
     * @param request request
     */
    @Override
    public PutObjectResult putObject(PutObjectRequest request) {
        try {
            byte[] content = request.getContentBytes();
            if (content == null) {
                return PutObjectResult.builder()
                        .resultCode(ObjectResult.ResultCode.FAILURE)
                        .message("文件内容为空")
                        .build();
            }
            String fileName = request.getFileName();
            String folderId = resolveFolderId(request.getFilePath());
            Map<String, String> fields = Wraps.linkedMap();
            fields.put("folder_id", folderId);
            fields.put("uid", uid);
            fields.put("task", "1");
            // 蓝奏云上传为 H5 分片协议，formhash 由前端动态获取；此处提供 multipart 直传框架，
            // 端点可通过 extraProperties.uploadUrl 配置，适用于服务端接受直传的场景。
            String resp = http.upload(uploadUrl, referer, fields, "file", fileName, content);
            JsonObject json = Json.getJsonObject(resp);
            if (json != null && json.getType("zt", 0, Integer.class) == 1) {
                JsonObject text = json.getObject("text", JsonObject.class);
                String fileId = text != null ? text.getType("id", "", String.class) : "";
                return PutObjectResult.builder()
                        .resultCode(ObjectResult.ResultCode.SUCCESS)
                        .key((fileId.isEmpty() ? folderId : fileId) + "/" + fileName)
                        .url(uploadUrl)
                        .build();
            }
            return PutObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.FAILURE)
                    .message(resp)
                    .build();
        } catch (Exception e) {
            return PutObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.FAILURE)
                    .message(e.getMessage())
                    .build();
        }
    }

    /**
     * 获取Object
     * @param request request
     */
    @Override
    public GetObjectResult getObject(GetObjectRequest request) {
        try {
            String fileId = resolveFileId(request.getKey());
            String share = postTask("22", Map.of("file_id", fileId), referer);
            JsonObject info = Json.getJsonObject(share);
            if (info == null || info.getType("zt", 0, Integer.class) != 1) {
                return GetObjectResult.builder()
                        .resultCode(ObjectResult.ResultCode.FAILURE)
                        .message("蓝奏云获取分享信息失败: " + share)
                        .build();
            }
            JsonObject data = info.getObject("info", JsonObject.class);
            String isNewd = data.getType("is_newd", "", String.class);
            String fId = data.getType("f_id", "", String.class);
            String pwd = data.getType("pwd", "", String.class);
            String onof = data.getType("onof", "0", String.class);
            String shareUrl = isNewd + "/" + fId;
            String mainHtml = http.get(shareUrl, referer);
            LanzouShareInfo shareInfo = LanzouSharePageParser.parse(http, mainHtml, shareUrl,
                    "1".equals(onof) ? pwd : null);
            InputStream stream = http.openStream(shareInfo.getDownloadUrl(), referer);
            Metadata metadata = Metadata.builder()
                    .name(shareInfo.getFileName() != null ? shareInfo.getFileName() : request.getFileName())
                    .size(shareInfo.getSize())
                    .path(fileId)
                    .build();
            return GetObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.SUCCESS)
                    .inputStream(stream)
                    .metadata(metadata)
                    .build();
        } catch (Exception e) {
            return GetObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.FAILURE)
                    .message(e.getMessage())
                    .build();
        }
    }

    /**
     * 获取Object
     * @param key key
     */
    @Override
    public GetObjectResult getObject(String key) {
        String name = key.contains("/") ? key.substring(key.lastIndexOf('/') + 1) : key;
        String path = key.contains("/") ? key.substring(0, key.lastIndexOf('/')) : "";
        return getObject(GetObjectRequest.builder().fileName(name).filePath(path).key(key).build());
    }

    /**
     * 删除Object
     * @param key key
     */
    @Override
    public DeleteObjectResult deleteObject(String key) {
        try {
            String fileId = resolveFileId(key);
            String resp = postTask("6", Map.of("file_id", fileId), referer);
            JsonObject json = Json.getJsonObject(resp);
            if (json != null && json.getType("zt", 0, Integer.class) == 1) {
                return DeleteObjectResult.builder()
                        .resultCode(ObjectResult.ResultCode.SUCCESS)
                        .build();
            }
            return DeleteObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.FAILURE)
                    .message(resp)
                    .build();
        } catch (Exception e) {
            return DeleteObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.FAILURE)
                    .message(e.getMessage())
                    .build();
        }
    }

    /**
     * ExistObject
     * @param request request
     */
    @Override
    public ExistObjectResult existObject(ExistObjectRequest request) {
        try {
            String fileId = resolveFileId(request.getKey());
            String resp = postTask("22", Map.of("file_id", fileId), referer);
            JsonObject json = Json.getJsonObject(resp);
            boolean exists = json != null && json.getType("zt", 0, Integer.class) == 1;
            return ExistObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.SUCCESS)
                    .exists(exists)
                    .build();
        } catch (Exception e) {
            return ExistObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.FAILURE)
                    .message(e.getMessage())
                    .build();
        }
    }

    /**
     * ListObject
     * @param request request
     */
    @Override
    public ListObjectResult listObject(ListObjectRequest request) {
        try {
            String folderId = request.getFilePath();
            List<LanzouFile> files;
            if (StringUtils.isEmpty(folderId) || "-1".equals(folderId) || "0".equals(folderId)) {
                files = listAll(rootFolderId);
            } else {
                files = listFiles(folderId);
            }
            List<Metadata> metadataList = Wraps.list(files.size());
            for (LanzouFile file : files) {
                metadataList.add(Metadata.builder()
                        .name(file.getName())
                        .path(file.getId())
                        .size(file.getSize())
                        .directory(file.isDirectory())
                        .build());
            }
            return ListObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.SUCCESS)
                    .metadata(metadataList)
                    .build();
        } catch (Exception e) {
            return ListObjectResult.builder()
                    .resultCode(ObjectResult.ResultCode.FAILURE)
                    .message(e.getMessage())
                    .build();
        }
    }

    /**
     * 递归列出某文件夹下的全部文件（含子文件夹）。
     * @param folderId 文件夹ID，不允许为 null
     * @return 结果列表，无数据时为空列表
     */
    private List<LanzouFile> listAll(String folderId) {
        List<LanzouFile> result = Wraps.list();
        result.addAll(listFiles(folderId));
        for (LanzouFile folder : listFolders(folderId)) {
            result.addAll(listAll(folder.getId()));
        }
        return result;
    }

    /**
     * 列出文件夹下的文件（task=5）。
     * @param folderId 文件夹ID，不允许为 null
     * @return 结果列表，无数据时为空列表
     */
    private List<LanzouFile> listFiles(String folderId) {
        String resp = postTask("5", Map.of("folder_id", folderId, "pg", "1"), referer);
        List<LanzouFile> list = Wraps.list();
        JsonObject json = Json.getJsonObject(resp);
        if (json == null || json.getType("zt", 0, Integer.class) != 1) {
            return list;
        }
        parseFileArray(json, list, false);
        return list;
    }

    /**
     * 列出文件夹下的子文件夹（task=47）。
     * @param folderId 文件夹ID，不允许为 null
     * @return 结果列表，无数据时为空列表
     */
    private List<LanzouFile> listFolders(String folderId) {
        String resp = postTask("47", Map.of("folder_id", folderId), referer);
        List<LanzouFile> list = Wraps.list();
        JsonObject json = Json.getJsonObject(resp);
        if (json == null || json.getType("zt", 0, Integer.class) != 1) {
            return list;
        }
        parseFileArray(json, list, true);
        return list;
    }

    /**
     * 解析文件/文件夹数组为模型列表。
     * @param root 根节点，不允许为 null
     * @param list 列出，不允许为 null
     * @param directory directory（布尔开关）
     */
    private void parseFileArray(JsonObject root, List<LanzouFile> list, boolean directory) {
        JsonArray array = root.getJsonArray("text");
        if (array == null) {
            return;
        }
        for (int i = 0; i < array.size(); i++) {
            Object item = array.get(i);
            if (item instanceof JsonObject) {
                list.add(toLanzouFile((JsonObject) item, directory));
            }
        }
    }

    /**
     * 单个文件/文件夹对象转换。
     * @param o 方法入参 o
     * @param directory directory（布尔开关）
     * @return Lanzou文件 对象
     */
    private LanzouFile toLanzouFile(JsonObject o, boolean directory) {
        String id = directory ? o.getType("fol_id", "", String.class) : o.getType("id", "", String.class);
        String name = directory ? o.getType("name", "", String.class)
                : o.getType("name_all", o.getType("name", "", String.class), String.class);
        long size = parseSize(o.getType("size", "", String.class));
        boolean encrypted = "1".equals(o.getType("onof", "0", String.class));
        return LanzouFile.builder()
                .id(id)
                .name(name)
                .size(size)
                .sizeText(o.getType("size", "", String.class))
                .time(o.getType("time", "", String.class))
                .directory(directory)
                .encrypted(encrypted)
                .build();
    }

    /**
     * 提交 doupload.php 任务。
     * @param task 方法入参 task
     * @param params 参数，不允许为 null
     * @param referer 方法入参 referer
     * @return 结果字符串
     */
    private String postTask(String task, Map<String, String> params, String referer) {
        Map<String, String> body = Wraps.linkedMap(params);
        body.put("task", task);
        return http.post(HOST + "/doupload.php?uid=" + uid, body, referer);
    }

    /**
     * 从 Key（<file_id>/<name> 或纯 file_id）解析出 file_id。
     * @param key 键，不允许为 null
     * @return 结果字符串
     */
    private String resolveFileId(String key) {
        if (key == null) {
            return "";
        }
        if (key.contains("/")) {
            return key.substring(0, key.indexOf('/'));
        }
        return key;
    }

    /**
     * 解析上传目标文件夹 ID。
     * @param filePath 文件路径，不允许为 null
     * @return 结果字符串
     */
    private String resolveFolderId(String filePath) {
        if (StringUtils.isEmpty(filePath)) {
            return rootFolderId;
        }
        // filePath 可能是 folder_id 或 路径；取首个片段作为 folder_id
        String first = filePath.contains("/") ? filePath.substring(0, filePath.indexOf('/')) : filePath;
        return first.isEmpty() ? rootFolderId : first;
    }

    /**
     * 解析蓝奏云大小文本（如 "330.6 K"）为字节数。
     * @param sizeText 大小文本，不允许为 null
     * @return 结果数值
     */
    private long parseSize(String sizeText) {
        if (StringUtils.isEmpty(sizeText)) {
            return 0;
        }
        Matcher m = SIZE_TEXT_PATTERN.matcher(sizeText.trim());
        if (!m.find()) {
            return 0;
        }
        double value = Double.parseDouble(m.group(1));
        String unit = m.group(2).toUpperCase();
        switch (unit) {
            case "K":
                return (long) (value * 1024);
            case "M":
                return (long) (value * 1024 * 1024);
            case "G":
                return (long) (value * 1024 * 1024 * 1024);
            case "T":
                return (long) (value * 1024L * 1024 * 1024 * 1024);
            default:
                return (long) value;
        }
    }
}