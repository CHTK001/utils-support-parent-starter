package com.chua.mongodb.support.query;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.datasource.support.middleware.mongodb.MongoManageProvider;
import com.chua.datasource.support.middleware.mongodb.MongoManageTarget;
import org.bson.Document;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Mongo 查询门户的业务契约测试，不需要真实 MongoDB 服务。 */
class MongoQueryConnectorTest {

    @Test
    void mongoQueryConnectorIsAvailableThroughItsSpiPortal() {
        Set<String> names = ServiceProvider.of(MongoQueryConnector.class).getExtensions();
        assertTrue(names.contains("MONGODB"), "SPI 别名必须登记为 mongodb，实际: " + names);
        assertEquals(MongoQueryConnector.SPI_NAME, MongoQueryConnectors.of("mongodb").getClass()
                .getAnnotation(com.chua.common.support.spi.annotations.Spi.class).value());
        assertThrows(IllegalArgumentException.class, () -> MongoQueryConnectors.of("missing"));
        assertThrows(IllegalArgumentException.class, () -> MongoQueryConnectors.of(" "));
    }

    @Test
    void findQueryKeepsFilterProjectionSortAndPagingAsMongoDocuments() {
        MongoQueryStatement query = MongoQueryConnectors.of("mongodb").parse(
                "db.users.find({age: {$gte: 18}}, {name: 1, _id: 0}).sort({age: -1}).skip(2).limit(5)");

        assertEquals("users", query.collection());
        assertEquals("find", query.method());
        assertEquals(18, ((Document) query.filter().get("age")).getInteger("$gte"));
        assertEquals(1, query.projection().getInteger("name"));
        assertEquals(0, query.projection().getInteger("_id"));
        assertEquals(-1, query.sort().getInteger("age"));
        assertEquals(2, query.skip());
        assertEquals(5, query.limit());
        assertTrue(query.pipeline().isEmpty());
    }

    @Test
    void aggregatePipelineIsStructuredAndReturnedDocumentsCannotMutateTheStatement() {
        MongoQueryStatement query = MongoQueryConnectors.of("mongodb").parse(
                "db.orders.aggregate([{$match: {state: 'PAID'}}, {$group: {_id: '$state', total: {$sum: 1}}}])");
        List<Document> stages = query.pipeline();

        assertEquals("aggregate", query.method());
        assertEquals(2, stages.size());
        assertEquals("PAID", ((Document) stages.get(0).get("$match")).getString("state"));
        Document group = (Document) stages.get(1).get("$group");
        assertEquals("$state", group.getString("_id"));
        assertEquals(1, ((Document) group.get("total")).getInteger("$sum"));
        assertThrows(UnsupportedOperationException.class, () -> stages.add(new Document("$limit", 1)));

        stages.get(0).append("mutated", true);
        List<Document> reread = query.pipeline();
        assertNotSame(stages.get(0), reread.get(0));
        assertFalse(reread.get(0).containsKey("mutated"), "返回的 BSON 修改不得污染语句内部状态");
    }

    @Test
    void aggregatePortalRejectsBothWriteStagesBeforeAnyMongoConnectionIsCreated() {
        MongoQueryConnector connector = MongoQueryConnectors.of("mongodb");
        for (String stage : List.of("$out", "$merge")) {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> connector.pipeline("[{" + stage + ": 'archive'}]"));
            assertTrue(error.getMessage().contains(stage));
            assertThrows(IllegalArgumentException.class,
                    () -> ServiceProvider.of(MongoManageProvider.class).getExtension("mongodb")
                            .query(emptyTarget(), "app", "db.users.aggregate([{" + stage + ": 'archive'}])"));
        }
    }

    @Test
    void invalidPipelineAndStatementInputsFailWithReadableReasons() {
        MongoQueryConnector connector = MongoQueryConnectors.of("mongodb");
        IllegalArgumentException syntax = assertThrows(IllegalArgumentException.class,
                () -> connector.pipeline("[{$match: ")); 
        assertTrue(syntax.getMessage().contains("aggregate"), syntax.getMessage());
        IllegalArgumentException stageShape = assertThrows(IllegalArgumentException.class,
                () -> connector.pipeline("[{ $match: {}, $limit: 2 }]"));
        assertTrue(stageShape.getMessage().contains("阶段"), stageShape.getMessage());
        assertThrows(IllegalArgumentException.class,
                () -> connector.parse("db.users.insertOne({name: 'x'})"));

        MongoQueryStatement normalized = new MongoQueryStatement(" users ", " FIND ", null, null,
                null, null, 0, null);
        assertEquals("users", normalized.collection());
        assertEquals("find", normalized.method());
        assertEquals(new Document(), normalized.filter());
        assertEquals(new Document(), normalized.projection());
        assertEquals(new Document(), normalized.sort());
        assertEquals(List.of(), normalized.pipeline());
    }

    private static MongoManageTarget emptyTarget() {
        return new MongoManageTarget(0, "probe", "", 0, "", "", "", "");
    }
}
