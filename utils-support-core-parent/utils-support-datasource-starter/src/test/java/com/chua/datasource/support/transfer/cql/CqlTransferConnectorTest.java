package com.chua.datasource.support.transfer.cql;

import com.chua.common.support.lang.datasource.transfer.SqlStatements;
import com.chua.common.support.lang.datasource.transfer.SqlTransferConnectors;
import com.chua.common.support.lang.datasource.transfer.SqlTransferResult;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CQL 转换器门户测试：经 {@link SqlTransferConnectors} 断言 SQL ↔ CQL 双向业务结论。
 */
class CqlTransferConnectorTest {

    @Test
    void portalRegistersCql() {
        assertTrue(SqlTransferConnectors.supports("cql"));
        assertTrue(SqlTransferConnectors.languages().contains("CQL"));
        assertEquals("cql", SqlTransferConnectors.of("cql").language());
    }

    @Test
    void selectRendersWhereOrderAndLimitAndRoundTrips() {
        String sql = "select id, name from user where age >= 18 and name like 'to%' order by id desc limit 10";
        SqlTransferResult cql = SqlTransferConnectors.translate("cql", sql);
        assertEquals("SELECT id, name FROM user WHERE (age >= ? AND name LIKE ?) ORDER BY id DESC LIMIT 10",
                cql.statement());
        assertEquals(List.of(18, "to%"), List.copyOf(cql.parameters()));
        assertEquals(SqlStatements.write(SqlStatements.parse(sql)), SqlTransferConnectors.of("cql").toSql(cql));
    }

    @Test
    void insertUpdateDeleteRoundTripWithParameters() {
        String insert = "insert into user (id, name) values (1, 'tom')";
        SqlTransferResult insertCql = SqlTransferConnectors.translate("cql", insert);
        assertEquals("INSERT INTO user (id, name) VALUES (?, ?)", insertCql.statement());
        assertEquals(List.of(1, "tom"), List.copyOf(insertCql.parameters()));
        assertEquals(SqlStatements.write(SqlStatements.parse(insert)),
                SqlTransferConnectors.of("cql").toSql(insertCql));

        String update = "update user set name = 'jerry' where id = 1";
        SqlTransferResult updateCql = SqlTransferConnectors.translate("cql", update);
        assertEquals("UPDATE user SET name = ? WHERE id = ?", updateCql.statement());
        assertEquals(List.of("jerry", 1), List.copyOf(updateCql.parameters()));
        assertEquals(SqlStatements.write(SqlStatements.parse(update)),
                SqlTransferConnectors.of("cql").toSql(updateCql));

        String delete = "delete from user where id = 1";
        SqlTransferResult deleteCql = SqlTransferConnectors.translate("cql", delete);
        assertEquals("DELETE FROM user WHERE id = ?", deleteCql.statement());
        assertEquals(SqlStatements.write(SqlStatements.parse(delete)),
                SqlTransferConnectors.of("cql").toSql(deleteCql));
    }

    @Test
    void rejectsUnsupportedOrAndJoinAndOffset() {
        assertThrows(UnsupportedOperationException.class,
                () -> SqlTransferConnectors.translate("cql", "select * from user where id = 1 or id = 2"));
        assertThrows(UnsupportedOperationException.class,
                () -> SqlTransferConnectors.translate("cql", "select * from user limit 10 offset 5"));
        assertThrows(UnsupportedOperationException.class,
                () -> SqlTransferConnectors.translate("cql", "select count(*) from user"));
    }
}
