/* JNI bridge connecting Java TerminalBuffer to the C++20 TermEngine. */
#include <jni.h>
#include <cstdint>
#include <vector>

#include "kalibox_term.hpp"

using kalibox::TermEngine;

static TermEngine* asEngine(jlong ptr) {
    return reinterpret_cast<TermEngine*>(static_cast<uintptr_t>(ptr));
}

extern "C" {

JNIEXPORT jlong JNICALL
Java_io_github_jashwanth44r_kalibox_TerminalBuffer_nativeCreate(
        JNIEnv*, jclass, jint rows, jint cols, jint maxScrollback) {
    auto* eng = new TermEngine(static_cast<int>(rows), static_cast<int>(cols),
                               static_cast<int>(maxScrollback));
    return static_cast<jlong>(reinterpret_cast<uintptr_t>(eng));
}

JNIEXPORT void JNICALL
Java_io_github_jashwanth44r_kalibox_TerminalBuffer_nativeDestroy(
        JNIEnv*, jclass, jlong ptr) {
    delete asEngine(ptr);
}

JNIEXPORT jint JNICALL
Java_io_github_jashwanth44r_kalibox_TerminalBuffer_nativeRows(JNIEnv*, jclass, jlong ptr) {
    auto* e = asEngine(ptr);
    return e ? static_cast<jint>(e->rows()) : 0;
}

JNIEXPORT jint JNICALL
Java_io_github_jashwanth44r_kalibox_TerminalBuffer_nativeCols(JNIEnv*, jclass, jlong ptr) {
    auto* e = asEngine(ptr);
    return e ? static_cast<jint>(e->cols()) : 0;
}

JNIEXPORT jint JNICALL
Java_io_github_jashwanth44r_kalibox_TerminalBuffer_nativeCursorRow(JNIEnv*, jclass, jlong ptr) {
    auto* e = asEngine(ptr);
    return e ? static_cast<jint>(e->cursorRow()) : 0;
}

JNIEXPORT jint JNICALL
Java_io_github_jashwanth44r_kalibox_TerminalBuffer_nativeCursorCol(JNIEnv*, jclass, jlong ptr) {
    auto* e = asEngine(ptr);
    return e ? static_cast<jint>(e->cursorCol()) : 0;
}

JNIEXPORT jboolean JNICALL
Java_io_github_jashwanth44r_kalibox_TerminalBuffer_nativeCursorVisible(JNIEnv*, jclass, jlong ptr) {
    auto* e = asEngine(ptr);
    return e && e->cursorVisible() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_io_github_jashwanth44r_kalibox_TerminalBuffer_nativeAppCursorKeys(JNIEnv*, jclass, jlong ptr) {
    auto* e = asEngine(ptr);
    return e && e->appCursorKeys() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_io_github_jashwanth44r_kalibox_TerminalBuffer_nativeBracketedPaste(JNIEnv*, jclass, jlong ptr) {
    auto* e = asEngine(ptr);
    return e && e->bracketedPaste() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_io_github_jashwanth44r_kalibox_TerminalBuffer_nativeScrollbackSize(JNIEnv*, jclass, jlong ptr) {
    auto* e = asEngine(ptr);
    return e ? static_cast<jint>(e->scrollbackSize()) : 0;
}

static jstring utf8ToJstring(JNIEnv* env, const std::string& s) {
    std::vector<jchar> out;
    out.reserve(s.size());
    size_t i = 0;
    while (i < s.size()) {
        uint8_t b = static_cast<uint8_t>(s[i]);
        uint32_t cp = 0xFFFDu;
        size_t adv = 1;
        if (b < 0x80u) {
            cp = b;
        } else if ((b & 0xE0u) == 0xC0u && i + 1 < s.size()) {
            cp = ((b & 0x1Fu) << 6) | (static_cast<uint8_t>(s[i + 1]) & 0x3Fu);
            adv = 2;
        } else if ((b & 0xF0u) == 0xE0u && i + 2 < s.size()) {
            cp = ((b & 0x0Fu) << 12) | ((static_cast<uint8_t>(s[i + 1]) & 0x3Fu) << 6)
                 | (static_cast<uint8_t>(s[i + 2]) & 0x3Fu);
            adv = 3;
        } else if ((b & 0xF8u) == 0xF0u && i + 3 < s.size()) {
            cp = ((b & 0x07u) << 18) | ((static_cast<uint8_t>(s[i + 1]) & 0x3Fu) << 12)
                 | ((static_cast<uint8_t>(s[i + 2]) & 0x3Fu) << 6)
                 | (static_cast<uint8_t>(s[i + 3]) & 0x3Fu);
            adv = 4;
        }
        i += adv;
        if (cp <= 0xFFFFu) {
            out.push_back(static_cast<jchar>(cp));
        } else if (cp <= 0x10FFFFu) {
            cp -= 0x10000u;
            out.push_back(static_cast<jchar>(0xD800u + (cp >> 10)));
            out.push_back(static_cast<jchar>(0xDC00u + (cp & 0x3FFu)));
        }
    }
    return env->NewString(out.data(), static_cast<jsize>(out.size()));
}

JNIEXPORT jstring JNICALL
Java_io_github_jashwanth44r_kalibox_TerminalBuffer_nativeTitle(JNIEnv* env, jclass, jlong ptr) {
    auto* e = asEngine(ptr);
    return utf8ToJstring(env, e ? e->title() : "Kali");
}

JNIEXPORT void JNICALL
Java_io_github_jashwanth44r_kalibox_TerminalBuffer_nativeResize(
        JNIEnv*, jclass, jlong ptr, jint rows, jint cols) {
    if (auto* e = asEngine(ptr)) e->resize(rows, cols);
}

JNIEXPORT void JNICALL
Java_io_github_jashwanth44r_kalibox_TerminalBuffer_nativeReset(JNIEnv*, jclass, jlong ptr) {
    if (auto* e = asEngine(ptr)) e->reset();
}

JNIEXPORT void JNICALL
Java_io_github_jashwanth44r_kalibox_TerminalBuffer_nativeClearKeepCursor(JNIEnv*, jclass, jlong ptr) {
    if (auto* e = asEngine(ptr)) e->clearScreenKeepCursor();
}

JNIEXPORT void JNICALL
Java_io_github_jashwanth44r_kalibox_TerminalBuffer_nativeAppendBytes(
        JNIEnv* env, jobject thiz, jlong ptr, jbyteArray data, jint offset, jint length) {
    auto* e = asEngine(ptr);
    if (!e || !data || length <= 0 || offset < 0) return;
    jsize total = env->GetArrayLength(data);
    if (offset > total || length > total - offset) return;

    std::vector<uint8_t> tmp(static_cast<size_t>(length));
    env->GetByteArrayRegion(data, offset, length, reinterpret_cast<jbyte*>(tmp.data()));

    // Mutex is released inside appendBytes before invoking any Java callbacks.
    kalibox::TermEvents ev = e->appendBytes(tmp.data(), tmp.size());
    if (ev.replies.empty() && ev.titles.empty()) return;

    jclass cls = env->GetObjectClass(thiz);
    if (!ev.replies.empty()) {
        jmethodID mReply = env->GetMethodID(cls, "dispatchReply", "([B)V");
        if (mReply) {
            for (const auto& r : ev.replies) {
                jbyteArray arr = env->NewByteArray(static_cast<jsize>(r.size()));
                if (!arr) continue;
                env->SetByteArrayRegion(arr, 0, static_cast<jsize>(r.size()),
                                        reinterpret_cast<const jbyte*>(r.data()));
                env->CallVoidMethod(thiz, mReply, arr);
                if (env->ExceptionCheck()) env->ExceptionClear();
                env->DeleteLocalRef(arr);
            }
        }
    }
    if (!ev.titles.empty()) {
        jmethodID mTitle = env->GetMethodID(cls, "dispatchTitle", "(Ljava/lang/String;)V");
        if (mTitle) {
            for (const auto& t : ev.titles) {
                jstring s = utf8ToJstring(env, t);
                if (!s) continue;
                env->CallVoidMethod(thiz, mTitle, s);
                if (env->ExceptionCheck()) env->ExceptionClear();
                env->DeleteLocalRef(s);
            }
        }
    }
    env->DeleteLocalRef(cls);
}

JNIEXPORT jint JNICALL
Java_io_github_jashwanth44r_kalibox_TerminalBuffer_nativeReadLine(
        JNIEnv* env, jclass, jlong ptr, jint scrollOffset, jint screenRow,
        jcharArray outCh, jintArray outFg, jintArray outBg, jbyteArray outAttr) {
    auto* e = asEngine(ptr);
    if (!e || !outCh || !outFg || !outBg || !outAttr) return 0;

    jsize maxCols = env->GetArrayLength(outCh);
    maxCols = std::min(maxCols, env->GetArrayLength(outFg));
    maxCols = std::min(maxCols, env->GetArrayLength(outBg));
    maxCols = std::min(maxCols, env->GetArrayLength(outAttr));
    if (maxCols <= 0) return 0;

    std::vector<uint16_t> ch(static_cast<size_t>(maxCols));
    std::vector<uint32_t> fg(static_cast<size_t>(maxCols));
    std::vector<uint32_t> bg(static_cast<size_t>(maxCols));
    std::vector<uint8_t> attr(static_cast<size_t>(maxCols));

    int n = e->readLine(scrollOffset, screenRow, ch.data(), fg.data(), bg.data(), attr.data(), maxCols);
    if (n <= 0) return 0;

    env->SetCharArrayRegion(outCh, 0, n, reinterpret_cast<const jchar*>(ch.data()));
    env->SetIntArrayRegion(outFg, 0, n, reinterpret_cast<const jint*>(fg.data()));
    env->SetIntArrayRegion(outBg, 0, n, reinterpret_cast<const jint*>(bg.data()));
    env->SetByteArrayRegion(outAttr, 0, n, reinterpret_cast<const jbyte*>(attr.data()));
    return static_cast<jint>(n);
}

JNIEXPORT jstring JNICALL
Java_io_github_jashwanth44r_kalibox_TerminalBuffer_nativeVisibleText(JNIEnv* env, jclass, jlong ptr) {
    auto* e = asEngine(ptr);
    return utf8ToJstring(env, e ? e->visibleText() : "");
}

JNIEXPORT jstring JNICALL
Java_io_github_jashwanth44r_kalibox_TerminalBuffer_nativeAllText(JNIEnv* env, jclass, jlong ptr) {
    auto* e = asEngine(ptr);
    return utf8ToJstring(env, e ? e->allText() : "");
}

} // extern "C"
