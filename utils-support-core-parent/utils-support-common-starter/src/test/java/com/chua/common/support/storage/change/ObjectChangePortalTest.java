package com.chua.common.support.storage.change;

import com.chua.common.support.storage.FileStorage;
import com.chua.common.support.storage.MultipartStorage;
import com.chua.common.support.storage.metadata.Metadata;
import com.chua.common.support.storage.request.ExistObjectRequest;
import com.chua.common.support.storage.request.GetObjectRequest;
import com.chua.common.support.storage.request.ListObjectRequest;
import com.chua.common.support.storage.request.PutObjectRequest;
import com.chua.common.support.storage.result.DeleteObjectResult;
import com.chua.common.support.storage.result.ExistObjectResult;
import com.chua.common.support.storage.result.GetObjectResult;
import com.chua.common.support.storage.result.ListObjectResult;
import com.chua.common.support.storage.result.ObjectResult;
import com.chua.common.support.storage.result.PutObjectResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** ObjectChangeSource portal tests through the public source entry point. */
class ObjectChangePortalTest {

    @Test
    void deletionEventNormalizesPayload() {
        ObjectChangeEvent event = new ObjectChangeEvent("bucket", "a.txt",
                ObjectChangeEvent.Operation.DELETED, 42, "etag", null, null);
        assertEquals(-1, event.size());
        assertEquals(null, event.etag());
        assertEquals(null, event.lastModified());
        assertEquals("bucket", event.source());
        assertThrows(IllegalArgumentException.class, () -> new ObjectChangeEvent(
                "bucket", "", ObjectChangeEvent.Operation.CREATED, 1, null, null, null));
    }

    @Test
    void fileStorageSnapshotDiffEmitsCreateModifyDelete() {
        AtomicInteger round = new AtomicInteger();
        FileStorage storage = new FileStorage() {
            @Override public PutObjectResult putObject(PutObjectRequest request) { return null; }
            @Override public GetObjectResult getObject(GetObjectRequest request) { return null; }
            @Override public GetObjectResult getObject(String key) { return null; }
            @Override public DeleteObjectResult deleteObject(String key) { return null; }
            @Override public ExistObjectResult existObject(ExistObjectRequest request) { return null; }
            @Override public ListObjectResult listObject(ListObjectRequest request) {
                int current = round.get();
                List<Metadata> metadata = new ArrayList<>();
                if (current == 0) {
                    metadata.add(Metadata.builder().name("old.txt").size(1).etag("e1").build());
                } else if (current == 1) {
                    metadata.add(Metadata.builder().name("old.txt").size(2).etag("e2").build());
                    metadata.add(Metadata.builder().name("new.txt").size(3).etag("e3").build());
                } else {
                    metadata.add(Metadata.builder().name("new.txt").size(3).etag("e3").build());
                }
                return ListObjectResult.builder().resultCode(ObjectResult.ResultCode.SUCCESS)
                        .metadata(metadata).build();
            }
            @Override public MultipartStorage createMultipartStorage() { return null; }
            @Override public void close() { }
        };
        List<ObjectChangeEvent.Operation> operations = new ArrayList<>();
        FileStorageObjectChangeSource source = new FileStorageObjectChangeSource(storage, "bucket", "", 1000);
        source.start(event -> operations.add(event.operation()));
        source.pollOnce();
        round.set(1);
        source.pollOnce();
        round.set(2);
        source.pollOnce();
        source.close();
        assertEquals(List.of(ObjectChangeEvent.Operation.MODIFIED,
                ObjectChangeEvent.Operation.CREATED,
                ObjectChangeEvent.Operation.DELETED), operations);
    }

    @Test
    void failedSnapshotKeepsPreviousStateAndDoesNotEmitDeletes() {
        AtomicInteger round = new AtomicInteger();
        FileStorage storage = new FileStorage() {
            @Override public PutObjectResult putObject(PutObjectRequest request) { return null; }
            @Override public GetObjectResult getObject(GetObjectRequest request) { return null; }
            @Override public GetObjectResult getObject(String key) { return null; }
            @Override public DeleteObjectResult deleteObject(String key) { return null; }
            @Override public ExistObjectResult existObject(ExistObjectRequest request) { return null; }
            @Override public ListObjectResult listObject(ListObjectRequest request) {
                if (round.get() == 1) {
                    return ListObjectResult.builder().resultCode(ObjectResult.ResultCode.FAILURE)
                            .message("temporary listing failure").build();
                }
                List<Metadata> metadata = List.of(Metadata.builder().name("kept.txt").size(1).etag("v1").build());
                return ListObjectResult.builder().resultCode(ObjectResult.ResultCode.SUCCESS).metadata(metadata).build();
            }
            @Override public MultipartStorage createMultipartStorage() { return null; }
            @Override public void close() { }
        };
        List<ObjectChangeEvent.Operation> operations = new ArrayList<>();
        AtomicInteger errors = new AtomicInteger();
        FileStorageObjectChangeSource source = new FileStorageObjectChangeSource(storage, "bucket", "", 1000);
        source.start(new ObjectChangeListener() {
            @Override public void onChange(ObjectChangeEvent event) { operations.add(event.operation()); }
            @Override public void onError(Throwable error) { errors.incrementAndGet(); }
        });
        round.set(1);
        assertThrows(IllegalStateException.class, source::pollOnce);
        round.set(2);
        source.pollOnce();
        source.close();
        assertEquals(List.of(), operations);
        assertEquals(1, errors.get());
    }
}
