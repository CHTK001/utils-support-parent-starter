package com.chua.shield.support.license;

import com.chua.shield.support.ShieldException;
import com.chua.shield.support.crypto.CryptoSupport;
import com.chua.shield.support.crypto.ShieldKeyBox;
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
    void foreignLicenseCannotUnlockKeyBox() {
        LicenseKeyFiles.Pair issuer = LicenseKeyFiles.generate();
        LicensePayload payload = new LicensePayload("demo-app", System.currentTimeMillis(), 0, List.of("portable"));
        LicenseCodec.Issued issued = LicenseCodec.issue(issuer, payload);
        byte[] master = CryptoSupport.random(32);
        byte[] keyBox = ShieldKeyBox.seal(
                master, "portable", CryptoSupport.sha256(issued.payloadBytes()), issued.signature());

        // 许可证自带公钥，伪造者用自己的密钥重签同一载荷能通过自身签名校验；
        // 但主密钥信封的派生密钥包含原签名，替换许可证后解不开。
        LicenseCodec.Verified forged = LicenseCodec.verify(
                LicenseCodec.issue(LicenseKeyFiles.generate(), issued.payload()).token());
        assertEquals("demo-app", forged.payload().appId());
        assertThrows(ShieldException.class, () -> ShieldKeyBox.open(
                keyBox, "portable", CryptoSupport.sha256(forged.payloadBytes()), forged.signature()));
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
