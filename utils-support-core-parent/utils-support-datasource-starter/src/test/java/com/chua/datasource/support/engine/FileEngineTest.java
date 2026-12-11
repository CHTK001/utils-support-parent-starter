package com.chua.datasource.support.engine;

import com.chua.common.support.lang.datasource.engine.Engine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FileEngine} 门户测试：CSV / JSON 数据源的真实查询链路。
 *
 * <p>门户入口 = {@code Engine.create("file")}；链路 = 本地文件 → {@code load} 到内存 →
 * SQL 查询/写入 → 自动回写文件 → 重新 load 复核。断言落在「查出来的行与值」上，
 * 不 mock 产品逻辑。</p>
 */
class FileEngineTest {

    private static final String CSV = "id,name,age\n1,Alice,20\n2,Bob,17\n3,Cara,30\n";

    private static FileEngine csvEngine(Path dir) throws Exception {
        Path csv = dir.resolve("users.csv");
        Files.writeString(csv, CSV, StandardCharsets.UTF_8);
        FileEngine engine = (FileEngine) Engine.create("file");
        assertNotNull(engine, "file 引擎必须已注册");
        engine.load("users", csv.toString());
        return engine;
    }

    /**
     * CSV/JSON 是无类型文件，同一值可能以 String 或 Number 出现；比较时统一转文本。
     */
    private static List<Map<String, String>> asText(List<Map<String, Object>> rows) {
        return rows.stream().map(row -> {
            Map<String, String> text = new LinkedHashMap<>();
            row.forEach((key, value) -> text.put(key, value == null ? null : String.valueOf(value)));
            return text;
        }).toList();
    }

    @Test
    void csvSelectCountAliasAndWhere(@TempDir Path dir) throws Exception {
        FileEngine engine = csvEngine(dir);

        List<Map<String, Object>> all = engine.querySql("select * from users");
        assertEquals(3, all.size(), "CSV 三行必须全部读出");
        assertEquals("Alice", all.get(0).get("name"));

        List<Map<String, Object>> counted = engine.querySql("select count(*) as c from users");
        assertEquals(1, counted.size());
        assertEquals(3, ((Number) counted.get(0).get("c")).intValue(),
                "COUNT(*) 必须支持 AS 别名并以别名回传，实际 " + counted);

        List<Map<String, Object>> filtered = engine.querySql("select id,name from users where age > 18");
        assertEquals(2, filtered.size(), "age > 18 应命中 Alice 与 Cara，实际 " + filtered);
        assertEquals(List.of("1", "3"), filtered.stream().map(r -> String.valueOf(r.get("id"))).toList());

        List<Map<String, Object>> aliased =
                engine.querySql("select id as uid, name as n from users where id = 1");
        assertEquals(1, aliased.size());
        assertTrue(aliased.get(0).containsKey("uid"), "列别名必须生效，实际 " + aliased);
        assertTrue(aliased.get(0).containsKey("n"), "列别名必须生效，实际 " + aliased);
        assertFalse(aliased.get(0).containsKey("id"), "有别名时不应再输出原列名");
        assertEquals("Alice", aliased.get(0).get("n"));
    }

    @Test
    void mutationsPersistToCsvAndSurviveReload(@TempDir Path dir) throws Exception {
        FileEngine engine = csvEngine(dir);

        assertEquals(1, engine.executeSql("update users set age = 21 where id = 1"));
        assertEquals(1, engine.executeSql("insert into users (id,name,age) values (4,'Dora',22)"));
        assertEquals(1, engine.executeSql("delete from users where id = 2"));

        List<Map<String, Object>> current = engine.querySql("select id,name,age from users");
        assertEquals(3, current.size());
        assertEquals(List.of("1", "3", "4"), current.stream()
                .map(r -> String.valueOf(r.get("id"))).toList());
        assertEquals("21", String.valueOf(current.get(0).get("age")), "更新必须落在内存视图");

        engine.save("users");

        FileEngine reloaded = (FileEngine) Engine.create("file");
        reloaded.load("users", dir.resolve("users.csv").toString());
        List<Map<String, Object>> persisted = reloaded.querySql("select id,name,age from users");
        assertEquals(asText(current), asText(persisted), "写入必须回写 CSV 并在 reload 后保持一致");
    }

    @Test
    void jsonArrayLoadsAndQueries(@TempDir Path dir) throws Exception {
        Path json = dir.resolve("people.json");
        Files.writeString(json,
                "[{\"id\":1,\"name\":\"Ann\"},{\"id\":2,\"name\":\"Ben\"}]", StandardCharsets.UTF_8);

        FileEngine engine = (FileEngine) Engine.create("file");
        engine.load("people", json.toString());

        assertEquals(2, engine.querySql("select * from people").size());
        List<Map<String, Object>> filtered = engine.querySql("select name from people where id = 2");
        assertEquals(1, filtered.size());
        assertEquals("Ben", filtered.get(0).get("name"));
    }

    @Test
    void unsupportedExtensionIsRejected(@TempDir Path dir) throws Exception {
        Path txt = dir.resolve("data.txt");
        Files.writeString(txt, "x", StandardCharsets.UTF_8);
        FileEngine engine = (FileEngine) Engine.create("file");
        assertThrows(UnsupportedOperationException.class,
                () -> engine.load("data", txt.toString()),
                "非表格类扩展名必须显式拒绝，不能静默当空表");
    }
}
