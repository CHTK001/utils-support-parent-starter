package com.chua.common.support.lang.datasource.transfer;

import com.chua.common.support.lang.ast.BTreeNode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** SQL 条件绑定门户测试。 */
class SqlTransferPortalTest {

    @Test
    void conditionTextBindsQuestionMarksInOrderAndSkipsQuotedQuestions() {
        BTreeNode tree = SqlConditions.parse("name = ? AND note = '?' AND age >= ?", List.of("tom", 18));
        assertEquals("((name = 'tom' AND note = '?') AND age >= 18)", SqlStatements.writeWhere(tree));
    }

    @Test
    void conditionTextSkipsEscapedQuotesWithoutHidingFollowingParameters() {
        BTreeNode tree = SqlConditions.parse("note = 'it\\'s ?' AND label = ?", List.of("ready"));
        assertEquals("(note = 'it\\''s ?' AND label = 'ready')", SqlStatements.writeWhere(tree));
    }

    @Test
    void conditionTextRejectsParameterCountMismatch() {
        assertThrows(IllegalArgumentException.class,
                () -> SqlConditions.parse("id = ?", List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> SqlConditions.parse("id = 1", List.of(2)));
    }
}
