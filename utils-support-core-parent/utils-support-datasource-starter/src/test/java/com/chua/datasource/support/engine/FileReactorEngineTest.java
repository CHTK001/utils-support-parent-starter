package com.chua.datasource.support.engine;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * {@link ReactorEngine} 门户测试：异步文件引擎的 CSV / JSON 真实查询链路。
 *
 * <p>门户入口 = {@code ReactorEngine.create("file")}；加载走 {@code AsynchronousFileChannel}，
 * 查询/写入复用内存 SQL 解析器，写入会回写源文件。断言落在「查出来的行与值」上。</p>
 */
class FileReactorEngineTest {

    private static final String CSV = "id,name,age\n1,Alice,20\n2,Bob,17\n3,Cara,30\n";

    private static FileReactorEngine csvEngine(Path dir) throws Exception {
        Path csv = dir.resolve("users.csv");
        Files.writeString(csv, CSV, StandardCharsets.UTF_8);
        FileReactorEngine engine = (FileReactorEngine) ReactorEngine.create("file");
        assertNotNull(engine, "file 异步引擎必须已注册");
        engine.load("users", csv.toString()).block();
        return engine;
    }

    private static List<Map<String, String>> asText(List<Map<String, Object>> rows) {
        return rows.stream().map(row -> {
            Map<String, String> text = new LinkedHashMap<>();
            row.forEach((key, value) -> text.put(key, value == null ? null : String.valueOf(value)));
            return text;
        }).toList();
    }

    @Test
    void createResolvesFileImplementation() {
        assertInstanceOf(FileReactorEngine.class, ReactorEngine.create("file"));
        assertNull(ReactorEngine.create("no-such-engine"));
    }

    @Test
    void csvLoadSelectCountAliasAndWhere(@TempDir Path dir) throws Exception {
        FileReactorEngine engine = csvEngine(dir);

        List<Map<String, Object>> all = engine.query("select * from users").collectList().block();
        assertNotNull(all);
        assertEquals(3, all.size(), "CSV 三行必须全部读出");

        List<Map<String, Object>> counted =
                engine.query("select count(*) as c from users").collectList().block();
        assertNotNull(counted);
        assertEquals(1, counted.size());
        assertEquals("3", String.valueOf(counted.get(0).get("c")),
                "COUNT(*) 必须支持 AS 别名，实际 " + counted);

        List<Map<String, Object>> filtered =
                engine.query("select id,name from users where age > 18").collectList().block();
        assertNotNull(filtered);
        assertEquals(2, filtered.size(), "age > 18 应命中 Alice 与 Cara，实际 " + filtered);
        assertEquals(List.of("1", "3"),
                filtered.stream().map(r -> String.valueOf(r.get("id"))).toList());
    }

    @Test
    void mutationsPersistToCsvAndSurviveReload(@TempDir Path dir) throws Exception {
        FileReactorEngine engine = csvEngine(dir);

        assertEquals(1, engine.execute("update users set age = 21 where id = 1").block());
        assertEquals(1, engine.execute("insert into users (id,name,age) values (4,'Dora',22)").block());
        assertEquals(1, engine.execute("delete from users where id = 2").block());

        List<Map<String, Object>> current =
                engine.query("select id,name,age from users").collectList().block();
        assertNotNull(current);
        assertEquals(List.of("1", "3", "4"),
                current.stream().map(r -> String.valueOf(r.get("id"))).toList());
        assertEquals("21", String.valueOf(current.get(0).get("age")));

        FileReactorEngine reloaded = (FileReactorEngine) ReactorEngine.create("file");
        reloaded.load("users", dir.resolve("users.csv").toString()).block();
        List<Map<String, Object>> persisted =
                reloaded.query("select id,name,age from users").collectList().block();
        assertEquals(asText(current), asText(persisted), "写入必须回写 CSV 并在 reload 后一致");
    }

    @Test
    void jsonArrayLoadsAndQueries(@TempDir Path dir) throws Exception {
        Path json = dir.resolve("people.json");
        Files.writeString(json,
                "[{\"id\":1,\"name\":\"Ann\"},{\"id\":2,\"name\":\"Ben\"}]", StandardCharsets.UTF_8);

        FileReactorEngine engine = (FileReactorEngine) ReactorEngine.create("file");
        engine.load("people", json.toString()).block();

        List<Map<String, Object>> all = engine.query("select * from people").collectList().block();
        assertNotNull(all);
        assertEquals(2, all.size());

        List<Map<String, Object>> filtered =
                engine.query("select name from people where id = 2").collectList().block();
        assertNotNull(filtered);
        assertEquals(1, filtered.size());
        assertEquals("Ben", String.valueOf(filtered.get(0).get("name")));
    }
}
