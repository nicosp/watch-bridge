// wsmcli tracing: log the crypto primitives Samsung's libwsm2.so calls, with their inputs and
// outputs, so its protocol can be reconstructed (re/wsm-cli/README.md, "Tracing").
//
// libwsm2.so calls its own exported BoringSSL functions through its PLT (docs/re/WSM-CALLSITES.md),
// and isn't linked -Bsymbolic, so the dynamic linker resolves those calls in lookup order: the
// executable first. This file, linked into wsmcli with --export-dynamic, defines the same
// functions; each logs and forwards to the library's own through dlsym(RTLD_NEXT).
//
// Only calls made from the WSM code (not BoringSSL calling itself) are logged, each with the
// offset of its call site in libwsm2.so. Environment:
//   WSMTRACE=<file>        log here (one file per process: <file>.<pid>); unset: no log
//   WSMTRACE_ALL=1         also log calls from inside BoringSSL
//   WSMTRACE_SEED=<n>      deterministic random bytes (RAND_bytes*): the same seed and command
//                          give the same run, byte for byte; each process mixes in its role
//
// Nothing here changes what the library computes, except random bytes with WSMTRACE_SEED.
#define _GNU_SOURCE
#include <dlfcn.h>
#include <fcntl.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

typedef void BIGNUM, BN_CTX, EC_KEY, EC_GROUP, EC_POINT, EVP_MD, EVP_CIPHER, EVP_CIPHER_CTX, ENGINE;
typedef struct { uint32_t rd_key[60]; int rounds; } AES_KEY_;

// ---------------------------------------------------------------- setup
static pthread_once_t once = PTHREAD_ONCE_INIT;
static int logfd = -1, all;
static uintptr_t base, wsm_lo = 0xe000, wsm_hi = 0x22fe0;   // the WSM code (WSM-CALLSITES.md)
static uint64_t seed; static int seeded;
#define REAL(name) static __typeof__(name) *real_##name
#define LOAD(name) real_##name = (__typeof__(name) *) dlsym(RTLD_NEXT, #name)

// prototypes of what we hook (BoringSSL signatures)
int RAND_bytes(uint8_t *buf, size_t len);
void RAND_bytes_with_additional_data(uint8_t *out, size_t out_len, const uint8_t user[32]);
EC_KEY *EC_KEY_new_by_curve_name(int nid);
int EC_KEY_generate_key(EC_KEY *key);
int ECDH_compute_key(void *out, size_t outlen, const EC_POINT *pub, const EC_KEY *priv, void *(*kdf)(const void *, size_t, void *, size_t *));
size_t EC_POINT_point2oct(const EC_GROUP *g, const EC_POINT *p, int form, uint8_t *buf, size_t len, BN_CTX *ctx);
int EC_POINT_oct2point(const EC_GROUP *g, EC_POINT *p, const uint8_t *buf, size_t len, BN_CTX *ctx);
int SHA256_Init(void *c);
int SHA256_Update(void *c, const void *data, size_t len);
int SHA256_Final(uint8_t out[32], void *c);
uint8_t *SHA256(const uint8_t *data, size_t len, uint8_t out[32]);
uint8_t *SHA512(const uint8_t *data, size_t len, uint8_t out[64]);
uint8_t *HMAC(const EVP_MD *md, const void *key, size_t key_len, const uint8_t *data, size_t data_len, uint8_t *out, unsigned *out_len);
int EVP_EncryptInit_ex(EVP_CIPHER_CTX *ctx, const EVP_CIPHER *c, ENGINE *e, const uint8_t *key, const uint8_t *iv);
int EVP_DecryptInit_ex(EVP_CIPHER_CTX *ctx, const EVP_CIPHER *c, ENGINE *e, const uint8_t *key, const uint8_t *iv);
int EVP_EncryptUpdate(EVP_CIPHER_CTX *ctx, uint8_t *out, int *outl, const uint8_t *in, int inl);
int EVP_DecryptUpdate(EVP_CIPHER_CTX *ctx, uint8_t *out, int *outl, const uint8_t *in, int inl);
int EVP_EncryptFinal_ex(EVP_CIPHER_CTX *ctx, uint8_t *out, int *outl);
int EVP_DecryptFinal_ex(EVP_CIPHER_CTX *ctx, uint8_t *out, int *outl);
int EVP_CIPHER_CTX_ctrl(EVP_CIPHER_CTX *ctx, int type, int arg, void *ptr);
int AES_set_encrypt_key(const uint8_t *key, unsigned bits, AES_KEY_ *k);
int AES_set_decrypt_key(const uint8_t *key, unsigned bits, AES_KEY_ *k);
void AES_cbc_encrypt(const uint8_t *in, uint8_t *out, size_t len, const AES_KEY_ *k, uint8_t *ivec, int enc);
int BN_dec2bn(BIGNUM **out, const char *in);
BIGNUM *BN_bin2bn(const uint8_t *in, size_t len, BIGNUM *ret);
size_t BN_bn2bin(const BIGNUM *in, uint8_t *out);
int BN_div(BIGNUM *dv, BIGNUM *rem, const BIGNUM *num, const BIGNUM *div, BN_CTX *ctx);
// helpers we only call
const BIGNUM *EC_KEY_get0_private_key(const EC_KEY *k);
const EC_POINT *EC_KEY_get0_public_key(const EC_KEY *k);
const EC_GROUP *EC_KEY_get0_group(const EC_KEY *k);
unsigned BN_num_bits(const BIGNUM *bn);
unsigned EVP_CIPHER_key_length(const EVP_CIPHER *c);
const EVP_CIPHER *EVP_aes_128_gcm(void), *EVP_aes_256_gcm(void), *EVP_aes_256_ctr(void);
const EVP_MD *EVP_sha256(void), *EVP_sha512(void);

REAL(RAND_bytes); REAL(RAND_bytes_with_additional_data); REAL(EC_KEY_new_by_curve_name); REAL(EC_KEY_generate_key);
REAL(ECDH_compute_key); REAL(EC_POINT_point2oct); REAL(EC_POINT_oct2point); REAL(SHA256_Init); REAL(SHA256_Update);
REAL(SHA256_Final); REAL(SHA256); REAL(SHA512); REAL(HMAC); REAL(EVP_EncryptInit_ex); REAL(EVP_DecryptInit_ex);
REAL(EVP_EncryptUpdate); REAL(EVP_DecryptUpdate); REAL(EVP_EncryptFinal_ex); REAL(EVP_DecryptFinal_ex);
REAL(EVP_CIPHER_CTX_ctrl); REAL(AES_set_encrypt_key); REAL(AES_set_decrypt_key); REAL(AES_cbc_encrypt);
REAL(BN_dec2bn); REAL(BN_bin2bn); REAL(BN_bn2bin); REAL(BN_div);
REAL(EC_KEY_get0_private_key); REAL(EC_KEY_get0_public_key); REAL(EC_KEY_get0_group); REAL(BN_num_bits);
REAL(EVP_CIPHER_key_length); REAL(EVP_aes_128_gcm); REAL(EVP_aes_256_gcm); REAL(EVP_aes_256_ctr); REAL(EVP_sha256); REAL(EVP_sha512);

static uint64_t splitmix(uint64_t *s) { uint64_t z = (*s += 0x9E3779B97F4A7C15ULL); z = (z ^ (z >> 30)) * 0xBF58476D1CE4E5B9ULL; z = (z ^ (z >> 27)) * 0x94D049BB133111EBULL; return z ^ (z >> 31); }

static void init(void) {
    LOAD(RAND_bytes); LOAD(RAND_bytes_with_additional_data); LOAD(EC_KEY_new_by_curve_name); LOAD(EC_KEY_generate_key);
    LOAD(ECDH_compute_key); LOAD(EC_POINT_point2oct); LOAD(EC_POINT_oct2point); LOAD(SHA256_Init); LOAD(SHA256_Update);
    LOAD(SHA256_Final); LOAD(SHA256); LOAD(SHA512); LOAD(HMAC); LOAD(EVP_EncryptInit_ex); LOAD(EVP_DecryptInit_ex);
    LOAD(EVP_EncryptUpdate); LOAD(EVP_DecryptUpdate); LOAD(EVP_EncryptFinal_ex); LOAD(EVP_DecryptFinal_ex);
    LOAD(EVP_CIPHER_CTX_ctrl); LOAD(AES_set_encrypt_key); LOAD(AES_set_decrypt_key); LOAD(AES_cbc_encrypt);
    LOAD(BN_dec2bn); LOAD(BN_bin2bn); LOAD(BN_bn2bin); LOAD(BN_div);
    LOAD(EC_KEY_get0_private_key); LOAD(EC_KEY_get0_public_key); LOAD(EC_KEY_get0_group); LOAD(BN_num_bits);
    LOAD(EVP_CIPHER_key_length); LOAD(EVP_aes_128_gcm); LOAD(EVP_aes_256_gcm); LOAD(EVP_aes_256_ctr); LOAD(EVP_sha256); LOAD(EVP_sha512);
    Dl_info di;
    if (real_SHA256_Update && dladdr((void *) real_SHA256_Update, &di)) base = (uintptr_t) di.dli_fbase;
    all = getenv("WSMTRACE_ALL") != NULL;
    const char *s = getenv("WSMTRACE_SEED");
    if (s) {                                                     // the role: this process's command line
        seed = strtoull(s, NULL, 0); seeded = 1;
        char cmd[512] = {0}; int f = open("/proc/self/cmdline", O_RDONLY);
        if (f >= 0) { ssize_t n = read(f, cmd, sizeof cmd - 1); close(f); for (ssize_t i = 0; i < n; i++) seed = seed * 131 + (uint8_t) cmd[i]; }
    }
    const char *p = getenv("WSMTRACE");
    if (p) { char path[512]; snprintf(path, sizeof path, "%s.%d", p, (int) getpid()); logfd = open(path, O_WRONLY | O_CREAT | O_TRUNC | O_APPEND, 0644); }
}
#define ENTER() pthread_once(&once, init)

// ---------------------------------------------------------------- logging
static uintptr_t site(void *ra) { return (uintptr_t) ra - base; }
static int wanted(void *ra) { uintptr_t o = site(ra); return logfd >= 0 && (all || (o >= wsm_lo && o < wsm_hi)); }
static void out(const char *fmt, ...) {
    char b[16384]; va_list ap; va_start(ap, fmt); int n = vsnprintf(b, sizeof b, fmt, ap); va_end(ap);
    if (n > (int) sizeof b - 2) n = sizeof b - 2;
    b[n++] = '\n'; if (write(logfd, b, n) < 0) {}
}
// hex of up to 4 KB (enough for every WSM buffer)
static const char *hex(const void *p, size_t n) {   // a ring of buffers: several per log line
    static __thread char ring[6][8200]; static __thread int r; char *b = ring[r++ % 6]; static const char *d = "0123456789abcdef";
    if (!p) return "(null)";
    if (n > 4096) n = 4096;
    for (size_t i = 0; i < n; i++) { b[2 * i] = d[((const uint8_t *) p)[i] >> 4]; b[2 * i + 1] = d[((const uint8_t *) p)[i] & 15]; }
    b[2 * n] = 0; return b;
}
static const char *bnhex(const BIGNUM *bn) {
    static __thread char b[2100]; uint8_t raw[1024];
    if (!bn) return "(null)";
    size_t n = (real_BN_num_bits(bn) + 7) / 8; if (n > sizeof raw) return "(too big)";
    real_BN_bn2bin(bn, raw); snprintf(b, sizeof b, "%s", n ? hex(raw, n) : "00"); return b;
}
static const char *pointhex(const EC_GROUP *g, const EC_POINT *p) {
    static __thread char b[300]; uint8_t raw[133];
    if (!g || !p) return "(null)";
    size_t n = real_EC_POINT_point2oct(g, p, 4 /* uncompressed */, raw, sizeof raw, NULL);
    snprintf(b, sizeof b, "%s", n ? hex(raw, n) : "(?)"); return b;
}
static const char *ciphername(const EVP_CIPHER *c) {
    if (!c) return "(same)";
    if (c == real_EVP_aes_128_gcm()) return "aes-128-gcm";
    if (c == real_EVP_aes_256_gcm()) return "aes-256-gcm";
    if (c == real_EVP_aes_256_ctr()) return "aes-256-ctr";
    return "other";
}
static const char *mdname(const EVP_MD *m) { return m == real_EVP_sha256() ? "sha256" : m == real_EVP_sha512() ? "sha512" : "other"; }
#define LOG(fmt, ...) do { if (wanted(__builtin_return_address(0))) out("%d @%05lx " fmt, (int) getpid(), (unsigned long) site(__builtin_return_address(0)), ##__VA_ARGS__); } while (0)

// ---------------------------------------------------------------- random
static void fill(uint8_t *b, size_t n) { for (size_t i = 0; i < n; i++) { static uint64_t w; static int k = 8; if (k == 8) { w = splitmix(&seed); k = 0; } b[i] = (uint8_t) (w >> (8 * k++)); } }
int RAND_bytes(uint8_t *buf, size_t len) {
    ENTER(); int r = 1;
    if (seeded) fill(buf, len); else r = real_RAND_bytes(buf, len);
    LOG("RAND_bytes len=%zu out=%s", len, hex(buf, len)); return r;
}
void RAND_bytes_with_additional_data(uint8_t *o, size_t n, const uint8_t user[32]) {
    ENTER();
    if (seeded) fill(o, n); else real_RAND_bytes_with_additional_data(o, n, user);
    LOG("RAND_bytes_with_additional_data len=%zu out=%s", n, hex(o, n));
}

// ---------------------------------------------------------------- elliptic curves
static uint8_t last_z[32]; static int have_z;                            // the last v1 shared secret (SHA256 masking)
EC_KEY *EC_KEY_new_by_curve_name(int nid) { ENTER(); EC_KEY *k = real_EC_KEY_new_by_curve_name(nid); LOG("EC_KEY_new_by_curve_name nid=%d -> %p", nid, k); return k; }
int EC_KEY_generate_key(EC_KEY *k) {
    ENTER(); int r = real_EC_KEY_generate_key(k);
    LOG("EC_KEY_generate_key key=%p r=%d priv=%s pub=%s", k, r, bnhex(real_EC_KEY_get0_private_key(k)), pointhex(real_EC_KEY_get0_group(k), real_EC_KEY_get0_public_key(k)));
    return r;
}
int ECDH_compute_key(void *o, size_t outlen, const EC_POINT *pub, const EC_KEY *priv, void *(*kdf)(const void *, size_t, void *, size_t *)) {
    ENTER(); int r = real_ECDH_compute_key(o, outlen, pub, priv, kdf);
    if (r == 32) { memcpy(last_z, o, 32); have_z = 1; }                // protocol v1 (P-256): see SHA256 below
    LOG("ECDH_compute_key priv-key=%p peer=%s kdf=%s outlen=%zu r=%d out=%s", priv, pointhex(real_EC_KEY_get0_group(priv), pub),
        kdf ? "custom" : "none", outlen, r, r > 0 ? hex(o, (size_t) r) : "-");
    return r;
}
size_t EC_POINT_point2oct(const EC_GROUP *g, const EC_POINT *p, int form, uint8_t *buf, size_t len, BN_CTX *ctx) {
    ENTER(); size_t r = real_EC_POINT_point2oct(g, p, form, buf, len, ctx);
    if (buf) LOG("EC_POINT_point2oct form=%d -> %zu %s", form, r, hex(buf, r)); return r;
}
int EC_POINT_oct2point(const EC_GROUP *g, EC_POINT *p, const uint8_t *buf, size_t len, BN_CTX *ctx) {
    ENTER(); int r = real_EC_POINT_oct2point(g, p, buf, len, ctx);
    LOG("EC_POINT_oct2point in=%s r=%d", hex(buf, len), r); return r;
}

// ---------------------------------------------------------------- hashes and HMAC
int SHA256_Init(void *c) { ENTER(); LOG("SHA256_Init ctx=%p", c); return real_SHA256_Init(c); }
int SHA256_Update(void *c, const void *d, size_t n) { ENTER(); LOG("SHA256_Update ctx=%p len=%zu data=%s", c, n, hex(d, n)); return real_SHA256_Update(c, d, n); }
int SHA256_Final(uint8_t o[32], void *c) { ENTER(); int r = real_SHA256_Final(o, c); LOG("SHA256_Final ctx=%p out=%s", c, hex(o, 32)); return r; }
// Protocol v1 hashes the 32-byte shared secret followed by 16 bytes from Samsung's white-box-protected
// table (docs/re/WSM-PROTOCOL.md, "Protocol v1"). Those 16 bytes are masked (xx) so traces never hold the
// table: any SHA-256 input that starts with the last 32-byte ECDH result has bytes 32..48 masked.
uint8_t *SHA256(const uint8_t *d, size_t n, uint8_t o[32]) {
    ENTER(); uint8_t *r = real_SHA256(d, n, o);
    if (have_z && n >= 48 && memcmp(d, last_z, 32) == 0) {
        char m[8200]; snprintf(m, sizeof m, "%s", hex(d, n)); memset(m + 64, 'x', 32);
        LOG("SHA256 len=%zu data=%s out=(masked: depends on the table)", n, m);
    } else LOG("SHA256 len=%zu data=%s out=%s", n, hex(d, n), hex(r, 32));
    return r;
}
uint8_t *SHA512(const uint8_t *d, size_t n, uint8_t o[64]) { ENTER(); uint8_t *r = real_SHA512(d, n, o); LOG("SHA512 len=%zu data=%s out=%s", n, hex(d, n), hex(r, 64)); return r; }
uint8_t *HMAC(const EVP_MD *md, const void *key, size_t kl, const uint8_t *d, size_t dl, uint8_t *o, unsigned *ol) {
    ENTER(); unsigned l = 0; uint8_t *r = real_HMAC(md, key, kl, d, dl, o, ol ? ol : &l);
    char k[8200]; snprintf(k, sizeof k, "%s", hex(key, kl));
    LOG("HMAC md=%s key=%s data=%s out=%s", mdname(md), k, hex(d, dl), r ? hex(r, ol ? *ol : l) : "-");
    return r;
}

// ---------------------------------------------------------------- ciphers
static struct { EVP_CIPHER_CTX *ctx; const EVP_CIPHER *c; int ivlen; } ctxs[64];
static pthread_mutex_t ctxm = PTHREAD_MUTEX_INITIALIZER;
static void remember(EVP_CIPHER_CTX *x, const EVP_CIPHER *c, int ivlen) {
    pthread_mutex_lock(&ctxm);
    int free_i = -1;
    for (int i = 0; i < 64; i++) {
        if (ctxs[i].ctx == x) { if (c) ctxs[i].c = c; if (ivlen) ctxs[i].ivlen = ivlen; pthread_mutex_unlock(&ctxm); return; }
        if (!ctxs[i].ctx && free_i < 0) free_i = i;
    }
    if (free_i < 0) free_i = (int) (((uintptr_t) x >> 4) % 64);
    ctxs[free_i].ctx = x; ctxs[free_i].c = c; ctxs[free_i].ivlen = ivlen;
    pthread_mutex_unlock(&ctxm);
}
static void lookup(EVP_CIPHER_CTX *x, const EVP_CIPHER **c, int *ivlen) {
    pthread_mutex_lock(&ctxm);
    for (int i = 0; i < 64; i++) if (ctxs[i].ctx == x) { *c = ctxs[i].c; *ivlen = ctxs[i].ivlen; break; }
    pthread_mutex_unlock(&ctxm);
}
static int init_common(int enc, EVP_CIPHER_CTX *x, const EVP_CIPHER *c, ENGINE *e, const uint8_t *key, const uint8_t *iv, void *ra) {
    int r = enc ? real_EVP_EncryptInit_ex(x, c, e, key, iv) : real_EVP_DecryptInit_ex(x, c, e, key, iv);
    remember(x, c, 0);
    const EVP_CIPHER *cc = c; int ivlen = 0; lookup(x, &cc, &ivlen);
    if (!ivlen && cc) ivlen = cc == real_EVP_aes_256_ctr() ? 16 : 12;
    if (wanted(ra)) {
        char k[200]; snprintf(k, sizeof k, "%s", key && cc ? hex(key, real_EVP_CIPHER_key_length(cc)) : "-");
        out("%d @%05lx EVP_%sInit_ex ctx=%p cipher=%s key=%s iv=%s", (int) getpid(), (unsigned long) site(ra), enc ? "Encrypt" : "Decrypt", x,
            ciphername(c), k, iv ? hex(iv, ivlen) : "-");
    }
    return r;
}
int EVP_EncryptInit_ex(EVP_CIPHER_CTX *x, const EVP_CIPHER *c, ENGINE *e, const uint8_t *k, const uint8_t *iv) { ENTER(); return init_common(1, x, c, e, k, iv, __builtin_return_address(0)); }
int EVP_DecryptInit_ex(EVP_CIPHER_CTX *x, const EVP_CIPHER *c, ENGINE *e, const uint8_t *k, const uint8_t *iv) { ENTER(); return init_common(0, x, c, e, k, iv, __builtin_return_address(0)); }
static int update_common(int enc, EVP_CIPHER_CTX *x, uint8_t *o, int *ol, const uint8_t *in, int il, void *ra) {
    char i[8200]; snprintf(i, sizeof i, "%s", hex(in, (size_t) il));
    int r = enc ? real_EVP_EncryptUpdate(x, o, ol, in, il) : real_EVP_DecryptUpdate(x, o, ol, in, il);
    if (wanted(ra)) out("%d @%05lx EVP_%sUpdate ctx=%p %s in=%s out=%s", (int) getpid(), (unsigned long) site(ra), enc ? "Encrypt" : "Decrypt", x,
                        o ? "data" : "aad", i, o && ol ? hex(o, (size_t) *ol) : "-");
    return r;
}
int EVP_EncryptUpdate(EVP_CIPHER_CTX *x, uint8_t *o, int *ol, const uint8_t *in, int il) { ENTER(); return update_common(1, x, o, ol, in, il, __builtin_return_address(0)); }
int EVP_DecryptUpdate(EVP_CIPHER_CTX *x, uint8_t *o, int *ol, const uint8_t *in, int il) { ENTER(); return update_common(0, x, o, ol, in, il, __builtin_return_address(0)); }
int EVP_EncryptFinal_ex(EVP_CIPHER_CTX *x, uint8_t *o, int *ol) { ENTER(); int r = real_EVP_EncryptFinal_ex(x, o, ol); LOG("EVP_EncryptFinal_ex ctx=%p r=%d out=%s", x, r, ol ? hex(o, (size_t) *ol) : "-"); return r; }
int EVP_DecryptFinal_ex(EVP_CIPHER_CTX *x, uint8_t *o, int *ol) { ENTER(); int r = real_EVP_DecryptFinal_ex(x, o, ol); LOG("EVP_DecryptFinal_ex ctx=%p r=%d (1 = tag ok) out=%s", x, r, ol ? hex(o, (size_t) *ol) : "-"); return r; }
int EVP_CIPHER_CTX_ctrl(EVP_CIPHER_CTX *x, int type, int arg, void *ptr) {
    ENTER();
    char before[300]; snprintf(before, sizeof before, "%s", type == 0x11 && ptr ? hex(ptr, (size_t) arg) : "");   // SET_TAG
    int r = real_EVP_CIPHER_CTX_ctrl(x, type, arg, ptr);
    if (type == 0x9) remember(x, NULL, arg);                                                                     // SET_IVLEN
    LOG("EVP_CIPHER_CTX_ctrl ctx=%p type=%#x%s arg=%d r=%d %s", x, type, type == 0x9 ? " (set ivlen)" : type == 0x10 ? " (get tag)" : type == 0x11 ? " (set tag)" : "",
        arg, r, type == 0x10 && ptr ? hex(ptr, (size_t) arg) : before);
    return r;
}
int AES_set_encrypt_key(const uint8_t *k, unsigned bits, AES_KEY_ *s) { ENTER(); LOG("AES_set_encrypt_key bits=%u key=%s ks=%p", bits, hex(k, bits / 8), s); return real_AES_set_encrypt_key(k, bits, s); }
int AES_set_decrypt_key(const uint8_t *k, unsigned bits, AES_KEY_ *s) { ENTER(); LOG("AES_set_decrypt_key bits=%u key=%s ks=%p", bits, hex(k, bits / 8), s); return real_AES_set_decrypt_key(k, bits, s); }
void AES_cbc_encrypt(const uint8_t *in, uint8_t *o, size_t n, const AES_KEY_ *s, uint8_t *iv, int enc) {
    ENTER(); char i[8200], v[40]; snprintf(i, sizeof i, "%s", hex(in, n)); snprintf(v, sizeof v, "%s", hex(iv, 16));
    real_AES_cbc_encrypt(in, o, n, s, iv, enc);
    LOG("AES_cbc_encrypt enc=%d ks=%p iv=%s in=%s out=%s", enc, s, v, i, hex(o, n));
}

// ---------------------------------------------------------------- white-box (calls only)
// Logged without any data: what these return in protocol v1 is Samsung's embedded secret table
// (docs/re/WSM-PROTOCOL.md, "Protocol v1"), which this tool must not record. Forwarded unchanged.
typedef long (*wb_fn)(long, long, long, long, long, long, long, long);
static long wb_forward(const char *name, wb_fn *real, void *ra, long a0, long a1, long a2, long a3, long a4, long a5, long a6, long a7) {
    ENTER();
    if (!*real) *real = (wb_fn) dlsym(RTLD_NEXT, name);
    if (wanted(ra)) out("%d @%05lx %s called (contents not logged)", (int) getpid(), (unsigned long) site(ra), name);
    return (*real)(a0, a1, a2, a3, a4, a5, a6, a7);
}
static wb_fn real_wb_dec, real_wb_enc;
long cbc_wb_decrypt_nopadding(long a0, long a1, long a2, long a3, long a4, long a5, long a6, long a7) {
    return wb_forward("cbc_wb_decrypt_nopadding", &real_wb_dec, __builtin_return_address(0), a0, a1, a2, a3, a4, a5, a6, a7);
}
long cbc_wb_encrypt_nopadding(long a0, long a1, long a2, long a3, long a4, long a5, long a6, long a7) {
    return wb_forward("cbc_wb_encrypt_nopadding", &real_wb_enc, __builtin_return_address(0), a0, a1, a2, a3, a4, a5, a6, a7);
}

// ---------------------------------------------------------------- big numbers
int BN_dec2bn(BIGNUM **o, const char *in) { ENTER(); int r = real_BN_dec2bn(o, in); LOG("BN_dec2bn \"%s\" -> %s", in ? in : "(null)", o && *o ? bnhex(*o) : "-"); return r; }
BIGNUM *BN_bin2bn(const uint8_t *in, size_t n, BIGNUM *ret) { ENTER(); BIGNUM *r = real_BN_bin2bn(in, n, ret); LOG("BN_bin2bn in=%s", hex(in, n)); return r; }
size_t BN_bn2bin(const BIGNUM *in, uint8_t *o) { ENTER(); size_t r = real_BN_bn2bin(in, o); LOG("BN_bn2bin -> %s", hex(o, r)); return r; }
int BN_div(BIGNUM *dv, BIGNUM *rem, const BIGNUM *num, const BIGNUM *div, BN_CTX *ctx) {
    ENTER(); char a[2100], d[2100]; snprintf(a, sizeof a, "%s", bnhex(num)); snprintf(d, sizeof d, "%s", bnhex(div));
    int r = real_BN_div(dv, rem, num, div, ctx);
    char q[2100]; snprintf(q, sizeof q, "%s", dv ? bnhex(dv) : "-");
    LOG("BN_div num=%s div=%s -> quot=%s rem=%s", a, d, q, rem ? bnhex(rem) : "-");
    return r;
}
