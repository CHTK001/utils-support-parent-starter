/*
 * shield-keyholder — 原生密钥进程（OpenSSL EVP）。
 *
 * 主密钥只在原生进程内存中解开并持有，JVM 每次只发送「条目标签 + 密文」，取回明文。
 * 协议（一行一条，Base64 为 UTF-8 文本）：
 *   argv: --keybox <b64> --license <b64> --binding <label>
 *   启动: READY | ERR <message>
 *   请求: D <b64 label> <b64 sealed>
 *   应答: K <b64 plaintext> | E <message>
 *   退出: Q
 *
 * 构建（Windows / Strawberry Perl 自带 OpenSSL 头与静态库）：
 *   gcc -O2 -o shield-keyholder.exe shield_keyholder.c ^
 *       -I C:\Strawberry\c\include -L C:\Strawberry\c\lib -lcrypto -lws2_32
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdint.h>
#include <openssl/evp.h>
#include <openssl/hmac.h>
#include <openssl/sha.h>

#define MAX_B64 1048576

static int b64_decode(const char *in, unsigned char *out, int out_cap) {
    size_t len = strlen(in);
    while (len > 0 && (in[len - 1] == '\n' || in[len - 1] == '\r')) {
        len--;
    }
    if (len == 0) {
        return 0;
    }
    int pad = 0;
    if (len >= 1 && in[len - 1] == '=') pad++;
    if (len >= 2 && in[len - 2] == '=') pad++;
    int decoded = EVP_DecodeBlock(out, (const unsigned char *) in, (int) len);
    if (decoded < 0) {
        return -1;
    }
    decoded -= pad;
    if (decoded > out_cap) {
        return -1;
    }
    return decoded;
}

static char *b64_encode(const unsigned char *in, int len) {
    int out_len = 4 * ((len + 2) / 3);
    char *out = (char *) malloc((size_t) out_len + 1);
    if (!out) {
        return NULL;
    }
    EVP_EncodeBlock((unsigned char *) out, in, len);
    out[out_len] = '\0';
    return out;
}

static uint32_t read_be32(const unsigned char *p) {
    return ((uint32_t) p[0] << 24) | ((uint32_t) p[1] << 16) | ((uint32_t) p[2] << 8) | (uint32_t) p[3];
}

static int sha256_parts(const unsigned char **parts, const int *lens, int count, unsigned char out[32]) {
    EVP_MD_CTX *ctx = EVP_MD_CTX_new();
    if (!ctx) return -1;
    unsigned int out_len = 0;
    int ok = EVP_DigestInit_ex(ctx, EVP_sha256(), NULL);
    for (int i = 0; ok && i < count; i++) {
        ok = EVP_DigestUpdate(ctx, parts[i], (size_t) lens[i]);
    }
    if (ok) ok = EVP_DigestFinal_ex(ctx, out, &out_len);
    EVP_MD_CTX_free(ctx);
    return ok && out_len == 32 ? 0 : -1;
}

static int aes_gcm_open(const unsigned char *key, const unsigned char *sealed, int sealed_len,
                        const unsigned char *aad, int aad_len, unsigned char *out, int out_cap) {
    if (sealed_len <= 12 + 16) {
        return -1;
    }
    const unsigned char *nonce = sealed;
    const unsigned char *ct = sealed + 12;
    int ct_len = sealed_len - 12 - 16;
    const unsigned char *tag = sealed + sealed_len - 16;
    if (ct_len > out_cap) {
        return -1;
    }
    EVP_CIPHER_CTX *ctx = EVP_CIPHER_CTX_new();
    if (!ctx) return -1;
    int len = 0, flen = 0, ok = 0;
    if (EVP_DecryptInit_ex(ctx, EVP_aes_256_gcm(), NULL, NULL, NULL) == 1 &&
        EVP_CIPHER_CTX_ctrl(ctx, EVP_CTRL_GCM_SET_IVLEN, 12, NULL) == 1 &&
        EVP_DecryptInit_ex(ctx, NULL, NULL, key, nonce) == 1) {
        if (aad_len > 0) {
            EVP_DecryptUpdate(ctx, NULL, &len, aad, aad_len);
        }
        if (EVP_DecryptUpdate(ctx, out, &len, ct, ct_len) == 1 &&
            EVP_CIPHER_CTX_ctrl(ctx, EVP_CTRL_GCM_SET_TAG, 16, (void *) tag) == 1 &&
            EVP_DecryptFinal_ex(ctx, out + len, &flen) == 1) {
            ok = 1;
        }
    }
    EVP_CIPHER_CTX_free(ctx);
    return ok ? len + flen : -1;
}

static int derive_entry_key(const unsigned char master[32], const char *binding, const unsigned char *label,
                            int label_len, unsigned char out[32]) {
    const char *domain = "chua-shield/entry/v1|";
    size_t blen = strlen(binding);
    size_t total = strlen(domain) + blen + 1 + (size_t) label_len;
    unsigned char *buf = (unsigned char *) malloc(total);
    if (!buf) return -1;
    size_t pos = 0;
    memcpy(buf + pos, domain, strlen(domain)); pos += strlen(domain);
    memcpy(buf + pos, binding, blen); pos += blen;
    buf[pos++] = '|';
    memcpy(buf + pos, label, (size_t) label_len); pos += (size_t) label_len;
    unsigned int out_len = 0;
    int ok = HMAC(EVP_sha256(), master, 32, buf, total, out, &out_len) != NULL && out_len == 32;
    memset(buf, 0, total);
    free(buf);
    return ok ? 0 : -1;
}

int main(int argc, char **argv) {
    const char *keybox_b64 = NULL, *license_b64 = NULL, *binding = NULL;
    for (int i = 1; i + 1 < argc; i += 2) {
        if (strcmp(argv[i], "--keybox") == 0) keybox_b64 = argv[i + 1];
        else if (strcmp(argv[i], "--license") == 0) license_b64 = argv[i + 1];
        else if (strcmp(argv[i], "--binding") == 0) binding = argv[i + 1];
    }
    if (!keybox_b64 || !license_b64 || !binding) {
        printf("ERR missing arguments\n");
        fflush(stdout);
        return 1;
    }
    unsigned char *keybox = (unsigned char *) malloc(MAX_B64);
    unsigned char *license = (unsigned char *) malloc(MAX_B64);
    if (!keybox || !license) {
        printf("ERR out of memory\n");
        fflush(stdout);
        return 1;
    }
    int keybox_len = b64_decode(keybox_b64, keybox, MAX_B64);
    int license_len = b64_decode(license_b64, license, MAX_B64);
    if (keybox_len < 4 + 16 + 28 || license_len < 4 + 8) {
        printf("ERR invalid keybox or license encoding\n");
        fflush(stdout);
        return 1;
    }
    /* license: "CSL1" | be32 pubLen | pub | be32 sigLen | sig | payload */
    int pos = 4;
    if (memcmp(license, "CSL1", 4) != 0) {
        printf("ERR license magic mismatch\n");
        fflush(stdout);
        return 1;
    }
    uint32_t pub_len = read_be32(license + pos); pos += 4;
    if (pos + (int) pub_len + 4 > license_len) {
        printf("ERR license truncated\n");
        fflush(stdout);
        return 1;
    }
    pos += (int) pub_len;
    uint32_t sig_len = read_be32(license + pos); pos += 4;
    if (pos + (int) sig_len > license_len) {
        printf("ERR license truncated\n");
        fflush(stdout);
        return 1;
    }
    const unsigned char *sig = license + pos;
    pos += (int) sig_len;
    const unsigned char *payload = license + pos;
    int payload_len = license_len - pos;

    unsigned char payload_digest[32];
    if (sha256_parts(&payload, &payload_len, 1, payload_digest) != 0) {
        printf("ERR digest failed\n");
        fflush(stdout);
        return 1;
    }
    /* keybox: "CSK1" | salt(16) | sealed */
    if (memcmp(keybox, "CSK1", 4) != 0) {
        printf("ERR keybox magic mismatch\n");
        fflush(stdout);
        return 1;
    }
    const unsigned char *salt = keybox + 4;
    const unsigned char *sealed_master = keybox + 4 + 16;
    int sealed_master_len = keybox_len - 4 - 16;
    const unsigned char *domain = (const unsigned char *) "chua-shield/keybox/v1|";
    const unsigned char *bar = (const unsigned char *) "|";
    int domain_len = (int) strlen((const char *) domain);
    int binding_len = (int) strlen(binding);
    const unsigned char *parts[6] = { domain, (const unsigned char *) binding, bar, payload_digest, sig, salt };
    int lens[6] = { domain_len, binding_len, 1, 32, (int) sig_len, 16 };
    unsigned char wrap_key[32];
    if (sha256_parts(parts, lens, 6, wrap_key) != 0) {
        printf("ERR wrapping key failed\n");
        fflush(stdout);
        return 1;
    }
    unsigned char master[64];
    const unsigned char *keybox_aad = (const unsigned char *) "chua-shield/keybox";
    int master_len = aes_gcm_open(wrap_key, sealed_master, sealed_master_len,
                                  keybox_aad, (int) strlen((const char *) keybox_aad), master, sizeof(master));
    memset(wrap_key, 0, sizeof(wrap_key));
    if (master_len != 32) {
        printf("ERR keybox unwrap failed (binding/license mismatch)\n");
        fflush(stdout);
        return 1;
    }
    printf("READY\n");
    fflush(stdout);

    char *line = (char *) malloc(MAX_B64 * 2);
    unsigned char *label = (unsigned char *) malloc(MAX_B64);
    unsigned char *sealed = (unsigned char *) malloc(MAX_B64);
    unsigned char *plain = (unsigned char *) malloc(MAX_B64);
    while (line && label && sealed && plain && fgets(line, MAX_B64 * 2, stdin)) {
        size_t n = strlen(line);
        while (n > 0 && (line[n - 1] == '\n' || line[n - 1] == '\r')) line[--n] = '\0';
        if (strcmp(line, "Q") == 0) {
            break;
        }
        if (line[0] != 'D' || line[1] != ' ') {
            printf("E bad request\n");
            fflush(stdout);
            continue;
        }
        char *label_b64 = line + 2;
        char *space = strchr(label_b64, ' ');
        if (!space) {
            printf("E bad request\n");
            fflush(stdout);
            continue;
        }
        *space = '\0';
        char *sealed_b64 = space + 1;
        int label_len = b64_decode(label_b64, label, MAX_B64);
        int sealed_len = b64_decode(sealed_b64, sealed, MAX_B64);
        if (label_len < 0 || sealed_len < 0) {
            printf("E bad base64\n");
            fflush(stdout);
            continue;
        }
        unsigned char entry_key[32];
        if (derive_entry_key(master, binding, label, label_len, entry_key) != 0) {
            printf("E derive failed\n");
            fflush(stdout);
            continue;
        }
        int plain_len = aes_gcm_open(entry_key, sealed, sealed_len, label, label_len, plain, MAX_B64);
        memset(entry_key, 0, sizeof(entry_key));
        if (plain_len < 0) {
            printf("E decrypt failed\n");
            fflush(stdout);
            continue;
        }
        char *encoded = b64_encode(plain, plain_len);
        if (!encoded) {
            printf("E encode failed\n");
            fflush(stdout);
            continue;
        }
        printf("K %s\n", encoded);
        fflush(stdout);
        memset(plain, 0, (size_t) plain_len);
        free(encoded);
    }
    memset(master, 0, sizeof(master));
    return 0;
}
