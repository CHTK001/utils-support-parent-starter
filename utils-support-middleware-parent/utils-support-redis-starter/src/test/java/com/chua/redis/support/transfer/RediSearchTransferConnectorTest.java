package com.chua.redis.support.transfer;

import com.chua.common.support.lang.datasource.transfer.SqlStatements;
import com.chua.common.support.lang.datasource.transfer.SqlTransferConnector;
import com.chua.common.support.lang.datasource.transfer.SqlTransferConnectors;
import com.chua.common.support.lang.datasource.transfer.SqlTransferResult;
import com.chua.common.support.lang.datasource.transfer.SqlTransferStatement;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RediSearch 转换器门户测试：命令文本的双向转换。
 *
 * @author CH
 * @since 4.0.0.51
 */
class RediSearchTransferConnectorTest {

    /**
     * 门户取到的转换器。
     */
    private static final SqlTransferConnector CONNECTOR = SqlTransferConnectors.of("redisearch");

    @Test
    void portalRegistersRediSearch() {
        assertTrue(SqlTransferConnectors.supports("redisearch"));
        assertEquals("redisearch", CONNECTOR.language());
        assertTrue(CONNECTOR.capability().select());
    }

    @Test
    void selectRendersFtSearch() {
        SqlTransferResult result = CONNECTOR.translateSql(
                "select * from idx:user where name = 'tom' limit 10");
        assertEquals("FT.SEARCH idx:user \"@name:{tom}\" LIMIT 0 10", result.statement());
    }

    @Test
    void selectWithSortRendersSortBy() {
        SqlTransferResult result = CONNECTOR.translateSql(
                "select * from idx:user where age >= 18 order by age desc limit 5");
        assertEquals("FT.SEARCH idx:user \"@age:[18 +inf]\" SORTBY age DESC LIMIT 0 5",
                result.statement());
    }

    @Test
    void searchRoundTripsBackToSql() {
        SqlTransferResult result = CONNECTOR.translateSql(
                "select * from idx:user where age >= 18 order by age desc limit 5");
        assertEquals("SELECT * FROM idx:user WHERE age >= 18 ORDER BY age DESC LIMIT 5",
                CONNECTOR.toSql(result));
    }

    @Test
    void insertRendersHset() {
        SqlTransferResult result = CONNECTOR.translateSql(
                "insert into user (id, name) values (1, 'tom')");
        assertEquals("HSET user:1 name tom", result.statement());
        assertEquals("INSERT INTO user (name, id) VALUES ('tom', 1)", CONNECTOR.toSql(result));
    }

    @Test
    void updateRendersHsetByPrimaryKey() {
        SqlTransferResult result = CONNECTOR.translateSql(
                "update user set name = 'jerry' where id = 1");
        assertEquals("HSET user:1 name jerry", result.statement());
    }

    @Test
    void deleteRendersDelAndRoundTrips() {
        SqlTransferResult result = CONNECTOR.translateSql("delete from user where id = 1");
        assertEquals("DEL user:1", result.statement());
        assertEquals("DELETE FROM user WHERE id = 1", CONNECTOR.toSql(result));
    }

    @Test
    void conditionalUpdateIsRejected() {
        assertThrows(UnsupportedOperationException.class, () -> CONNECTOR.translateSql(
                "update user set name = 'jerry' where age > 18"));
        assertThrows(UnsupportedOperationException.class, () -> CONNECTOR.translateSql(
                "delete from user where age > 18"));
    }

    @Test
    void filterFragmentIsReusable() {
        RediSearchTransferConnector connector = new RediSearchTransferConnector();
        SqlTransferStatement statement = SqlStatements.parse(
                "select * from idx:user where name = 'tom' and age < 60");
        assertEquals("(@name:{tom} @age:[-inf (60])", connector.filter(statement.where()));
    }

    @Test
    void countGroupByRendersAggregateAndRoundTrips() {
        String sql = "select id, count(*) as c from t group by id order by c desc limit 5";
        SqlTransferResult result = CONNECTOR.translateSql(sql);
        assertEquals("FT.AGGREGATE t \"*\" GROUPBY 1 @id REDUCE COUNT 0 AS c SORTBY 1 @c DESC LIMIT 0 5",
                result.statement());
        assertEquals(SqlStatements.write(SqlStatements.parse(sql)), CONNECTOR.toSql(result));
    }

    @Test
    void aggregateMetricsRenderReduceAndRoundTrips() {
        String sql = "select count(*) as c, sum(amount) as s, avg(amount) as a from t";
        SqlTransferResult result = CONNECTOR.translateSql(sql);
        assertEquals("FT.AGGREGATE t \"*\" REDUCE COUNT 0 AS c"
                + " REDUCE SUM 1 @amount AS s REDUCE AVG 1 @amount AS a", result.statement());
        assertEquals(SqlStatements.write(SqlStatements.parse(sql)), CONNECTOR.toSql(result));
    }

    @Test
    void aggregateHavingIsRejected() {
        assertThrows(UnsupportedOperationException.class, () -> CONNECTOR.translateSql(
                "select id, count(*) as c from t group by id having count(*) > 1"));
    }

    @Test
    void scalarFunctionProjectionAndWhereFunctionAreRejected() {
        assertThrows(UnsupportedOperationException.class, () -> CONNECTOR.translateSql(
                "select lower(name) as n from t"));
        assertThrows(UnsupportedOperationException.class, () -> CONNECTOR.translateSql(
                "select * from t where lower(name) = 'tom'"));
    }

    @Test
    void emptyInPredicatesKeepSqlConstantSemantics() {
        RediSearchTransferConnector connector = (RediSearchTransferConnector) CONNECTOR;
        assertEquals("(@id:* -@id:*)", connector.filter(SqlStatements.parse(
                "select * from t where id in ()").where()));
        assertEquals("*", connector.filter(SqlStatements.parse(
                "select * from t where id not in ()").where()));
    }
}
