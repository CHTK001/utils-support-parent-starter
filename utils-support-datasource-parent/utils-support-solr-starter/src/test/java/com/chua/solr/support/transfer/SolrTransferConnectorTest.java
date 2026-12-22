package com.chua.solr.support.transfer;

import com.chua.common.support.lang.datasource.transfer.SqlStatements;
import com.chua.common.support.lang.ast.BTreeNode;
import com.chua.common.support.lang.datasource.transfer.SqlTransferConnector;
import com.chua.common.support.lang.datasource.transfer.SqlTransferConnectors;
import com.chua.common.support.lang.datasource.transfer.SqlTransferResult;
import com.chua.common.support.lang.datasource.transfer.SqlTransferStatement;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Solr 转换器门户测试：检索参数串与更新文档 JSON 的双向转换。
 *
 * @author CH
 * @since 4.0.0.51
 */
class SolrTransferConnectorTest {

    /**
     * 门户取到的转换器。
     */
    private static final SqlTransferConnector CONNECTOR = SqlTransferConnectors.of("solr");

    @Test
    void portalRegistersSolr() {
        assertTrue(SqlTransferConnectors.supports("solr"));
        assertEquals("solr", CONNECTOR.language());
        assertTrue(CONNECTOR.capability().update());
    }

    @Test
    void selectRendersQueryParams() {
        SqlTransferResult result = CONNECTOR.translateSql(
                "select * from user where name = 'tom' and age >= 18 order by age desc limit 10");
        assertTrue(result.statement().startsWith("q="));
        assertTrue(result.statement().contains("name:tom"));
        assertTrue(result.statement().contains("age:[18%20TO%20*]"));
        assertTrue(result.statement().contains("sort=age desc"));
        assertTrue(result.statement().contains("rows=10"));
    }

    @Test
    void queryParamsRoundTripBackToSql() {
        SqlTransferResult result = CONNECTOR.translateSql(
                "select * from user where name = 'tom' and age >= 18 order by age desc limit 10");
        SqlTransferStatement back = CONNECTOR.reverse(result);
        assertEquals("SELECT * FROM _ WHERE (name = 'tom' AND age >= 18) ORDER BY age DESC LIMIT 10",
                SqlStatements.write(back));
    }

    @Test
    void insertRendersAddDocument() {
        SqlTransferResult result = CONNECTOR.translateSql(
                "insert into user (id, name) values (1, 'tom')");
        assertEquals("{\"add\":{\"doc\":{\"id\":1,\"name\":\"tom\"}}}", result.statement());
        assertEquals("INSERT INTO _ (id, name) VALUES (1, 'tom')", CONNECTOR.toSql(result));
    }

    @Test
    void updateRendersAtomicUpdate() {
        SqlTransferResult result = CONNECTOR.translateSql(
                "update user set name = 'jerry' where id = 1");
        assertEquals("{\"add\":{\"doc\":{\"id\":1,\"name\":{\"set\":\"jerry\"}}}}", result.statement());
        assertEquals("UPDATE _ SET name = 'jerry' WHERE id = 1", CONNECTOR.toSql(result));
    }

    @Test
    void deleteRendersDeleteQuery() {
        SqlTransferResult result = CONNECTOR.translateSql("delete from user where id = 1");
        assertEquals("{\"delete\":{\"query\":\"id:1\"}}", result.statement());
        assertEquals("DELETE FROM _ WHERE id = 1", CONNECTOR.toSql(result));
    }

    @Test
    void predicateTranslationIsAvailableThroughTheSpiContract() {
        assertEquals("age:[18 TO *]", CONNECTOR.translatePredicate(
                BTreeNode.compare(">=", BTreeNode.column("age"), BTreeNode.value(18))).statement());
    }

    @Test
    void emptyInPredicatesKeepSqlConstantSemantics() {
        assertEquals("(*:* AND NOT *:*)", CONNECTOR.translatePredicate(
                SqlStatements.parse("select * from t where id in ()").where()).statement());
        assertEquals("*:*", CONNECTOR.translatePredicate(
                SqlStatements.parse("select * from t where id not in ()").where()).statement());
    }
}
