// SPDX-License-Identifier: GPL-3.0-or-later
//
// Interface of Samsung's WSM engine, libwsm2.so (closed source, not included).
//
// Our own declarations, written for interoperability from a study of the
// arm64 code of libwsm2.so and of Samsung's own JNI bridge, libwsm2_jni.so
// (Samsung Accessory Service 3.1.96.61123, WSM 2.2.13; hashes in env.sh). Samsung publishes no header;
// the function names are the library's exported symbols, everything else is our
// reading of the code. Re-check against new library builds (FINDINGS.md §61).
//
// How each part was established:
//  - Return types: every `ret` path of each function, and of the protocol-v1
//    and v2 implementations it dispatches to, was traced to the instruction
//    that sets the return register. A 32-bit write (w0) means int; a 64-bit
//    write (x0) means long or a pointer.
//  - Argument widths: how the callee first uses each register (x = 64 bits)
//    and how Samsung's bridge prepares it (sxtw = sign-extend to 64 bits).
//  - const: buffers Samsung's bridge passes in and releases without copying back.
//  - Buffer sizes: the length checks in Samsung's bridge, plus the message
//    sizes seen in tests.

#ifndef WATCHBRIDGE_WSM_H
#define WATCHBRIDGE_WSM_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

// ---- Handles -----------------------------------------------------------------
// Session and app-key handles are integers, not pointers. Init draws random
// bytes, takes 32 bits, makes them non-negative and widens them to 64 bits,
// retrying while the value is already in use. Every later call finds its
// session by walking a linked list and comparing each entry's stored 32-bit id
// (sign-extended) with the argument; sessions and app keys are separate lists.
// So handles are 0..2^31-1, and init reports failure as 0 or a negative value.
// (A random 0 is indistinguishable from failure; the chance is about 1 in 2^31
// and callers, like Samsung's app, simply treat it as a failure.)
typedef long wsm_session_t;
typedef long wsm_appkey_t;

// Status codes. Success is 1 for most int functions; 0 means failure or a
// missing argument. Errors are negative constants used consistently across the
// library: each error site passes the same constant to the internal logger
// (log line "WSM_E <version>_<build>> <code> <source line>") and returns it.
// The library contains no names for them. Codes found in the code, grouped:
//   -1 .. -27, -42     general (e.g. -17 is logged 21 times and returned 23 times)
//   -112, -200 .. -261 handshake / key handling (not mapped)
//   -500, -503         library state (-500 is logged when the state is missing,
//                      and -20 is then returned)
//   -901 .. -908       (not mapped)
// Samsung's apps give no names either: their Java wrapper only reports
// "error code : N", and maps all failures to three app-level outcomes. The one
// hint is in Samsung's Client.checkClientResponse, whose (unreachable, buggy)
// branch says -1 means "NOT identical HMAC. authentication error": the peer's
// response didn't verify.
// The ones we have tied to a cause:
#define WSM_ERR_AUTH_MISMATCH   (-1)    // WSM_Client_checkClientResponse: response didn't verify (Samsung's wording)
#define WSM_ERR_UNKNOWN_SESSION (-17)   // WSM_destroy: no session with this handle
#define WSM_ERR_UNKNOWN_APPKEY  (-18)   // WSM_destroyAppKey: no app key with this handle
#define WSM_ERR_NOT_READY       (-20)   // checked first by every exported function
// Init (as long) returns 0 for a missing identity string and -1, -2 or -3 for
// internal failures (allocation, random numbers; not mapped exactly).

// ---- Protocol version (global) -----------------------------------------------
// Selects the v1 or v2 handshake for all later calls: each exported function
// dispatches to a separate v1 or v2 implementation according to this setting.
// Returns the version now in effect (0 and 1 select 1; 2 selects 2), or
// WSM_ERR_NOT_READY for any other value (compared unsigned).
int WSM_set_protocol_version(unsigned int version);
int WSM_get_current_protocol_version(void);        // 1 or 2

// Hard-wired to return 0 in this build: it contains no Samsung daemon connection.
int is_WSM_connected(void);

// ---- Sessions ----------------------------------------------------------------
// server_id / client_id: NUL-terminated identity strings (the watch's peer id or
// Bluetooth address, and the phone's Bluetooth address). Samsung's bridge never
// releases them, so keep them valid for the session's lifetime.
// esap_key: a stored session key for fast re-authentication, or NULL.
wsm_session_t WSM_Client_init(const char *server_id, const char *client_id, const uint8_t *esap_key);
wsm_session_t WSM_Server_init(const char *server_id, const char *client_id, const uint8_t *esap_key);
int WSM_destroy(wsm_session_t s);                  // 1, WSM_ERR_UNKNOWN_SESSION or WSM_ERR_NOT_READY

// ---- Fresh handshake (sizes for protocol v1 / v2) -----------------------------
// Protocol v1 has no commitment: WSM_Client_generateCommitment returns
// WSM_ERR_NOT_READY, and the server builds its challenge from a zeroed buffer.
// Verified with re/wsm-cli (FINDINGS.md §65).
int WSM_Client_generateCommitment(wsm_session_t s, uint8_t *commitment_out);       // 67 bytes (v2)
int WSM_Server_generateClientChallenge(wsm_session_t s, uint8_t *buf);             // >= 70 / 136
int WSM_Client_checkAndGenerateServerChallenge(wsm_session_t s,
        const uint8_t *client_challenge,                                           // >= 70 / 136
        uint8_t *server_challenge_out);                                            // >= 102 / 200
int WSM_Server_checkAndGenerateClientResponse(wsm_session_t s,
        const uint8_t *server_challenge, uint8_t *client_response_out);            // 67 bytes
int WSM_Client_checkClientResponse(wsm_session_t s, const uint8_t *client_response);

// 6-character confirmation code (the same on both devices) plus NUL.
int WSM_generateConfirmMessage(wsm_session_t s, char code_out[7]);

// ---- Re-authentication from a stored key -------------------------------------
// *key_updated is set to 1 when the stored key was replaced.
int WSM_Reauth_Client_checkAndGenerateServerChallenge(wsm_session_t s,
        const uint8_t *client_challenge, uint8_t *server_challenge_out, int *key_updated);
int WSM_Reauth_Client_checkClientResponse(wsm_session_t s, const uint8_t *client_response);

// Session key for later re-authentication: a malloc'd buffer (96 bytes, as
// Samsung's app reads it) that the caller must free(), or NULL. In practice
// NULL without Samsung's system service.
uint8_t *WSM_getESAPKey(wsm_session_t s);

// ---- Message encryption ("AppCipher") ----------------------------------------
// One key per SAP service connection: the provider id and the consumer ids.
wsm_appkey_t WSM_createAppKey(wsm_session_t s, long provider_id, int32_t *consumer_ids, long count);
int WSM_destroyAppKey(wsm_appkey_t key);           // 1, WSM_ERR_UNKNOWN_APPKEY or WSM_ERR_NOT_READY

// Encrypt or decrypt buf[offset .. offset+length) in place. Internally a 32-bit
// result, sign-extended to 64 bits: positive on success (Samsung's app and ours
// use it as the output length), zero or negative on failure.
long WSM_encrypt2(wsm_appkey_t key, uint8_t *buf, long offset, long length);
long WSM_decrypt2(wsm_appkey_t key, uint8_t *buf, long offset, long length);

#ifdef __cplusplus
}
#endif

#endif // WATCHBRIDGE_WSM_H
