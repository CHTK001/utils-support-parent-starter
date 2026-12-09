package com.chua.common.support.datasearch.skill.spi;

import com.chua.common.support.ai.skill.SkillDefinition;
import com.chua.common.support.datasearch.skill.offline.AbstractAgentSkillOfflineProvider;
import com.chua.common.support.spi.ServiceProvider;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SkillOfflineProvider} 单元测试：SPI 注册、默认契约、
 * 临时目录扫描、描述三级回退与不安全技能名拒绝。
 *
 * <p>离线口径：全部在临时目录内操作，不发起任何网络请求。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class SkillOfflineProviderTest {

    /**
     * 索引中的实现数量。
     */
    private static final int EXPECTED_COUNT = 43;

    /**
     * SPI 注册：索引实现全部注册且可解析。
     */
    @Test
    void allProvidersRegistered() {
        Set<String> names = ServiceProvider.of(SkillOfflineProvider.class).getExtensions();

        assertEquals(EXPECTED_COUNT, names.size(), "应注册 43 个离线技能源");
        for (String name : names) {
            assertNotNull(ServiceProvider.of(SkillOfflineProvider.class).getExtension(name),
                    "扩展名应可解析: " + name);
        }
    }

    /**
     * 默认契约：未覆写时全部返回空 / false / null。
     */
    @Test
    void defaultContractHoldsForAllInstances() {
        SkillOfflineProvider bare = new SkillOfflineProvider() {
            @Override
            public String name() {
                return "bare";
            }
        };

        assertTrue(bare.getSkills().isEmpty(), "默认 getSkills 应返回空列表");
        assertTrue(bare.listAgentSkills().isEmpty(), "默认 listAgentSkills 应返回空列表");
        assertFalse(bare.isInstalled(), "默认 isInstalled 应返回 false");
        assertFalse(bare.install("c", "s"), "默认 install 应返回 false");
        assertFalse(bare.uninstall("c", "s"), "默认 uninstall 应返回 false");
        assertNull(bare.resolveSkillPath("x"), "默认 resolveSkillPath 应返回空");
    }

    /**
     * 扩展名映射覆盖全部注册名（小写查询也可解析）。
     */
    @Test
    void listMappingCoversAllNames() {
        ServiceProvider<SkillOfflineProvider> provider = ServiceProvider.of(SkillOfflineProvider.class);
        for (String name : provider.getExtensions()) {
            assertNotNull(provider.getExtension(name.toLowerCase()),
                    "小写扩展名应可解析: " + name);
        }
    }

    /**
     * 每个实例的 name() 与注册名一致（大小写不敏感）。
     */
    @Test
    void nameMatchesSpiNameForEveryInstance() {
        ServiceProvider<SkillOfflineProvider> provider = ServiceProvider.of(SkillOfflineProvider.class);
        for (String name : provider.getExtensions()) {
            SkillOfflineProvider instance = provider.getExtension(name);
            assertNotNull(instance, "扩展名应可解析: " + name);
            assertEquals(name.toUpperCase(), instance.name().toUpperCase(),
                    "name() 应与注册名一致: " + name);
        }
    }

    /**
     * 技能名必须是单层路径段，带分隔符 / 盘符 / 点名的名称返回空。
     */
    @Test
    void resolveSkillPathRejectsUnsafeNames(@TempDir Path tempDir) throws IOException {
        Path skills = tempDir.resolve("skills");
        Files.createDirectories(skills.resolve("good"));
        Files.writeString(skills.resolve("good").resolve("SKILL.md"),
                "---\ndescription: good skill\n---\n", java.nio.charset.StandardCharsets.UTF_8);
        Files.writeString(skills.resolve("rule.md"), "# rule",
                java.nio.charset.StandardCharsets.UTF_8);

        TestSkillProvider provider = new TestSkillProvider(tempDir);

        assertNull(provider.resolveSkillPath("../etc"), "上级路径应拒绝");
        assertNull(provider.resolveSkillPath("a/b"), "正斜杠路径应拒绝");
        assertNull(provider.resolveSkillPath("a\\b"), "反斜杠路径应拒绝");
        assertNull(provider.resolveSkillPath(".."), "上级目录名应拒绝");
        assertNull(provider.resolveSkillPath("."), "当前目录名应拒绝");
        assertNull(provider.resolveSkillPath(""), "空名应拒绝");
        assertNull(provider.resolveSkillPath(null), "null 名应拒绝");

        assertNotNull(provider.resolveSkillPath("good"), "合法目录技能应可解析");
        Path rule = provider.resolveSkillPath("rule");
        assertNotNull(rule, "合法单文件技能应可解析");
        assertTrue(Files.isRegularFile(rule));
    }

    /**
     * 描述提取三级回退：front-matter → 正文 description 行 → Markdown 标题 → 空串。
     */
    @Test
    void descriptionExtractionFallbacks(@TempDir Path tempDir) throws IOException {
        Path skills = tempDir.resolve("skills");
        writeSkill(skills, "a", "---\nname: a\ndescription: \"front desc\"\n---\n# H\n");
        writeSkill(skills, "b", "description: plain desc\n# H\n");
        writeSkill(skills, "c", "# Heading Only\n");
        writeSkill(skills, "d", "\n");

        TestSkillProvider provider = new TestSkillProvider(tempDir);
        Map<String, String> descriptions = provider.listAgentSkills().stream()
                .collect(Collectors.toMap(SkillDefinition::getName, SkillDefinition::getDescription));

        assertEquals("front desc", descriptions.get("a"), "front-matter 描述优先");
        assertEquals("plain desc", descriptions.get("b"), "正文 description 行次之");
        assertEquals("Heading Only", descriptions.get("c"), "标题再次之");
        assertEquals("", descriptions.get("d"), "无描述应为空串");
    }

    /**
     * 临时技能目录扫描：目录技能与单文件规则均被发现。
     */
    @Test
    void scansTempSkillDirectory(@TempDir Path tempDir) throws IOException {
        Path skills = tempDir.resolve("skills");
        writeSkill(skills, "alpha", "---\ndescription: alpha skill\n---\n");
        Files.writeString(skills.resolve("beta.mdc"), "# beta",
                java.nio.charset.StandardCharsets.UTF_8);

        TestSkillProvider provider = new TestSkillProvider(tempDir);
        List<SkillDefinition> found = provider.listAgentSkills();
        Set<String> names = found.stream().map(SkillDefinition::getName).collect(Collectors.toSet());

        assertEquals(2, found.size(), "应扫描出 2 个技能");
        assertTrue(names.contains("alpha"), "目录技能应被发现");
        assertTrue(names.contains("beta"), "单文件规则应被发现");
    }

    /**
     * 写入一个目录技能。
     *
     * @param skills 技能根目录
     * @param name   技能名
     * @param body   SKILL.md 内容
     * @throws IOException 写文件失败
     */
    private static void writeSkill(Path skills, String name, String body) throws IOException {
        Path dir = skills.resolve(name);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("SKILL.md"), body, java.nio.charset.StandardCharsets.UTF_8);
    }

    /**
     * 测试用离线技能提供者（根目录指向临时目录）。
     */
    private static final class TestSkillProvider extends AbstractAgentSkillOfflineProvider {

        /**
         * 技能根目录。
         */
        private final Path root;

        /**
         * @param root 技能根目录
         */
        TestSkillProvider(Path root) {
            this.root = root;
        }

        @Override
        protected String configDir() {
            return "test-skill";
        }

        @Override
        protected List<Path> skillRoots() {
            return List.of(root);
        }

        @Override
        public String name() {
            return "test-skill";
        }
    }
}
