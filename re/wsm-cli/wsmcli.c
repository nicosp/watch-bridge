// SPDX-License-Identifier: GPL-3.0-or-later
//
// wsmcli: a lab for Samsung's WSM engine (libwsm2.so), for reverse engineering.
//
// It runs both ends of a WSM session locally (the phone/client in this process,
// the watch/server in a second process, since the library keeps process-wide
// state) and then lets you encrypt and decrypt chosen payloads with AppCipher.
// Use it to learn what handshake messages and encrypted SAP payloads look like:
// which bytes are headers, which are random, how much AppCipher adds, and which
// bytes its MAC covers.
//
// It cannot decrypt traffic captured from a real watch: the keys come from that
// session's secret, which a capture doesn't contain (docs/re/WSM-PROTOCOL.md).
//
// Interface: ../../app/wsm-jni/wsm.h. Build and run: re/wsm-cli/README.md.

#include <errno.h>
#include <fcntl.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/wait.h>
#include <unistd.h>

#include "wsm.h"

// Re-authentication from a stored key. The client side is in wsm.h (the app uses it); the watch
// (server) side is these two, which only Samsung's bridge imports (docs/re/WSM-CALLSITES.md). key_updated
// is an out-param on the "checkAndGenerate" calls (as the client ones have); passing it is harmless
// if a call ignores it.
extern int WSM_Reauth_Server_generateClientChallenge(wsm_session_t s, uint8_t *buf);
extern int WSM_Reauth_Server_checkAndGenerateClientResponse(wsm_session_t s,
        const uint8_t *server_challenge, uint8_t *client_response_out, int *key_updated);
#define ESAP_LEN 96                   // WSM_getESAPKey's buffer (wsm.h)
static void server_fail(const char *what, long rc);   // defined with the other server code below

#define MAXMSG 4096
#define HEADROOM 256          // AppCipher output growth allowance (17 B -> 101 B seen)

// ---- options -----------------------------------------------------------------
static struct {
    unsigned version;         // WSM protocol version
    const char *server_id, *client_id;
    long provider;            // AppCipher provider id
    int32_t consumers[16]; long nconsumers;
    int from_server;          // encrypt on the server (watch) side instead
    int runs, max_len, quiet;
} opt = { 2, "34:14:5F:00:11:22", "AA:BB:CC:DD:EE:FF", 1, {2}, 1, 0, 3, 64, 0 };

static const char *errname(long rc) {
    switch (rc) {
    case WSM_ERR_AUTH_MISMATCH:   return " (auth mismatch: response didn't verify)";
    case WSM_ERR_UNKNOWN_SESSION: return " (unknown session)";
    case WSM_ERR_UNKNOWN_APPKEY:  return " (unknown app key)";
    case WSM_ERR_NOT_READY:       return " (not ready)";
    case 0:                       return " (failure)";
    default:                      return rc < 0 ? " (unmapped error code; see wsm.h)" : "";
    }
}
static void die(const char *what, long rc) { fprintf(stderr, "wsmcli: %s failed: rc=%ld%s\n", what, rc, errname(rc)); exit(1); }

// ---- framing between the two processes: [op][len:4][data] ----------------------
static int rd, wr;            // our ends of the two pipes

static void xwrite(const void *p, size_t n) {
    const uint8_t *b = p;
    while (n) { ssize_t k = write(wr, b, n); if (k <= 0) { if (errno == EINTR) continue; perror("wsmcli: write"); exit(1); } b += k; n -= (size_t) k; }
}
static void xread(void *p, size_t n) {
    uint8_t *b = p;
    while (n) { ssize_t k = read(rd, b, n); if (k <= 0) { if (k < 0 && errno == EINTR) continue; fprintf(stderr, "wsmcli: peer process exited\n"); exit(1); } b += k; n -= (size_t) k; }
}
static void send_frame(char op, const void *data, uint32_t len) { xwrite(&op, 1); xwrite(&len, 4); if (len) xwrite(data, len); }
static uint32_t recv_frame(char expect, void *data, uint32_t cap) {
    char op; uint32_t len; xread(&op, 1); xread(&len, 4);
    if (len > cap) { fprintf(stderr, "wsmcli: frame too large\n"); exit(1); }
    if (len) xread(data, len);
    if (op == 'X') { fprintf(stderr, "wsmcli: server side: %.*s\n", (int) len, (char *) data); exit(1); }
    if (op != expect) { fprintf(stderr, "wsmcli: protocol error (got '%c', want '%c')\n", op, expect); exit(1); }
    return len;
}

// A handshake message's third byte is its total length ([version][type][length]...).
static uint32_t msglen(const uint8_t *m) { return m[2] ? m[2] : 3; }

// ---- output ------------------------------------------------------------------
static void hexdump(const char *indent, const uint8_t *b, size_t n, const uint8_t *vary) {
    for (size_t i = 0; i < n; i += 16) {
        printf("%s%04zx ", indent, i);
        for (size_t j = i; j < i + 16 && j < n; j++) {
            if (vary && vary[j]) printf(" ..");
            else printf(" %02x", b[j]);
        }
        putchar('\n');
    }
    if (!n) printf("%s(empty)\n", indent);
}
static void hexline(const uint8_t *b, size_t n) { for (size_t i = 0; i < n; i++) printf("%02x", b[i]); putchar('\n'); }

// Samsung's state machines read the session key right after authentication, on
// both sides, before the session counts as confirmed; WSM_createAppKey returns 0
// without it (see app/.../secure/WsmBlobCrypto.java). The key itself is unused.
static void finalize_session(wsm_session_t s) { uint8_t *k = WSM_getESAPKey(s); free(k); }
// Capture the exported key (for re-auth). getESAPKey returns it once, so this both finalizes and
// keeps it. Returns 1 and fills out[ESAP_LEN] on success, else 0.
static int capture_esap(wsm_session_t s, uint8_t *out) {
    uint8_t *k = WSM_getESAPKey(s);
    if (!k) return 0;
    memcpy(out, k, ESAP_LEN); free(k); return 1;
}

// The watch side of a re-auth: tear down the fresh session, re-init from the stored key, then
// client-challenge -> (server challenge in) -> client-response. Cleans up and does not return.
static void server_reauth_and_exit(wsm_session_t olds, wsm_appkey_t oldk, const uint8_t *stored) {
    if (!stored) { send_frame('X', "server has no exported key", 26); exit(1); }
    WSM_destroyAppKey(oldk); WSM_destroy(olds);
    wsm_session_t s = WSM_Server_init(opt.server_id, opt.client_id, stored);
    if (s <= 0) server_fail("WSM_Server_init (reauth)", s);
    uint8_t m[MAXMSG], out[MAXMSG]; int ku = 0;
    memset(m, 0, sizeof m);
    int rc = WSM_Reauth_Server_generateClientChallenge(s, m);
    if (rc <= 0) server_fail("WSM_Reauth_Server_generateClientChallenge", rc);
    send_frame('M', m, msglen(m));
    memset(m, 0, sizeof m); memset(out, 0, sizeof out);
    recv_frame('M', m, sizeof m);
    rc = WSM_Reauth_Server_checkAndGenerateClientResponse(s, m, out, &ku);
    if (rc <= 0) server_fail("WSM_Reauth_Server_checkAndGenerateClientResponse", rc);
    send_frame('M', out, msglen(out));
    finalize_session(s);
    char code[7] = {0};
    rc = WSM_generateConfirmMessage(s, code);
    send_frame('C', code, rc > 0 ? 6 : 0);
    WSM_destroy(s);
    exit(0);
}

// ---- server (watch side), run in a separate process ----------------------------
static void server_fail(const char *what, long rc) {
    char m[160]; int n = snprintf(m, sizeof m, "%s failed: rc=%ld%s", what, rc, errname(rc));
    send_frame('X', m, (uint32_t) n); exit(1);
}

static int server_main(void) {
    uint8_t m[MAXMSG], out[MAXMSG];
    WSM_set_protocol_version(opt.version);
    wsm_session_t s = WSM_Server_init(opt.server_id, opt.client_id, NULL);
    if (s <= 0) server_fail("WSM_Server_init", s);

    // 1 <- commitment (empty in v1) ; 2 -> client challenge (generated in place after it)
    memset(m, 0, sizeof m);
    recv_frame('M', m, sizeof m);
    int rc = WSM_Server_generateClientChallenge(s, m);
    if (rc <= 0) server_fail("WSM_Server_generateClientChallenge", rc);
    send_frame('M', m, msglen(m));
    // 3 <- server challenge ; 4 -> client response
    memset(m, 0, sizeof m); memset(out, 0, sizeof out);
    recv_frame('M', m, sizeof m);
    rc = WSM_Server_checkAndGenerateClientResponse(s, m, out);
    if (rc <= 0) server_fail("WSM_Server_checkAndGenerateClientResponse", rc);
    send_frame('M', out, msglen(out));

    uint8_t srv_esap[ESAP_LEN]; int srv_has = capture_esap(s, srv_esap);
    char code[7] = {0};
    rc = WSM_generateConfirmMessage(s, code);
    send_frame('C', code, rc > 0 ? 6 : 0);

    wsm_appkey_t k = WSM_createAppKey(s, opt.provider, opt.consumers, opt.nconsumers);
    if (k <= 0) server_fail("WSM_createAppKey", k);

    // Requests: 'E' encrypt / 'D' decrypt the data; reply 'R' = [rc:8][output].
    for (;;) {
        char op; uint32_t len; xread(&op, 1); xread(&len, 4);
        if (op == 'Q') break;
        if (op == 'A') server_reauth_and_exit(s, k, srv_has ? srv_esap : NULL);   // re-auth: cleans up and exits
        static uint8_t buf[MAXMSG + HEADROOM];
        if (len > MAXMSG) server_fail("request too large", 0);
        memset(buf, 0, sizeof buf);
        if (len) xread(buf, len);
        long r = op == 'E' ? WSM_encrypt2(k, buf, 0, len) : WSM_decrypt2(k, buf, 0, len);
        uint32_t olen = r > 0 && r <= MAXMSG + HEADROOM - 8 ? (uint32_t) r : 0;
        static uint8_t reply[8 + MAXMSG + HEADROOM];
        memcpy(reply, &r, 8); memcpy(reply + 8, buf, olen);
        send_frame('R', reply, 8 + olen);
    }
    WSM_destroyAppKey(k);
    WSM_destroy(s);
    return 0;
}

// ---- client (phone side) -------------------------------------------------------
typedef struct { uint8_t m[4][MAXMSG]; uint32_t len[4]; char ccode[7], scode[7]; wsm_session_t s; wsm_appkey_t k; pid_t pid; uint8_t esap[ESAP_LEN]; int has_esap; } session;

static const char *self_path;

static void start_server(session *ss) {
    int c2s[2], s2c[2];
    if (pipe(c2s) || pipe(s2c)) { perror("wsmcli: pipe"); exit(1); }
    ss->pid = fork();
    if (ss->pid < 0) { perror("wsmcli: fork"); exit(1); }
    if (ss->pid == 0) {
        // A fresh process image, so the library's global state (including any
        // random-number state set up at load time) is not shared with the client.
        char fds[32], prov[24], ver[8], cons[16 * 12] = "";
        snprintf(fds, sizeof fds, "%d,%d", c2s[0], s2c[1]);
        snprintf(prov, sizeof prov, "%ld", opt.provider);
        snprintf(ver, sizeof ver, "%u", opt.version);
        for (long i = 0; i < opt.nconsumers; i++)
            snprintf(cons + strlen(cons), sizeof cons - strlen(cons), "%s%d", i ? "," : "", opt.consumers[i]);
        close(c2s[1]); close(s2c[0]);
        execl(self_path, self_path, "--server-fds", fds, "-v", ver, "-s", opt.server_id, "-c", opt.client_id,
              "-p", prov, "-C", cons, "__server", (char *) NULL);
        perror("wsmcli: exec"); _exit(1);
    }
    close(c2s[0]); close(s2c[1]);
    rd = s2c[0]; wr = c2s[1];
}

static void handshake(session *ss) {
    uint8_t buf[MAXMSG];
    start_server(ss);
    if (WSM_set_protocol_version(opt.version) != (int) (opt.version == 0 ? 1 : opt.version)) die("WSM_set_protocol_version", WSM_ERR_NOT_READY);
    ss->s = WSM_Client_init(opt.server_id, opt.client_id, NULL);
    if (ss->s <= 0) die("WSM_Client_init", ss->s);

    // Protocol v1 has no commitment: the watch side opens with its challenge.
    int rc;
    ss->len[0] = 0;
    if (WSM_get_current_protocol_version() >= 2) {
        memset(buf, 0, sizeof buf);
        rc = WSM_Client_generateCommitment(ss->s, buf);
        if (rc <= 0) die("WSM_Client_generateCommitment", rc);
        ss->len[0] = msglen(buf); memcpy(ss->m[0], buf, ss->len[0]);
    }
    send_frame('M', ss->m[0], ss->len[0]);

    ss->len[1] = recv_frame('M', ss->m[1], MAXMSG);
    memset(buf, 0, sizeof buf);
    rc = WSM_Client_checkAndGenerateServerChallenge(ss->s, ss->m[1], buf);
    if (rc <= 0) die("WSM_Client_checkAndGenerateServerChallenge", rc);
    ss->len[2] = msglen(buf); memcpy(ss->m[2], buf, ss->len[2]);
    send_frame('M', buf, ss->len[2]);

    ss->len[3] = recv_frame('M', ss->m[3], MAXMSG);
    rc = WSM_Client_checkClientResponse(ss->s, ss->m[3]);
    if (rc <= 0) die("WSM_Client_checkClientResponse", rc);

    ss->has_esap = capture_esap(ss->s, ss->esap);
    memset(ss->ccode, 0, 7); memset(ss->scode, 0, 7);
    if (WSM_generateConfirmMessage(ss->s, ss->ccode) <= 0) strcpy(ss->ccode, "?");
    recv_frame('C', ss->scode, 6);

    ss->k = WSM_createAppKey(ss->s, opt.provider, opt.consumers, opt.nconsumers);
    if (ss->k <= 0) die("WSM_createAppKey", ss->k);
}

static void finish(session *ss) {
    send_frame('Q', NULL, 0);
    int st; waitpid(ss->pid, &st, 0);
    close(rd); close(wr);
    WSM_destroyAppKey(ss->k);
    WSM_destroy(ss->s);
}

// Encrypt (op 'E') or decrypt ('D') on one side. Returns the library's result;
// out receives the output bytes.
static long cipher(session *ss, char op, int on_server, const uint8_t *in, uint32_t len, uint8_t *out, uint32_t *olen) {
    if (on_server) {
        static uint8_t reply[8 + MAXMSG + HEADROOM];
        send_frame(op, in, len);
        uint32_t n = recv_frame('R', reply, sizeof reply);
        long r; memcpy(&r, reply, 8);
        *olen = n - 8; memcpy(out, reply + 8, *olen);
        return r;
    }
    static uint8_t buf[MAXMSG + HEADROOM];
    memset(buf, 0, sizeof buf); memcpy(buf, in, len);
    long r = op == 'E' ? WSM_encrypt2(ss->k, buf, 0, len) : WSM_decrypt2(ss->k, buf, 0, len);
    *olen = r > 0 && r <= MAXMSG + HEADROOM ? (uint32_t) r : 0;
    memcpy(out, buf, *olen);
    return r;
}

// ---- commands ----------------------------------------------------------------
static const char *MSGNAME[4] = { "1 commitment       phone -> watch", "2 client challenge watch -> phone",
                                  "3 server challenge phone -> watch", "4 client response  watch -> phone" };

static int cmd_handshake(void) {
    static session ss[64];
    int runs = opt.runs < 1 ? 1 : opt.runs > 64 ? 64 : opt.runs;
    for (int r = 0; r < runs; r++) { handshake(&ss[r]); finish(&ss[r]); }
    printf("WSM protocol v%d, %d run%s, server id \"%s\", client id \"%s\"\n",
           WSM_get_current_protocol_version(), runs, runs > 1 ? "s" : "", opt.server_id, opt.client_id);
    for (int i = 0; i < 4; i++) {
        uint32_t n = ss[0].len[i]; int same_len = 1;
        static uint8_t vary[MAXMSG]; memset(vary, 0, sizeof vary);
        for (int r = 1; r < runs; r++) {
            if (ss[r].len[i] != n) same_len = 0;
            for (uint32_t j = 0; j < n && j < ss[r].len[i]; j++) if (ss[r].m[i][j] != ss[0].m[i][j]) vary[j] = 1;
        }
        uint32_t nv = 0; for (uint32_t j = 0; j < n; j++) nv += vary[j];
        if (!n) { printf("\n%s: not used in protocol v1\n", MSGNAME[i]); continue; }
        printf("\n%s: %u bytes, header version=%u type=%u length=%u\n", MSGNAME[i], n, ss[0].m[i][0], ss[0].m[i][1], ss[0].m[i][2]);
        if (runs > 1) {
            printf("  %u of %u bytes vary across runs (shown as ..)%s\n", nv, n, same_len ? "" : "; LENGTH VARIES");
            hexdump("  ", ss[0].m[i], n, vary);
        } else hexdump("  ", ss[0].m[i], n, NULL);
    }
    printf("\nconfirmation code: phone %s, watch %s (%s)\n", ss[0].ccode, ss[0].scode,
           strcmp(ss[0].ccode, ss[0].scode) ? "MISMATCH" : "match");
    return 0;
}

static const char *RMSG[3] = { "1 client challenge watch -> phone", "2 server challenge phone -> watch",
                               "3 client response  watch -> phone" };

// A fresh handshake, then re-authentication from the exported keys (what every reconnect does).
static int cmd_reauth(void) {
    static session ss;
    handshake(&ss);
    if (!ss.has_esap) die("the client did not export a session key (getESAPKey NULL)", 0);
    uint8_t stored[ESAP_LEN]; memcpy(stored, ss.esap, ESAP_LEN);
    send_frame('A', NULL, 0);                                  // ask the watch side to re-auth
    WSM_destroyAppKey(ss.k); WSM_destroy(ss.s);
    wsm_session_t s = WSM_Client_init(opt.server_id, opt.client_id, stored);
    if (s <= 0) die("WSM_Client_init (reauth)", s);

    uint8_t cc[MAXMSG], sc[MAXMSG], cr[MAXMSG]; uint32_t cl[3]; int ku = 0;
    cl[0] = recv_frame('M', cc, MAXMSG);
    memset(sc, 0, sizeof sc);
    int rc = WSM_Reauth_Client_checkAndGenerateServerChallenge(s, cc, sc, &ku);
    if (rc <= 0) die("WSM_Reauth_Client_checkAndGenerateServerChallenge", rc);
    cl[1] = msglen(sc); send_frame('M', sc, cl[1]);
    cl[2] = recv_frame('M', cr, MAXMSG);
    rc = WSM_Reauth_Client_checkClientResponse(s, cr);
    if (rc <= 0) die("WSM_Reauth_Client_checkClientResponse", rc);

    finalize_session(s);
    char ccode[7] = {0}, scode[7] = {0};
    if (WSM_generateConfirmMessage(s, ccode) <= 0) strcpy(ccode, "?");
    recv_frame('C', scode, 6);
    int st; waitpid(ss.pid, &st, 0); close(rd); close(wr);

    printf("WSM re-auth from the stored key, protocol v%d, server id \"%s\", client id \"%s\", key_updated=%d\n",
           WSM_get_current_protocol_version(), opt.server_id, opt.client_id, ku);
    const uint8_t *msg[3] = { cc, sc, cr };
    for (int i = 0; i < 3; i++) {
        printf("\n%s: %u bytes, header version=%u type=%u length=%u\n", RMSG[i], cl[i], msg[i][0], msg[i][1], msg[i][2]);
        hexdump("  ", msg[i], cl[i], NULL);
    }
    printf("\nconfirmation code: phone %s, watch %s (%s)\n", ccode, scode, strcmp(ccode, scode) ? "MISMATCH" : "match");
    WSM_destroy(s);
    return 0;
}

static int parse_hex(const char *s, uint8_t *out, uint32_t cap) {
    uint32_t n = 0; int hi = -1;
    for (; *s; s++) {
        int v;
        if (*s >= '0' && *s <= '9') v = *s - '0';
        else if (*s >= 'a' && *s <= 'f') v = *s - 'a' + 10;
        else if (*s >= 'A' && *s <= 'F') v = *s - 'A' + 10;
        else if (*s == ' ' || *s == ':' || *s == '\n' || *s == '\t' || *s == '-') continue;
        else return -1;
        if (hi < 0) hi = v; else { if (n >= cap) return -1; out[n++] = (uint8_t) (hi << 4 | v); hi = -1; }
    }
    return hi < 0 ? (int) n : -1;
}

// kind: 't' text, 'f' file ("-" = stdin), 'x' hex.
static int load_input(char kind, const char *v, uint8_t *buf, uint32_t *len) {
    if (!v) { fprintf(stderr, "wsmcli: give the payload as HEX, -t TEXT or -f FILE (- for stdin)\n"); return -1; }
    if (kind == 't') { size_t n = strlen(v); if (n > MAXMSG) return -1; memcpy(buf, v, n); *len = (uint32_t) n; return 0; }
    if (kind == 'f') {
        FILE *f = strcmp(v, "-") ? fopen(v, "rb") : stdin;
        if (!f) { perror(v); return -1; }
        size_t n = fread(buf, 1, MAXMSG, f); if (f != stdin) fclose(f); *len = (uint32_t) n; return 0;
    }
    int n = parse_hex(v, buf, MAXMSG);
    if (n < 0) { fprintf(stderr, "wsmcli: bad hex payload\n"); return -1; }
    *len = (uint32_t) n; return 0;
}

static int cmd_encrypt(uint8_t *pt, uint32_t len) {
    session ss; static uint8_t ct[MAXMSG + HEADROOM], back[MAXMSG + HEADROOM]; uint32_t clen, blen;
    handshake(&ss);
    int srv = opt.from_server;
    printf("AppCipher provider %ld, consumers", opt.provider);
    for (long i = 0; i < opt.nconsumers; i++) printf(" %d", opt.consumers[i]);
    printf("; encrypting on the %s side\n\nplaintext (%u bytes):\n", srv ? "watch" : "phone", len);
    hexdump("  ", pt, len, NULL);
    for (int r = 0; r < opt.runs; r++) {
        long rc = cipher(&ss, 'E', srv, pt, len, ct, &clen);
        if (rc <= 0) die("WSM_encrypt2", rc);
        printf("\nciphertext #%d (%u bytes, +%d):\n", r + 1, clen, (int) clen - (int) len);
        hexdump("  ", ct, clen, NULL);
        if (!opt.quiet) { printf("  hex: "); hexline(ct, clen); }
        rc = cipher(&ss, 'D', !srv, ct, clen, back, &blen);
        printf("  decrypted on the %s side: %s\n", srv ? "phone" : "watch",
               rc > 0 && blen == len && !memcmp(back, pt, len) ? "OK, matches the plaintext" : "FAILED");
        if (rc <= 0) printf("  (rc=%ld%s)\n", rc, errname(rc));
    }
    finish(&ss);
    return 0;
}

static int cmd_layout(void) {
    session ss; handshake(&ss);
    static uint8_t pt[MAXMSG], a[MAXMSG + HEADROOM], b[MAXMSG + HEADROOM], back[MAXMSG + HEADROOM];
    int fd = open("/dev/urandom", O_RDONLY); if (fd < 0 || read(fd, pt, sizeof pt) != (ssize_t) sizeof pt) { perror("urandom"); return 1; } close(fd);
    printf("AppCipher layout, phone -> watch, provider %ld. Each length encrypted twice.\n\n", opt.provider);
    printf("  plain  cipher  overhead  bytes differing between the two encryptions\n");
    int prev = -1, step_from = -1;
    for (int len = 0; len <= opt.max_len; len++) {
        uint32_t la, lb;
        long ra = cipher(&ss, 'E', 0, pt, (uint32_t) len, a, &la);
        long rb = cipher(&ss, 'E', 0, pt, (uint32_t) len, b, &lb);
        if (ra <= 0 || rb <= 0) { printf("  %5d  encrypt failed: rc=%ld%s\n", len, ra <= 0 ? ra : rb, errname(ra <= 0 ? ra : rb)); continue; }
        int diff = 0, first = -1, last = -1;
        for (uint32_t j = 0; j < la && j < lb; j++) if (a[j] != b[j]) { diff++; if (first < 0) first = (int) j; last = (int) j; }
        if ((int) la != prev) {
            printf("  %5d  %6u  %8d  %d", len, la, (int) la - len, diff);
            if (diff) printf(" (offsets %d..%d)", first, last);
            putchar('\n');
            if (prev >= 0 && step_from < 0) step_from = len;
            prev = (int) la;
        }
    }
    printf("  (rows printed only where the ciphertext length changes)\n");

    // Where does the plaintext go? Encrypt a recognisable pattern and look for it.
    uint32_t n = 32, lc; uint8_t pat[32]; for (int i = 0; i < 32; i++) pat[i] = (uint8_t) (0xA0 + i);
    long rc = cipher(&ss, 'E', 0, pat, n, a, &lc);
    if (rc > 0) {
        int at = -1; for (uint32_t j = 0; j + n <= lc; j++) if (!memcmp(a + j, pat, n)) { at = (int) j; break; }
        printf("\n32-byte pattern a0..bf: %s", at >= 0 ? "appears IN CLEAR at offset " : "not visible in the ciphertext (encrypted)\n");
        if (at >= 0) printf("%d\n", at);
        printf("  ciphertext (%u bytes):\n", lc); hexdump("  ", a, lc, NULL);

        // Which bytes does the integrity check cover? Flip each byte and try to decrypt.
        static char res[MAXMSG + HEADROOM]; uint32_t lb;
        for (uint32_t j = 0; j < lc; j++) {
            memcpy(b, a, lc); b[j] ^= 0x01;
            long r = cipher(&ss, 'D', 1, b, lc, back, &lb);
            res[j] = r > 0 ? (lb == n && !memcmp(back, pat, n) ? '=' : '~') : 'x';
        }
        printf("\nFlipping one bit in each ciphertext byte, then decrypting on the watch side:\n");
        printf("  x = rejected, = = accepted with the original plaintext, ~ = accepted but plaintext changed\n");
        for (uint32_t j = 0; j < lc; j += 64) { printf("  %04x  ", j); for (uint32_t i = j; i < j + 64 && i < lc; i++) putchar(res[i]); putchar('\n'); }

        // Replays and ordering: the watch side decrypts the same message twice,
        // and an older message after a newer one.
        uint32_t l1, l2;
        cipher(&ss, 'E', 0, pat, n, a, &l1);
        cipher(&ss, 'E', 0, pat, n, b, &l2);
        static uint8_t a2[MAXMSG + HEADROOM]; memcpy(a2, a, l1);
        long d1 = cipher(&ss, 'D', 1, b, l2, back, &lb);
        long d2 = cipher(&ss, 'D', 1, b, l2, back, &lb);
        long d3 = cipher(&ss, 'D', 1, a2, l1, back, &lb);
        printf("\nReplay and ordering (watch side decrypting):\n");
        printf("  newest message:              %s\n", d1 > 0 ? "accepted" : "rejected");
        printf("  same message again (replay): %s\n", d2 > 0 ? "accepted: no replay protection" : "rejected");
        printf("  older message after newer:   %s\n", d3 > 0 ? "accepted: no ordering check" : "rejected");
    }

    // Block mode: two identical 16-byte plaintext blocks. If the ciphertext
    // repeats too, each block is encrypted on its own (ECB-like).
    {
        uint8_t twin[32]; uint32_t lt; static uint8_t ct2[MAXMSG + HEADROOM];
        for (int i = 0; i < 32; i++) twin[i] = (uint8_t) (0x30 + i % 16);
        if (cipher(&ss, 'E', 0, twin, 32, ct2, &lt) > 0) {
            int rep = -1;
            for (uint32_t x = 0; x + 16 <= lt && rep < 0; x++)
                for (uint32_t y = x + 16; y + 16 <= lt; y++) if (!memcmp(ct2 + x, ct2 + y, 16)) { rep = (int) x; break; }
            printf("\nTwo identical 16-byte plaintext blocks: ");
            if (rep >= 0) printf("ciphertext repeats a 16-byte block (offset %d): blocks encrypted independently (ECB-like)\n", rep);
            else printf("no repeated 16-byte block in the ciphertext (chained or randomized)\n");
        }
    }

    // Fields: encrypt one plaintext several times and compare byte by byte.
    enum { K = 8 }; uint32_t fl = 16, cl = 0;
    static uint8_t c[K][MAXMSG + HEADROOM];
    for (int r = 0; r < K; r++) if (cipher(&ss, 'E', 0, pat, fl, c[r], &cl) <= 0) cl = 0;
    if (cl) {
        printf("\nFields (%d encryptions of the same %u-byte plaintext, %u-byte ciphertext):\n", K, fl, cl);
        printf("  c = constant, v = varies\n  0000  ");
        for (uint32_t j = 0; j < cl; j++) {
            int same = 1; for (int r = 1; r < K; r++) if (c[r][j] != c[0][j]) same = 0;
            putchar(same ? 'c' : 'v');
            if (j % 64 == 63 && j + 1 < cl) printf("\n  %04x  ", j + 1);
        }
        putchar('\n');
        for (uint32_t o = 0; o + 4 <= cl; o++) {
            for (int be = 0; be < 2; be++) {
                uint32_t v[K];
                for (int r = 0; r < K; r++) {
                    const uint8_t *q = c[r] + o;
                    v[r] = be ? (uint32_t) q[0] << 24 | q[1] << 16 | q[2] << 8 | q[3]
                              : (uint32_t) q[3] << 24 | q[2] << 16 | q[1] << 8 | q[0];
                }
                int inc = 1; for (int r = 1; r < K; r++) if (v[r] != v[r - 1] + 1) inc = 0;
                if (inc) printf("  counter: 32-bit %s at offset %u (plaintext length + %d), now %u, in clear\n",
                                be ? "big-endian" : "little-endian", o, (int) o - (int) fl, v[K - 1]);
            }
        }
    }
    finish(&ss);
    return 0;
}

static void usage(void) {
    fputs("usage: wsmcli [options] COMMAND\n"
          "\n"
          "Runs both ends of a WSM session locally (phone side here, watch side in a\n"
          "second process) with Samsung's libwsm2.so, for studying the formats. It\n"
          "cannot decrypt traffic captured from a real watch: keys never leave the library.\n"
          "\n"
          "commands:\n"
          "  handshake               print the 4 handshake messages and the confirmation code;\n"
          "                          with -n N, mark the bytes that change between runs\n"
          "  encrypt HEX|-t TEXT|-f FILE\n"
          "                          encrypt a payload with AppCipher, print the ciphertext and\n"
          "                          check that the other side decrypts it (-n N: N encryptions)\n"
          "  layout                  map AppCipher's format: overhead per length, random bytes,\n"
          "                          where the plaintext goes, which bytes the MAC covers\n"
          "  reauth                  a fresh handshake, then re-authentication from the stored key\n"
          "\n"
          "options:\n"
          "  -v 1|2        WSM protocol version (default 2)\n"
          "  -s ID, -c ID  server (watch) and client (phone) identity strings\n"
          "  -p N          AppCipher provider id (default 1)\n"
          "  -C N[,N...]   AppCipher consumer ids (default 2)\n"
          "  -w            encrypt on the watch side (encrypt command)\n"
          "  -n N          runs: handshakes to compare (default 3) or encryptions (default 1)\n"
          "  -m N          largest plaintext length for layout (default 64)\n"
          "  -q            no single-line hex output\n", stderr);
}

int main(int argc, char **argv) {
    // Our own path for re-running as the watch side. Not /proc/self/exe: under
    // ARM translation on an x86_64 emulator that names the translator.
    static char self[4096];
    self_path = realpath(argv[0], self) ? self : "/proc/self/exe";
    int fds_r = -1, fds_w = -1, runs_set = 0;
    const char *cmd = NULL, *payload = NULL; char kind = 'x';
    // Options may come before or after the command.
    for (int i = 1; i < argc; i++) {
        const char *a = argv[i], *v = i + 1 < argc ? argv[i + 1] : NULL;
        if (a[0] != '-' || !a[1]) {
            if (!cmd) cmd = a;
            else if (!payload) payload = a;
            else { usage(); return 2; }
            continue;
        }
        if (!strcmp(a, "-w")) { opt.from_server = 1; continue; }
        if (!strcmp(a, "-q")) { opt.quiet = 1; continue; }
        if (!strcmp(a, "-h") || !strcmp(a, "--help")) { usage(); return 0; }
        if (!v) { usage(); return 2; }
        i++;
        if (!strcmp(a, "-t") || !strcmp(a, "-f")) { kind = a[1]; payload = v; }
        else if (!strcmp(a, "-v")) opt.version = (unsigned) atoi(v);
        else if (!strcmp(a, "-s")) opt.server_id = v;
        else if (!strcmp(a, "-c")) opt.client_id = v;
        else if (!strcmp(a, "-p")) opt.provider = atol(v);
        else if (!strcmp(a, "-n")) { opt.runs = atoi(v); runs_set = 1; }
        else if (!strcmp(a, "-m")) opt.max_len = atoi(v) > MAXMSG ? MAXMSG : atoi(v);
        else if (!strcmp(a, "-C")) {
            opt.nconsumers = 0;
            for (char *p = (char *) v; *p && opt.nconsumers < 16; ) { opt.consumers[opt.nconsumers++] = (int32_t) strtol(p, &p, 10); if (*p == ',') p++; else break; }
        } else if (!strcmp(a, "--server-fds")) sscanf(v, "%d,%d", &fds_r, &fds_w);
        else { usage(); return 2; }
    }
    if (!cmd) { usage(); return 2; }

    if (!strcmp(cmd, "__server")) { rd = fds_r; wr = fds_w; return server_main(); }
    if (!strcmp(cmd, "handshake")) return cmd_handshake();
    if (!strcmp(cmd, "layout")) return cmd_layout();
    if (!strcmp(cmd, "reauth")) return cmd_reauth();
    if (!strcmp(cmd, "encrypt")) {
        static uint8_t pt[MAXMSG]; uint32_t len;
        if (!runs_set) opt.runs = 1;
        if (load_input(kind, payload, pt, &len)) return 2;
        return cmd_encrypt(pt, len);
    }
    usage();
    return 2;
}
