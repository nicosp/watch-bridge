# Watch Bridge's WSM wrapper classes

These classes are Watch Bridge's own code. They sit in Samsung's package,
`com.sec.android.WSM`, and use Samsung's class and method names only because
Samsung's native library (`libwsm2.so`, which the user adds) binds to those
names through JNI. The method bodies are written for Watch Bridge and are
deliberately minimal: only the handshake, confirm and cipher calls that
`WsmBlobCrypto` needs. No Samsung code is copied here.
