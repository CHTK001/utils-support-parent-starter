package com.chua.shield.support.machine;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MachineFingerprintTest {

    @Test
    void labelIsStableAndHexEncoded() {
        String first = MachineFingerprint.label();
        String second = MachineFingerprint.label();

        assertNotNull(first);
        assertEquals(64, first.length());
        assertTrue(first.matches("[0-9a-f]{64}"));
        assertEquals(first, second, "同一台机器两次采集必须一致");
    }

    @Test
    void componentsContainOsAndAreHashed() {
        Map<String, String> components = MachineFingerprint.components();

        assertFalse(components.isEmpty());
        assertTrue(components.containsKey("os"));
        components.forEach((name, hash) -> {
            assertEquals(64, hash.length(), name + " 必须是 SHA-256");
            assertTrue(hash.matches("[0-9a-f]{64}"), name);
        });
        assertFalse(components.containsValue("Windows 11"), "组件值必须是摘要，不能是原文");
    }

    @Test
    void labelChangesWhenComponentsChange() {
        Map<String, String> left = Map.of("os", "aa", "host", "bb");
        Map<String, String> right = Map.of("os", "aa", "host", "cc");

        assertFalse(MachineFingerprint.label(left).equals(MachineFingerprint.label(right)));
        assertEquals(MachineFingerprint.label(left), MachineFingerprint.label(Map.of("host", "bb", "os", "aa")),
                "标签必须与组件顺序无关");
    }

    @Test
    void describeExposesLabel() {
        String text = MachineFingerprint.describe();
        assertTrue(text.contains("label="));
        assertTrue(text.contains("os="));
    }
}
