package com.chua.cloudflare.support.api;

import com.chua.cloudflare.support.CloudflareClient;
import com.chua.cloudflare.support.CloudflareConfig;
import com.chua.cloudflare.support.CloudflarePage;
import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.utils.StringUtils;

import java.util.List;
import java.util.Map;

/**
 * Cloudflare Pages 域门面。
 *
 * <p>覆盖 Pages 项目（列表 / 详情 / 创建 / 删除）与项目部署（列表）。</p>
 *
 * <pre>{@code
 * CloudflareClient client = new CloudflareClient(config);
 * PagesApi pages = client.pages();
 *
 * CloudflarePage projects = pages.listProjects();
 * Map<String, Object> project = pages.createProject(Map.of("name", "my-site"));
 * pages.listDeployments("my-site");
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class PagesApi {

    /**
    * Cloudflare API 客户端
    */
    private final CloudflareClient client;

    /**
    * 构造 Pages 门面。
    *
    * @param client Cloudflare 客户端
    */
    public PagesApi(CloudflareClient client) {
        this.client = client;
    }

    /**
    * 项目基础路径（{@code /accounts/{account_id}/pages/projects}）。
    *
    * @return 项目基础路径
    * @throws IllegalStateException accountId 未配置时抛出
    */
    private String projectBasePath() {
        CloudflareConfig config = client.getConfig();
        String accountId = config.getAccountId();
        if (StringUtils.isEmpty(accountId)) {
            throw new IllegalStateException("CloudflareConfig.accountId is not configured");
        }
        return "/accounts/" + accountId + "/pages/projects";
    }

    /**
    * 列出 Pages 项目。
    *
    * @param params 查询参数：{@code page}、{@code per_page}
    * @return 分页结果
    */
    public CloudflarePage listProjects(Map<String, String> params) {
        return client.page(projectBasePath(), params);
    }

    /**
    * 列出全部 Pages 项目（自动翻页聚合）。
    *
    * @param params 查询参数（可空）
    * @return 全部项目
    */
    public List<Map<String, Object>> listAllProjects(Map<String, String> params) {
        return client.listAll(projectBasePath(), params);
    }

    /**
    * 取单个 Pages 项目。
    *
    * @param projectName 项目名
    * @return 项目映射
    */
    public Map<String, Object> getProject(String projectName) {
        return asMap(client.get(projectBasePath() + "/" + projectName));
    }

    /**
    * 创建 Pages 项目。
    *
    * @param payload 创建参数：{@code name}、{@code production_branch}、{@code source}、
    *                {@code build_config}、{@code deployment_configs}
    * @return 新建项目映射
    */
    public Map<String, Object> createProject(Object payload) {
        return asMap(client.post(projectBasePath(), payload));
    }

    /**
    * 删除 Pages 项目。
    *
    * @param projectName 项目名
    */
    public void deleteProject(String projectName) {
        client.delete(projectBasePath() + "/" + projectName);
    }

    /**
    * 列出某项目的部署。
    *
    * @param projectName 项目名
    * @param params 查询参数：{@code page}、{@code per_page}、{@code filter}
    * @return 分页结果
    */
    public CloudflarePage listDeployments(String projectName, Map<String, String> params) {
        return client.page(projectBasePath() + "/" + projectName + "/deployments", params);
    }

    /**
    * 列出某项目的全部部署（自动翻页聚合）。
    *
    * @param projectName 项目名
    * @param params 查询参数（可空）
    * @return 全部部署
    */
    public List<Map<String, Object>> listAllDeployments(String projectName, Map<String, String> params) {
        return client.listAll(projectBasePath() + "/" + projectName + "/deployments", params);
    }

    /**
    * 将响应节点安全转为映射。
    *
    * @param result 响应结果
    * @return 映射，非映射时返回空映射
    */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object result) {
        if (result instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        return Wraps.<String, Object>linkedMap();
    }
}
