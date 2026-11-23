// SPDX-License-Identifier: GPL-3.0-or-later
//
// Open-source replacement for Samsung's libwsm2_jni.so.
//
// Samsung's bridge only converts Java arguments and forwards each call to the
// WSM engine in libwsm2.so. This file does the same, so the only closed-source
// code left in the app is libwsm2.so itself, and the only code that touches
// Java is this file. It exports the same JNI symbols our Java wrapper in
// app/wsm-min declares, so the Java side does not change.
//
// The WSM_* interface (wsm.h) was recovered from libwsm2.so and Samsung's
// bridge; see the notes in wsm.h and SAMSUNG-BLOB.md. Behaviour matches Samsung's bridge, including
// its buffer-length checks and return values.
//
// Built only when requested: WSM_JNI=open app/build-app.sh (needs the NDK).

#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <android/log.h>
#include <stdint.h>

#define TAG "WatchBridgeWSM"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

#include "wsm.h"     // interface of Samsung's libwsm2.so (recovered; see the notes there)

// Strings passed to the *_init functions are not released, exactly as in
// Samsung's bridge: the engine may keep the pointers for the session's lifetime.
static const char *utf(JNIEnv *env, jstring s) { return s ? (*env)->GetStringUTFChars(env, s, NULL) : NULL; }

// Minimum buffer sizes Samsung's bridge enforces (protocol version 1 / 2).
static int challenge_ok(int len, int v1, int v2) { return WSM_get_current_protocol_version() == 1 ? len >= v1 : len >= v2; }

// ---- CommonNative ----------------------------------------------------------
JNIEXPORT jint JNICALL Java_com_sec_android_WSM_CommonNative_setProtocolVersion(JNIEnv *env, jobject self, jint v) {
    return WSM_set_protocol_version((unsigned int) v);
}
JNIEXPORT jint JNICALL Java_com_sec_android_WSM_CommonNative_getCurrentProtocolVersion(JNIEnv *env, jobject self) {
    return WSM_get_current_protocol_version();
}
JNIEXPORT jboolean JNICALL Java_com_sec_android_WSM_CommonNative_isDaemonReachable(JNIEnv *env, jobject self) {
    return is_WSM_connected() & 1;
}

// ---- Shared by ClientNative and ServerNative ------------------------------
static jint confirm_message(JNIEnv *env, jlong id, jobject sb) {
    jclass cls = (*env)->GetObjectClass(env, sb);
    jmethodID append = (*env)->GetMethodID(env, cls, "append", "(Ljava/lang/String;)Ljava/lang/StringBuilder;");
    char code[7] = {0};
    jint rc = WSM_generateConfirmMessage((long) id, code);
    jstring s = (*env)->NewStringUTF(env, code);
    (*env)->CallObjectMethod(env, sb, append, s);
    return rc;
}

static jint esap_key(JNIEnv *env, jlong id, jbyteArray out) {
    jsize len = (*env)->GetArrayLength(env, out);
    jbyte *b = (*env)->GetByteArrayElements(env, out, NULL);
    uint8_t *key = WSM_getESAPKey((long) id);
    if (!key) { (*env)->ReleaseByteArrayElements(env, out, b, JNI_ABORT); return 0; }
    memcpy(b, key, (size_t) len);          // Samsung copies the caller's array length (96 bytes)
    free(key);
    (*env)->ReleaseByteArrayElements(env, out, b, 0);
    return 1;
}

// ---- ClientNative ----------------------------------------------------------
JNIEXPORT jlong JNICALL Java_com_sec_android_WSM_ClientNative_init__Ljava_lang_String_2Ljava_lang_String_2(
        JNIEnv *env, jobject self, jstring server_id, jstring client_id) {
    const char *s = utf(env, server_id), *c = utf(env, client_id);
    return WSM_Client_init(s, c, NULL);
}

JNIEXPORT jlong JNICALL Java_com_sec_android_WSM_ClientNative_init__Ljava_lang_String_2Ljava_lang_String_2_3B(
        JNIEnv *env, jobject self, jstring server_id, jstring client_id, jbyteArray esap) {
    const char *s = utf(env, server_id), *c = utf(env, client_id);
    if (!esap) return WSM_Client_init(s, c, NULL);
    jbyte *k = (*env)->GetByteArrayElements(env, esap, NULL);
    jlong id = WSM_Client_init(s, c, (const uint8_t *) k);
    (*env)->ReleaseByteArrayElements(env, esap, k, JNI_ABORT);
    return id;
}

JNIEXPORT jint JNICALL Java_com_sec_android_WSM_ClientNative_destroy(JNIEnv *env, jobject self, jlong id) {
    return WSM_destroy((long) id);
}

JNIEXPORT jint JNICALL Java_com_sec_android_WSM_ClientNative_generateCommitment(JNIEnv *env, jobject self, jlong id, jbyteArray out) {
    jbyte *b = (*env)->GetByteArrayElements(env, out, NULL);
    jint rc = WSM_Client_generateCommitment((long) id, (uint8_t *) b);
    (*env)->ReleaseByteArrayElements(env, out, b, 0);
    return rc;
}

JNIEXPORT jint JNICALL Java_com_sec_android_WSM_ClientNative_checkAndGenerateServerChallenge(
        JNIEnv *env, jobject self, jlong id, jbyteArray in, jbyteArray out) {
    if (!challenge_ok((*env)->GetArrayLength(env, in), 70, 136)) { LOGE("server challenge input too short"); return 0; }
    jbyte *i = (*env)->GetByteArrayElements(env, in, NULL);
    if (!challenge_ok((*env)->GetArrayLength(env, out), 102, 200)) {
        (*env)->ReleaseByteArrayElements(env, in, i, JNI_ABORT);
        LOGE("server challenge output too short"); return 0;
    }
    jbyte *o = (*env)->GetByteArrayElements(env, out, NULL);
    jint rc = WSM_Client_checkAndGenerateServerChallenge((long) id, (const uint8_t *) i, (uint8_t *) o);
    (*env)->ReleaseByteArrayElements(env, in, i, 0);
    (*env)->ReleaseByteArrayElements(env, out, o, 0);
    return rc;
}

JNIEXPORT jint JNICALL Java_com_sec_android_WSM_ClientNative_checkClientResponse(JNIEnv *env, jobject self, jlong id, jbyteArray in) {
    jbyte *i = (*env)->GetByteArrayElements(env, in, NULL);
    jint rc = WSM_Client_checkClientResponse((long) id, (const uint8_t *) i);
    (*env)->ReleaseByteArrayElements(env, in, i, JNI_ABORT);
    return rc;
}

JNIEXPORT jint JNICALL Java_com_sec_android_WSM_ClientNative_generateConfirmMessage(JNIEnv *env, jobject self, jlong id, jobject sb) {
    return confirm_message(env, id, sb);
}

JNIEXPORT jint JNICALL Java_com_sec_android_WSM_ClientNative_getESAPKey(JNIEnv *env, jobject self, jlong id, jbyteArray out) {
    return esap_key(env, id, out);
}

// Returns 2 instead of 1 when the engine reports that the stored key was updated.
JNIEXPORT jint JNICALL Java_com_sec_android_WSM_ClientNative_recheckAndGenerateServerChallenge(
        JNIEnv *env, jobject self, jlong id, jbyteArray in, jbyteArray out) {
    jbyte *i = (*env)->GetByteArrayElements(env, in, NULL);
    jbyte *o = (*env)->GetByteArrayElements(env, out, NULL);
    int updated = 0;
    jint rc = WSM_Reauth_Client_checkAndGenerateServerChallenge((long) id, (const uint8_t *) i, (uint8_t *) o, &updated);
    (*env)->ReleaseByteArrayElements(env, in, i, 0);
    (*env)->ReleaseByteArrayElements(env, out, o, 0);
    return (rc >= 1 && updated == 1) ? 2 : rc;
}

JNIEXPORT jint JNICALL Java_com_sec_android_WSM_ClientNative_recheckClientResponse(JNIEnv *env, jobject self, jlong id, jbyteArray in) {
    jbyte *i = (*env)->GetByteArrayElements(env, in, NULL);
    jint rc = WSM_Reauth_Client_checkClientResponse((long) id, (const uint8_t *) i);
    (*env)->ReleaseByteArrayElements(env, in, i, JNI_ABORT);
    return rc;
}

// ---- ServerNative ----------------------------------------------------------
JNIEXPORT jlong JNICALL Java_com_sec_android_WSM_ServerNative_init__Ljava_lang_String_2Ljava_lang_String_2(
        JNIEnv *env, jobject self, jstring server_id, jstring client_id) {
    const char *s = utf(env, server_id), *c = utf(env, client_id);
    return WSM_Server_init(s, c, NULL);
}

JNIEXPORT jint JNICALL Java_com_sec_android_WSM_ServerNative_destroy(JNIEnv *env, jobject self, jlong id) {
    return WSM_destroy((long) id);
}

JNIEXPORT jint JNICALL Java_com_sec_android_WSM_ServerNative_generateClientChallenge(JNIEnv *env, jobject self, jlong id, jbyteArray buf) {
    if (!challenge_ok((*env)->GetArrayLength(env, buf), 70, 136)) { LOGE("client challenge buffer too short"); return 0; }
    jbyte *b = (*env)->GetByteArrayElements(env, buf, NULL);
    jint rc = WSM_Server_generateClientChallenge((long) id, (uint8_t *) b);
    (*env)->ReleaseByteArrayElements(env, buf, b, 0);
    return rc;
}

JNIEXPORT jint JNICALL Java_com_sec_android_WSM_ServerNative_checkAndGenerateClientResponse(
        JNIEnv *env, jobject self, jlong id, jbyteArray in, jbyteArray out) {
    jbyte *i = (*env)->GetByteArrayElements(env, in, NULL);
    jbyte *o = (*env)->GetByteArrayElements(env, out, NULL);
    jint rc = WSM_Server_checkAndGenerateClientResponse((long) id, (const uint8_t *) i, (uint8_t *) o);
    (*env)->ReleaseByteArrayElements(env, in, i, 0);
    (*env)->ReleaseByteArrayElements(env, out, o, 0);
    return rc;
}

JNIEXPORT jint JNICALL Java_com_sec_android_WSM_ServerNative_generateConfirmMessage(JNIEnv *env, jobject self, jlong id, jobject sb) {
    return confirm_message(env, id, sb);
}

JNIEXPORT jint JNICALL Java_com_sec_android_WSM_ServerNative_getESAPKey(JNIEnv *env, jobject self, jlong id, jbyteArray out) {
    return esap_key(env, id, out);
}

// ---- AppCipherNative -------------------------------------------------------
JNIEXPORT jlong JNICALL Java_com_sec_android_WSM_AppCipherNative_createAppKey(
        JNIEnv *env, jobject self, jlong wsm_id, jint provider_id, jintArray consumer_ids, jint count) {
    jint *ids = (*env)->GetIntArrayElements(env, consumer_ids, NULL);
    jlong key = WSM_createAppKey((long) wsm_id, (long) provider_id, (int32_t *) ids, (long) count);
    (*env)->ReleaseIntArrayElements(env, consumer_ids, ids, 0);
    return key;
}

JNIEXPORT jlong JNICALL Java_com_sec_android_WSM_AppCipherNative_encrypt(
        JNIEnv *env, jobject self, jlong app_id, jbyteArray buf, jlong off, jlong len) {
    jbyte *b = (*env)->GetByteArrayElements(env, buf, NULL);
    jlong rc = WSM_encrypt2((long) app_id, (uint8_t *) b, (long) off, (long) len);
    (*env)->ReleaseByteArrayElements(env, buf, b, 0);
    return rc;
}

JNIEXPORT jlong JNICALL Java_com_sec_android_WSM_AppCipherNative_decrypt(
        JNIEnv *env, jobject self, jlong app_id, jbyteArray buf, jlong off, jlong len) {
    jbyte *b = (*env)->GetByteArrayElements(env, buf, NULL);
    jlong rc = WSM_decrypt2((long) app_id, (uint8_t *) b, (long) off, (long) len);
    (*env)->ReleaseByteArrayElements(env, buf, b, 0);
    return rc;
}

JNIEXPORT jint JNICALL Java_com_sec_android_WSM_AppCipherNative_destroyAppKey(JNIEnv *env, jobject self, jlong app_id) {
    return WSM_destroyAppKey((long) app_id);
}
