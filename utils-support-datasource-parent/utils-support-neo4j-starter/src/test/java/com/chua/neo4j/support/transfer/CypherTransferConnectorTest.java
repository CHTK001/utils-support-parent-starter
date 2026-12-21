package com.chua.neo4j.support.transfer;

import com.chua.common.support.lang.datasource.transfer.SqlStatements;
import com.chua.common.support.lang.datasource.transfer.SqlTransferConnector;
import com.chua.common.support.lang.datasource.transfer.SqlTransferConnectors;
import com.chua.common.support.lang.datasource.transfer.SqlTransferResult;
import com.chua.common.support.lang.datasource.transfer.SqlTransferStatement;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Cypher 转换器门户测试：从 {@link SqlTransferConnectors} 取实现，断言双向转换的业务结论。
 *
 * <p>不 mock 产品逻辑：SQL 文本进、Cypher 文本与参数出、再反向回 SQL，全部真实路径。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class CypherTransferConnectorTest {

    /**
     * 门户取到的转换器。
     */
    private static final SqlTransferConnector CONNECTOR = SqlTransferConnectors.of("cypher");

    @Test
    void portalRegistersCypher() {
        assertTrue(SqlTransferConnectors.supports("cypher"));
        assertTrue(SqlTransferConnectors.supports("CYPHER"));
        assertTrue(SqlTransferConnectors.languages().contains("CYPHER"));
        assertEquals("cypher", CONNECTOR.language());
        assertTrue(CONNECTOR.capability().delete());
    }

    @Test
    void selectRendersWhereAndOrderAndPaging() {
        SqlTransferResult result = CONNECTOR.translateSql(
                "select * from user where age > 18 and name like 'to%' order by age desc limit 10");
        assertEquals("MATCH (n:`user`) WHERE (n.age > $p0 AND n.name =~ $p1) "
                + "RETURN n ORDER BY n.age DESC LIMIT 10", result.statement());
        assertEquals(List.of(18, "(?s)^to.*$"), result.parameters());
    }

    @Test
    void selectRoundTripsBackToSameSql() {
        String sql = "select * from user where age > 18 and name like 'to%' order by age desc limit 10";
        SqlTransferResult result = CONNECTOR.translateSql(sql);
        SqlTransferStatement back = CONNECTOR.reverse(result);
        assertEquals(SqlStatements.write(SqlStatements.parse(sql)), SqlStatements.write(back));
    }

    @Test
    void projectionBecomesMapProjection() {
        SqlTransferResult result = CONNECTOR.translateSql("select id, name from user where id = 1");
        assertEquals("MATCH (n:`user`) WHERE n.id = $p0 RETURN n{.id, .name}", result.statement());
    }

    @Test
    void insertRendersCreateAndRoundTrips() {
        String sql = "insert into user (id, name) values (1, 'tom')";
        SqlTransferResult result = CONNECTOR.translateSql(sql);
        assertEquals("CREATE (n:`user` {id: $p0, name: $p1})", result.statement());
        assertEquals(List.of(1, "tom"), result.parameters());
        assertEquals(SqlStatements.write(SqlStatements.parse(sql)), CONNECTOR.toSql(result));
    }

    @Test
    void multiRowInsertRendersUnwindAndRoundTrips() {
        String sql = "insert into user (id, name) values (1, 'tom'), (2, 'jerry')";
        SqlTransferResult result = CONNECTOR.translateSql(sql);
        assertEquals("UNWIND $p0 AS row CREATE (n:`user`) SET n = row", result.statement());
        assertEquals(SqlStatements.write(SqlStatements.parse(sql)), CONNECTOR.toSql(result));
    }

    @Test
    void updateRendersSetAndRoundTrips() {
        String sql = "update user set name = 'jerry' where id = 1";
        SqlTransferResult result = CONNECTOR.translateSql(sql);
        assertEquals("MATCH (n:`user`) WHERE n.id = $p0 SET n.name = $p1", result.statement());
        assertEquals(SqlStatements.write(SqlStatements.parse(sql)), CONNECTOR.toSql(result));
    }

    @Test
    void deleteRendersDetachDeleteAndRoundTrips() {
        String sql = "delete from user where id = 1";
        SqlTransferResult result = CONNECTOR.translateSql(sql);
        assertEquals("MATCH (n:`user`) WHERE n.id = $p0 DETACH DELETE n", result.statement());
        assertEquals(SqlStatements.write(SqlStatements.parse(sql)), CONNECTOR.toSql(result));
    }

    @Test
    void inListKeepsListShape() {
        String sql = "select * from user where id in (1, 2, 3)";
        SqlTransferResult result = CONNECTOR.translateSql(sql);
        assertEquals("MATCH (n:`user`) WHERE n.id IN $p0 RETURN n", result.statement());
        assertEquals(SqlStatements.write(SqlStatements.parse(sql)), CONNECTOR.toSql(result));
    }

    @Test
    void whereFunctionIsMappedToCypher() {
        SqlTransferResult result = CONNECTOR.translateSql(
                "select * from user where lower(name) = 'tom'");
        assertEquals("MATCH (n:`user`) WHERE toLower(n.name) = $p0 RETURN n", result.statement());
        assertEquals(List.of("tom"), result.parameters());
    }

    @Test
    void whereFunctionRoundTripsBackToSql() {
        String sql = "select * from user where lower(name) = 'tom' and length(tag) > 3";
        SqlTransferResult result = CONNECTOR.translateSql(sql);
        assertEquals(SqlStatements.write(SqlStatements.parse(sql)), CONNECTOR.toSql(result));
    }

    @Test
    void predicateTranslationIsAvailableThroughTheSpiContract() {
        SqlTransferResult result = com.chua.common.support.lang.datasource.transfer.SqlTransferConnectors
                .of("cypher").translatePredicate(
                        com.chua.common.support.lang.datasource.transfer.SqlConditions.toTree(List.of(
                                com.chua.common.support.lang.datasource.engine.wrapper.Condition.of("age", ">=", 18))));
        assertEquals("n.age >= $p0", result.statement());
        assertEquals(List.of(18), result.parameters());
    }

    @Test
    void aggregateProjectionGroupByHavingRender() {
        SqlTransferResult result = CONNECTOR.translateSql(
                "select lower(name) as n, count(*) as c from user "
                        + "group by lower(name) having count(*) > 1 order by c desc");
        assertEquals("MATCH (n:`user`) WITH toLower(n.name) AS n, count(*) AS c "
                + "WHERE c > $p0 RETURN n, c ORDER BY c DESC", result.statement());
        assertEquals(List.of(1), result.parameters());
    }

    @Test
    void unknownFunctionIsRejected() {
        assertThrows(UnsupportedOperationException.class, () -> CONNECTOR.translateSql(
                "select appx(name) as n from user"));
    }

    @Test
    void groupByExpressionMustAppearInProjection() {
        assertThrows(UnsupportedOperationException.class, () -> CONNECTOR.translateSql(
                "select count(*) as c from user group by name"));
    }

    @Test
    void unknownCypherIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> CONNECTOR.reverse("MERGE (n:User {id: 1})"));
    }
}
