package com.chua.lucene.support.transfer;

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
 * Lucene 转换器门户测试：SQL 条件 → Lucene 表达式，以及表达式反向还原。
 *
 * @author CH
 * @since 4.0.0.51
 */
class LuceneTransferConnectorTest {

    /**
     * 门户取到的转换器。
     */
    private static final SqlTransferConnector CONNECTOR = SqlTransferConnectors.of("lucene");

    @Test
    void portalRegistersLucene() {
        assertTrue(SqlTransferConnectors.supports("lucene"));
        assertEquals("lucene", CONNECTOR.language());
        assertTrue(CONNECTOR.capability().select());
        assertEquals(false, CONNECTOR.capability().insert());
        assertEquals(false, CONNECTOR.capability().paging());
    }

    @Test
    void predicatesRenderToLuceneExpression() {
        SqlTransferResult result = CONNECTOR.translateSql(
                "select * from doc where name = 'tom' and age >= 18");
        assertEquals("(name:tom AND age:[18 TO *])", result.statement());
    }

    @Test
    void expressionRoundTripsBackToSql() {
        SqlTransferStatement back = CONNECTOR.reverse("(name:tom AND age:[18 TO *])");
        assertEquals("SELECT * FROM _all WHERE (name = 'tom' AND age >= 18)",
                SqlStatements.write(back));
    }

    @Test
    void likeAndInRenderAsLuceneForms() {
        assertEquals("name:to*", CONNECTOR.translateSql(
                "select * from doc where name like 'to%'").statement());
        assertEquals("(id:1 OR id:2)", CONNECTOR.translateSql(
                "select * from doc where id in (1, 2)").statement());
    }

    @Test
    void writeStatementsAreRejected() {
        assertThrows(UnsupportedOperationException.class,
                () -> CONNECTOR.translateSql("delete from doc where id = 1"));
        assertThrows(UnsupportedOperationException.class,
                () -> CONNECTOR.translateSql("update doc set name = 'x' where id = 1"));
        assertThrows(UnsupportedOperationException.class,
                () -> CONNECTOR.translateSql("select name from doc"));
    }
}
