package com.chua.shield.support.crypto;

import com.chua.shield.support.ShieldException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AesGcmTest {

    private static final byte[] KEY = CryptoSupport.random(32);
    private static final byte[] AAD = CryptoSupport.ascii("class:demo.Hello");

    @Test
    void sealsAndOpens() {
        byte[] plain = CryptoSupport.ascii("hello shield");
        byte[] sealed = AesGcm.seal(KEY, plain, AAD);

        assertFalse(java.util.Arrays.equals(plain, sealed));
        assertEquals(plain.length + AesGcm.NONCE_BYTES + 16, sealed.length);
        assertArrayEquals(plain, AesGcm.open(KEY, sealed, AAD));
    }

    @Test
    void nonceDiffersEverySeal() {
        byte[] plain = CryptoSupport.ascii("same plaintext");
        byte[] first = AesGcm.seal(KEY, plain, AAD);
        byte[] second = AesGcm.seal(KEY, plain, AAD);

        assertFalse(java.util.Arrays.equals(first, second));
        assertArrayEquals(plain, AesGcm.open(KEY, second, AAD));
    }

    @Test
    void aadMismatchIsRejected() {
        byte[] sealed = AesGcm.seal(KEY, CryptoSupport.ascii("body"), AAD);
        ShieldException error = assertThrows(ShieldException.class,
                () -> AesGcm.open(KEY, sealed, CryptoSupport.ascii("class:other.Class")));
        assertTrue(error.getMessage().contains("decrypt failed"));
    }

    @Test
    void tamperedCiphertextIsRejected() {
        byte[] sealed = AesGcm.seal(KEY, CryptoSupport.ascii("body"), AAD);
        sealed[sealed.length - 1] ^= 0x01;
        assertThrows(ShieldException.class, () -> AesGcm.open(KEY, sealed, AAD));
    }

    @Test
    void keyDerivationDependsOnBinding() {
        byte[] master = CryptoSupport.random(32);
        byte[] first = KeyDerivation.entryKey(master, "aa", "class:demo.Hello");
        byte[] same = KeyDerivation.entryKey(master, "aa", "class:demo.Hello");
        byte[] otherBinding = KeyDerivation.entryKey(master, "bb", "class:demo.Hello");

        assertArrayEquals(first, same);
        assertFalse(java.util.Arrays.equals(first, otherBinding));
    }

    @Test
    void keyBoxOpensOnlyWithMatchingBinding() {
        byte[] master = CryptoSupport.random(32);
        byte[] digest = CryptoSupport.sha256(CryptoSupport.ascii("license"));
        byte[] signature = CryptoSupport.random(64);
        byte[] box = ShieldKeyBox.seal(master, "aa", digest, signature);

        assertTrue(ShieldKeyBox.isKeyBox(box));
        assertArrayEquals(master, ShieldKeyBox.open(box, "aa", digest, signature));
        assertThrows(ShieldException.class, () -> ShieldKeyBox.open(box, "bb", digest, signature));
    }

    @Test
    void zeroizeClearsBuffer() {
        byte[] data = CryptoSupport.ascii("secret");
        CryptoSupport.zeroize(data);
        assertArrayEquals(new byte[data.length], data);
    }
}
