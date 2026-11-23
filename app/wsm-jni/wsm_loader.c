// SPDX-License-Identifier: GPL-3.0-or-later
// Loads Samsung's libwsm2.so from a file descriptor, inside Watch Bridge's isolated WSM process
// (app/.../secure/WsmService). That process can't open the app's files; the app opens the library the
// user added and passes the descriptor. Loaded with soname libwsm2.so, so our bridge (libwsm2_jni.so,
// which needs libwsm2.so) resolves to it when it is loaded next. No dependency on libwsm2.so itself.
#include <jni.h>
#include <dlfcn.h>
#include <android/dlext.h>

JNIEXPORT jstring JNICALL Java_com_sec_android_WSM_Loader_loadFromFd(JNIEnv *env, jclass cls, jint fd) {
    (void) cls;
    android_dlextinfo info = { .flags = ANDROID_DLEXT_USE_LIBRARY_FD, .library_fd = fd };
    if (android_dlopen_ext("libwsm2.so", RTLD_NOW, &info) != NULL) return NULL;
    const char *e = dlerror();
    return (*env)->NewStringUTF(env, e != NULL ? e : "android_dlopen_ext failed");
}
