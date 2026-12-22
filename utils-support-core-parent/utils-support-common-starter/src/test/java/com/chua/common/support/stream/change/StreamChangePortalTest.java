package com.chua.common.support.stream.change;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Persistent stream change contract tests through the public records. */
class StreamChangePortalTest {

    @Test
    void eventCopiesFieldsAndSuppliesObservationTime() {
        Map<String, String> fields = new HashMap<>();
        fields.put("value", "one");
        StreamChangeEvent event = new StreamChangeEvent("orders", "1-0", fields, null);
        fields.put("value", "two");
        assertEquals("one", event.fields().get("value"));
        assertEquals("orders", event.stream());
        assertEquals("1-0", event.id());
        Instant observedAt = event.observedAt();
        assertEquals(observedAt, event.observedAt());
        assertThrows(UnsupportedOperationException.class,
                () -> event.fields().put("other", "value"));
    }

    @Test
    void eventRequiresStreamAndId() {
        assertThrows(IllegalArgumentException.class,
                () -> new StreamChangeEvent("", "1-0", Map.of(), Instant.EPOCH));
        assertThrows(IllegalArgumentException.class,
                () -> new StreamChangeEvent("orders", "", Map.of(), Instant.EPOCH));
    }
}
