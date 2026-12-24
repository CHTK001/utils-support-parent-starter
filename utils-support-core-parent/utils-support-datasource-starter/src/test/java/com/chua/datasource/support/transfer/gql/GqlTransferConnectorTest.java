package com.chua.datasource.support.transfer.gql;

import com.chua.common.support.lang.datasource.transfer.SqlStatements;
import com.chua.common.support.lang.datasource.transfer.SqlTransferConnectors;
import com.chua.common.support.lang.datasource.transfer.SqlTransferResult;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * GQL 转换器门户测试：经 {@link SqlTransferConnectors} 断言 SQL ↔ GQL 双向业务结论。
 */
class GqlTransferConnectorTest {

    @Test
    void portalRegistersGql() {
        assertTrue(SqlTransferConnectors.supports("gql"));
        assertTrue(SqlTransferConnectors.languages().contains("GQL"));
        assertEquals("gql", SqlTransferConnectors.of("gql").language());
    }

    @Test
    void selectRendersNodePatternAndRoundTrips() {
        String sql = "select id, name from user where age >= 18 and name like 'to%' order by id desc limit 10";
        SqlTransferResult gql = SqlTransferConnectors.translate("gql", sql);
        assertEquals("MATCH (n:user) WHERE (n.age >= $p0 AND n.name LIKE $p1) "
                + "RETURN n.id, n.name ORDER BY n.id DESC LIMIT 10", gql.statement());
        assertEquals(List.of(18, "to%"), List.copyOf(gql.parameters()));
        assertEquals(SqlStatements.write(SqlStatements.parse(sql)), SqlTransferConnectors.of("gql").toSql(gql));
    }

    @Test
    void insertUpdateDeleteRoundTripWithParameters() {
        String insert = "insert into user (id, name) values (1, 'tom')";
        SqlTransferResult insertGql = SqlTransferConnectors.translate("gql", insert);
        assertEquals("CREATE (n:user {id: $p0, name: $p1})", insertGql.statement());
        assertEquals("INSERT INTO user (id, name) VALUES (1, 'tom')",
                SqlTransferConnectors.of("gql").toSql(insertGql));

        String update = "update user set name = 'jerry' where id = 1";
        SqlTransferResult updateGql = SqlTransferConnectors.translate("gql", update);
        assertEquals("MATCH (n:user) WHERE n.id = $p0 SET n.name = $p1", updateGql.statement());
        assertEquals(SqlStatements.write(SqlStatements.parse(update)),
                SqlTransferConnectors.of("gql").toSql(updateGql));

        String delete = "delete from user where id = 1";
        SqlTransferResult deleteGql = SqlTransferConnectors.translate("gql", delete);
        assertEquals("MATCH (n:user) WHERE n.id = $p0 DETACH DELETE n", deleteGql.statement());
        assertEquals(SqlStatements.write(SqlStatements.parse(delete)),
                SqlTransferConnectors.of("gql").toSql(deleteGql));
    }

    @Test
    void rejectsUnsupportedOrAndOffset() {
        assertThrows(UnsupportedOperationException.class,
                () -> SqlTransferConnectors.translate("gql", "select * from user where id = 1 or id = 2"));
        assertThrows(UnsupportedOperationException.class,
                () -> SqlTransferConnectors.translate("gql", "select * from user limit 10 offset 5"));
    }
}
