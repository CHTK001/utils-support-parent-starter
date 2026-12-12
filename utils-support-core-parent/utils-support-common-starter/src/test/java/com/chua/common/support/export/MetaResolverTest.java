package com.chua.common.support.export;

import com.chua.common.support.export.annotation.ExportColumn;
import com.chua.common.support.export.annotation.ExportSheet;
import com.chua.common.support.export.meta.ColumnMeta;
import com.chua.common.support.export.meta.ColumnType;
import com.chua.common.support.export.meta.DocumentMeta;
import com.chua.common.support.export.resolver.MetaResolvers;
import com.chua.common.support.export.spi.MetaResolver;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link MetaResolver} 门户测试：解析器链分层覆盖的真实结果。
 *
 * <p>门户入口 = {@link MetaResolvers#resolve(Class)}（链调度器）与
 * {@code ServiceProvider.of(MetaResolver.class)} 注册表；
 * 断言落在「反射兜底推断类型/标题、Export 注解覆盖列名/顺序/宽度/类型、
 * static/transient 跳过、工作表名与标题、Map 样本补列、三方无库时 supports=false」上。
 * 链中同一实现按别名重复出现属 SPI 别名口径，不在此断言条数。</p>
 */
class MetaResolverTest {

    @ExportSheet(name = "用户明细", title = "用户列表")
    static class UserVo {
        @ExportColumn(name = "用户编号", order = 1, width = 18)
        private String code;
        private String userName;
        @ExportColumn(name = "注册时间", order = 3, type = ColumnType.DATETIME, dateFormat = "yyyy-MM-dd HH:mm:ss")
        private LocalDateTime createdAt;
        private int age;
        private boolean active;
        private static String STATIC_FIELD = "x";
        private transient String tempField = "y";
    }

    static class PlainVo {
        private String userName;
        private int totalScore;
    }

    @Test
    void allResolversAreRegisteredAndChainIsOrdered() {
        Set<String> names = ServiceProvider.of(MetaResolver.class).getExtensions();
        for (String expected : new String[]{"JAVABEAN", "THIRD-PARTY", "EXPORT"}) {
            assertTrue(names.contains(expected), "注册表必须含 " + expected + "，实际 " + names);
        }
        List<MetaResolver> chain = MetaResolvers.chain();
        assertFalse(chain.isEmpty());
        int prev = Integer.MIN_VALUE;
        for (MetaResolver resolver : chain) {
            int priority = MetaResolvers.priority(resolver);
            assertTrue(priority >= prev, "链必须按 priority 升序，实际 " + chain.stream().map(MetaResolvers::priority).toList());
            prev = priority;
        }
        // 三方解析器在本类路径无 EasyExcel/FastExcel 时 supports=false（自动跳过，不抛）
        MetaResolver thirdParty = ServiceProvider.of(MetaResolver.class).getExtension("third-party");
        assertNotNull(thirdParty);
        assertFalse(thirdParty.supports(UserVo.class), "无三方库时 third-party 必须 supports=false");
    }

    @Test
    void exportAnnotationsOverrideReflectedColumns() {
        DocumentMeta meta = MetaResolvers.resolve(UserVo.class);
        assertEquals("用户明细", meta.resolveSheetName(), "@ExportSheet name 必须覆盖工作表名");
        assertEquals("用户列表", meta.getTitle(), "@ExportSheet title 必须生效");
        assertEquals(UserVo.class, meta.getType());

        ColumnMeta code = meta.find("code").orElseThrow();
        assertEquals("用户编号", code.getName(), "@ExportColumn 名称必须覆盖反射标题");
        assertEquals(18, code.getWidth(), "注解宽度必须生效");

        ColumnMeta createdAt = meta.find("createdAt").orElseThrow();
        assertEquals(ColumnType.DATETIME, createdAt.getType(), "注解类型必须覆盖反射推断");
        assertEquals("注册时间", createdAt.getName());

        // 未加注解的列走反射兜底：驼峰转标题、类型按字段类型推断
        ColumnMeta userName = meta.find("userName").orElseThrow();
        assertEquals("User Name", userName.getName());
        assertEquals(ColumnType.TEXT, userName.getType());
        assertEquals(ColumnType.INTEGER, meta.find("age").orElseThrow().getType());
        assertEquals(ColumnType.BOOLEAN, meta.find("active").orElseThrow().getType());

        assertFalse(meta.hasColumn("STATIC_FIELD"), "static 字段必须跳过");
        assertFalse(meta.hasColumn("tempField"), "transient 字段必须跳过");
    }

    @Test
    void plainPojoColumnsAreInferredByReflection() {
        DocumentMeta meta = MetaResolvers.resolve(PlainVo.class);
        List<ColumnMeta> columns = meta.visibleColumns();
        assertEquals(2, columns.size());
        assertEquals("userName", columns.get(0).getProperty());
        assertEquals("User Name", columns.get(0).getName());
        assertEquals(ColumnType.TEXT, columns.get(0).getType());
        assertEquals("totalScore", columns.get(1).getProperty());
        assertEquals("Total Score", columns.get(1).getName());
        assertEquals(ColumnType.INTEGER, columns.get(1).getType());
        assertEquals(List.of("User Name", "Total Score"), meta.headers());
    }

    @Test
    void sampleRowsInferColumnsForMapTypes() {
        DocumentMeta meta = new DocumentMeta();
        MetaResolvers.inferFromSample(List.of(
                Map.of("user_name", "张三", "score", 98),
                Map.of("score", 100, "level", "高级")), meta);
        assertEquals(3, meta.visibleColumns().size(), "两行样本键须合并为三列");
        assertEquals(ColumnType.INTEGER, meta.find("score").orElseThrow().getType(),
                "样本值类型必须从首个非空值推断");
        assertEquals(ColumnType.TEXT, meta.find("user_name").orElseThrow().getType());
        assertEquals(ColumnType.TEXT, meta.find("level").orElseThrow().getType());
    }

    @Test
    void visibleColumnsExcludeIgnoredAndSortByOrder() {
        DocumentMeta meta = MetaResolvers.resolve(UserVo.class);
        List<String> props = meta.visibleColumns().stream().map(ColumnMeta::getProperty).toList();
        // code(order=1 注解) 与 userName(反射 order 序号 1) 同 order 时按声明顺序；createdAt(order=3)
        assertTrue(props.indexOf("code") < props.indexOf("createdAt"), "order 小的列必须在前: " + props);
        assertTrue(props.containsAll(List.of("code", "userName", "createdAt", "age", "active")));
    }
}
