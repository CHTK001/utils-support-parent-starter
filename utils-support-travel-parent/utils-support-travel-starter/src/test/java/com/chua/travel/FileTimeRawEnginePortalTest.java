package com.chua.travel;

import com.chua.common.support.task.clean.CleanPolicy;
import com.chua.travel.diff.RowDiffer;
import com.chua.travel.engine.FileTimeRawEngine;
import com.chua.travel.model.TimeRawQuery;
import com.chua.travel.model.TimeRawRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 文件回溯引擎门户测试：真实文件系统（临时目录），含重启载入与清理重写。
 */
class FileTimeRawEnginePortalTest {

    /**
     * 临时目录。
     */
    @TempDir
    Path dir;

    /**
     * 写入、读取、重启载入、按最大条数清理。
     */
    @Test
    void appendsReadsRestartsAndPurges() throws Exception {
        FileTimeRawEngine engine = new FileTimeRawEngine().withDirectory(dir.toString());
        long now = System.currentTimeMillis();
        for (int id = 1; id <= 3; id++) {
            Map<String, Object> row = Map.of("id", id, "name", "n" + id);
            engine.append(new TimeRawRecord(0L, "db-change", "ds-1", "demo", "orders", "INSERT",
                    RowDiffer.pkHash(row, Set.of("id")), null, row, RowDiffer.changedMap(null, row),
                    "", now, now, 0L, 0L, "", "", "", Map.of()));
        }
        assertEquals(3L, engine.count(TimeRawQuery.all()), "三条写入应全部可回溯");
        assertFalse(engine.shardTables().isEmpty(), "必须产生分片文件");
        assertTrue(Files.list(dir).anyMatch(path -> path.getFileName().toString().endsWith(".jsonl")),
                "目录里必须有 JSONL 分片文件");

        FileTimeRawEngine reloaded = new FileTimeRawEngine().withDirectory(dir.toString());
        assertEquals(3L, reloaded.count(TimeRawQuery.all()), "重启（新实例）必须从文件载入三条记录");
        assertEquals(1L, reloaded.count(TimeRawQuery.ofRow("demo", "orders",
                RowDiffer.pkHash(Map.of("id", 2, "name", "n2"), Set.of("id")))), "行版本链必须命中");

        int purged = reloaded.purge(CleanPolicy.ofCount(1), 0);
        assertEquals(2, purged, "最大条数 1 应清掉最旧的 2 条");
        assertEquals(1L, reloaded.count(TimeRawQuery.all()), "清理后只剩一条");

        FileTimeRawEngine third = new FileTimeRawEngine().withDirectory(dir.toString());
        assertEquals(1L, third.count(TimeRawQuery.all()), "清理结果必须落盘（重载后仍为一条）");
    }
}
