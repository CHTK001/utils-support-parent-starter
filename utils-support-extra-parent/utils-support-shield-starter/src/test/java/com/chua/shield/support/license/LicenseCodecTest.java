package com.chua.shield.support.license;

import com.chua.shield.support.ShieldException;
import com.chua.shield.support.machine.MachineFingerprint;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LicenseCodecTest {

    @TempDir
    Path work;

    @Test
    void issuesAndVerifies() {
        LicenseKeyFiles.Pair keys = LicenseKeyFiles.generate();
        LicensePayload payload = new LicensePayload("demo-app", System.currentTimeMillis(), 0,
                List.of(MachineFingerprint.label()));

        LicenseCodec.Issued issued = LicenseCodec.issue(keys, payload);
        LicenseCodec.Verified verified = LicenseCodec.verify(issued.token());

        assertEquals("demo-app", verified.payload().appId());
        assertArrayEquals(issued.payloadBytes(), verified.payloadBytes());
        assertArrayEquals(issued.signature(), verified.signature());
        assertTrue(verified.payload().accepts(MachineFingerprint.label()));
    }

    @Test
    void tamperedPayloadIsRejected() {
        LicenseKeyFiles.Pair keys = LicenseKeyFiles.generate();
        LicensePayload payload = new LicensePayload("demo-app", System.currentTimeMillis(), 0,
                List.of(MachineFingerprint.PORTABLE));
        byte[] token = LicenseCodec.issue(keys, payload).token();
        // 载荷最后一个字节属于 binding 文本，翻转后签名必须失败
        token[token.length - 1] ^= 0x01;

        ShieldException error = assertThrows(ShieldException.class, () -> LicenseCodec.verify(token));
        assertTrue(error.getMessage().contains("license"));
    }

    @Test
    void foreignKeyIsRejected() {
        LicenseCodec.Issued issued = LicenseCodec.issue(LicenseKeyFiles.generate(),
                new LicensePayload("demo-app", System.currentTimeMillis(), 0, List.of("portable")));
        byte[] forged = LicenseCodec.issue(LicenseKeyFiles.generate(), issued.payload()).token();

        assertThrows(ShieldException.class, () -> LicenseCodec.verify(forged));
    }

    @Test
    void machineBindingIsEnforced() {
        String label = MachineFingerprint.label();
        LicensePayload payload = new LicensePayload("demo-app", System.currentTimeMillis(), 0, List.of(label));

        assertTrue(payload.accepts(label));
        assertFalse(payload.accepts("0".repeat(64)));
        assertFalse(payload.accepts(null));
    }

    @Test
    void portableAcceptsAnyMachine() {
        LicensePayload payload = new LicensePayload("demo-app", System.currentTimeMillis(), 0, List.of("portable"));
        assertTrue(payload.accepts("0".repeat(64)));
        assertTrue(payload.accepts(MachineFingerprint.label()));
    }

    @Test
    void expiryIsHonoured() {
        long now = System.currentTimeMillis();
        LicensePayload expired = new LicensePayload("demo-app", now - 10_000, now - 1, List.of("portable"));
        assertTrue(expired.expired(now));
        assertFalse(new LicensePayload("demo-app", now, 0, List.of("portable")).expired(now));
    }

    @Test
    void payloadRoundTrip() {
        long now = System.currentTimeMillis();
        LicensePayload payload = new LicensePayload("app", now, now + 86_400_000L, List.of("portable"));
        LicensePayload decoded = LicensePayload.decode(payload.encode());

        assertEquals(payload, decoded);
    }

    @Test
    void keyFileRoundTrip() {
        LicenseKeyFiles.Pair keys = LicenseKeyFiles.generate();
        Path file = work.resolve("shield-key.txt");
        LicenseKeyFiles.write(file, keys);

        LicenseKeyFiles.Pair loaded = LicenseKeyFiles.read(file);
        assertArrayEquals(keys.privateKey().getEncoded(), loaded.privateKey().getEncoded());
        assertArrayEquals(keys.publicKey().getEncoded(), loaded.publicKey().getEncoded());
    }

    @Test
    void invalidBindingIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> new LicensePayload("app", System.currentTimeMillis(), 0, List.of("not-a-fingerprint")));
    }
}
