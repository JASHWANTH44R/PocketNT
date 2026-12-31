/* Thin ABI-safe JNI bridge forwarding Java VncClient calls into Rust libkalibox_vnc.a. */
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>

typedef struct VncHandle VncHandle;

typedef struct VncCallbacks {
    void *ctx;
    void (*on_connected)(void *ctx, int w, int h, const char *name);
    void (*on_fb_updated)(void *ctx);
    void (*on_clipboard)(void *ctx, const char *text);
    void (*on_auth_required)(void *ctx);
    void (*on_disconnected)(void *ctx, const char *reason);
    void (*on_thread_exit)(void *ctx);
} VncCallbacks;

extern VncHandle *vnc_create(const char *host, int port, VncCallbacks cb);
extern int vnc_start(VncHandle *h);
extern void vnc_stop(VncHandle *h);
extern void vnc_destroy(VncHandle *h);
extern void vnc_dimensions(VncHandle *h, int *out_w, int *out_h);
extern int vnc_copy_pixels(VncHandle *h, int *dst, int dst_len);
extern void vnc_send_pointer(VncHandle *h, int x, int y, int mask);
extern void vnc_send_key(VncHandle *h, int keysym, int down);
extern void vnc_send_clipboard(VncHandle *h, const char *text);

typedef struct JniVncBridge {
    JavaVM *vm;
    jobject target;
    jmethodID m_connected;
    jmethodID m_updated;
    jmethodID m_clipboard;
    jmethodID m_auth;
    jmethodID m_disconnected;
    VncHandle *handle;
} JniVncBridge;

static JNIEnv *attach_env(JavaVM *vm) {
    JNIEnv *env = NULL;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) == JNI_OK) return env;
    if ((*vm)->AttachCurrentThread(vm, &env, NULL) != JNI_OK) return NULL;
    return env;
}

static void clear_exc(JNIEnv *env) {
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
}

static void on_connected_cb(void *ctx, int w, int h, const char *name) {
    JniVncBridge *b = (JniVncBridge *)ctx;
    JNIEnv *env = attach_env(b->vm);
    if (!env) return;
    jstring jname = (*env)->NewStringUTF(env, name ? name : "Kali Desktop");
    (*env)->CallVoidMethod(env, b->target, b->m_connected, (jint)w, (jint)h, jname);
    clear_exc(env);
    if (jname) (*env)->DeleteLocalRef(env, jname);
}

static void on_updated_cb(void *ctx) {
    JniVncBridge *b = (JniVncBridge *)ctx;
    JNIEnv *env = attach_env(b->vm);
    if (!env) return;
    (*env)->CallVoidMethod(env, b->target, b->m_updated);
    clear_exc(env);
}

static void on_clipboard_cb(void *ctx, const char *text) {
    JniVncBridge *b = (JniVncBridge *)ctx;
    JNIEnv *env = attach_env(b->vm);
    if (!env) return;
    jstring jtxt = (*env)->NewStringUTF(env, text ? text : "");
    (*env)->CallVoidMethod(env, b->target, b->m_clipboard, jtxt);
    clear_exc(env);
    if (jtxt) (*env)->DeleteLocalRef(env, jtxt);
}

static void on_auth_cb(void *ctx) {
    JniVncBridge *b = (JniVncBridge *)ctx;
    JNIEnv *env = attach_env(b->vm);
    if (!env) return;
    (*env)->CallVoidMethod(env, b->target, b->m_auth);
    clear_exc(env);
}

static void on_disconnected_cb(void *ctx, const char *reason) {
    JniVncBridge *b = (JniVncBridge *)ctx;
    JNIEnv *env = attach_env(b->vm);
    if (!env) return;
    jstring jmsg = (*env)->NewStringUTF(env, reason ? reason : "closed");
    (*env)->CallVoidMethod(env, b->target, b->m_disconnected, jmsg);
    clear_exc(env);
    if (jmsg) (*env)->DeleteLocalRef(env, jmsg);
}

static void on_thread_exit_cb(void *ctx) {
    JniVncBridge *b = (JniVncBridge *)ctx;
    (*b->vm)->DetachCurrentThread(b->vm);
}

JNIEXPORT jlong JNICALL
Java_io_github_jashwanth44r_kalibox_VncClient_nativeCreate(
        JNIEnv *env, jobject thiz, jstring jhost, jint port) {
    if (!jhost) return 0;
    JavaVM *vm = NULL;
    if ((*env)->GetJavaVM(env, &vm) != JNI_OK) return 0;

    jclass cls = (*env)->GetObjectClass(env, thiz);
    JniVncBridge *b = (JniVncBridge *)calloc(1, sizeof(JniVncBridge));
    if (!b) return 0;

    b->vm = vm;
    b->target = (*env)->NewGlobalRef(env, thiz);
    b->m_connected = (*env)->GetMethodID(env, cls, "dispatchConnected", "(IILjava/lang/String;)V");
    b->m_updated = (*env)->GetMethodID(env, cls, "dispatchUpdated", "()V");
    b->m_clipboard = (*env)->GetMethodID(env, cls, "dispatchClipboard", "(Ljava/lang/String;)V");
    b->m_auth = (*env)->GetMethodID(env, cls, "dispatchAuthRequired", "()V");
    b->m_disconnected = (*env)->GetMethodID(env, cls, "dispatchDisconnected", "(Ljava/lang/String;)V");
    (*env)->DeleteLocalRef(env, cls);

    if (!b->target || !b->m_connected || !b->m_updated || !b->m_clipboard
            || !b->m_auth || !b->m_disconnected) {
        if (b->target) (*env)->DeleteGlobalRef(env, b->target);
        free(b);
        return 0;
    }

    const char *host = (*env)->GetStringUTFChars(env, jhost, NULL);
    VncCallbacks cb = {
        .ctx = b,
        .on_connected = on_connected_cb,
        .on_fb_updated = on_updated_cb,
        .on_clipboard = on_clipboard_cb,
        .on_auth_required = on_auth_cb,
        .on_disconnected = on_disconnected_cb,
        .on_thread_exit = on_thread_exit_cb,
    };
    b->handle = vnc_create(host, (int)port, cb);
    (*env)->ReleaseStringUTFChars(env, jhost, host);
    if (!b->handle) {
        (*env)->DeleteGlobalRef(env, b->target);
        free(b);
        return 0;
    }
    return (jlong)(uintptr_t)b;
}

JNIEXPORT jint JNICALL
Java_io_github_jashwanth44r_kalibox_VncClient_nativeStart(JNIEnv *env, jclass cls, jlong ptr) {
    (void)env; (void)cls;
    JniVncBridge *b = (JniVncBridge *)(uintptr_t)ptr;
    return b ? (jint)vnc_start(b->handle) : -1;
}

JNIEXPORT void JNICALL
Java_io_github_jashwanth44r_kalibox_VncClient_nativeStop(JNIEnv *env, jclass cls, jlong ptr) {
    (void)env; (void)cls;
    JniVncBridge *b = (JniVncBridge *)(uintptr_t)ptr;
    if (b) vnc_stop(b->handle);
}

JNIEXPORT void JNICALL
Java_io_github_jashwanth44r_kalibox_VncClient_nativeDestroy(JNIEnv *env, jclass cls, jlong ptr) {
    (void)cls;
    JniVncBridge *b = (JniVncBridge *)(uintptr_t)ptr;
    if (!b) return;
    /* Joins the Rust worker thread before dropping the Java GlobalRef. */
    vnc_destroy(b->handle);
    if (b->target) (*env)->DeleteGlobalRef(env, b->target);
    free(b);
}

JNIEXPORT void JNICALL
Java_io_github_jashwanth44r_kalibox_VncClient_nativeDimensions(
        JNIEnv *env, jclass cls, jlong ptr, jintArray out) {
    (void)cls;
    JniVncBridge *b = (JniVncBridge *)(uintptr_t)ptr;
    if (!b || !out) return;
    jint wh[2] = {0, 0};
    vnc_dimensions(b->handle, &wh[0], &wh[1]);
    (*env)->SetIntArrayRegion(env, out, 0, 2, wh);
}

JNIEXPORT jint JNICALL
Java_io_github_jashwanth44r_kalibox_VncClient_nativeCopyPixels(
        JNIEnv *env, jclass cls, jlong ptr, jintArray dst) {
    (void)cls;
    JniVncBridge *b = (JniVncBridge *)(uintptr_t)ptr;
    if (!b || !dst) return 0;
    jsize len = (*env)->GetArrayLength(env, dst);
    jint *elems = (*env)->GetPrimitiveArrayCritical(env, dst, NULL);
    if (!elems) return 0;
    int copied = vnc_copy_pixels(b->handle, (int *)elems, (int)len);
    (*env)->ReleasePrimitiveArrayCritical(env, dst, elems, 0);
    return (jint)copied;
}

JNIEXPORT void JNICALL
Java_io_github_jashwanth44r_kalibox_VncClient_nativeSendPointer(
        JNIEnv *env, jclass cls, jlong ptr, jint x, jint y, jint mask) {
    (void)env; (void)cls;
    JniVncBridge *b = (JniVncBridge *)(uintptr_t)ptr;
    if (b) vnc_send_pointer(b->handle, (int)x, (int)y, (int)mask);
}

JNIEXPORT void JNICALL
Java_io_github_jashwanth44r_kalibox_VncClient_nativeSendKey(
        JNIEnv *env, jclass cls, jlong ptr, jint keysym, jboolean down) {
    (void)env; (void)cls;
    JniVncBridge *b = (JniVncBridge *)(uintptr_t)ptr;
    if (b) vnc_send_key(b->handle, (int)keysym, down ? 1 : 0);
}

JNIEXPORT void JNICALL
Java_io_github_jashwanth44r_kalibox_VncClient_nativeSendClipboard(
        JNIEnv *env, jclass cls, jlong ptr, jstring jtext) {
    (void)cls;
    JniVncBridge *b = (JniVncBridge *)(uintptr_t)ptr;
    if (!b || !jtext) return;
    const char *txt = (*env)->GetStringUTFChars(env, jtext, NULL);
    if (txt) {
        vnc_send_clipboard(b->handle, txt);
        (*env)->ReleaseStringUTFChars(env, jtext, txt);
    }
}
