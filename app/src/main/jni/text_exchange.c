#include <dlfcn.h>
#include <fcntl.h>
#include <jni.h>

// Bionic exposes renameat2 from API 30. Never fall back to a destructive rename.
JNIEXPORT jboolean JNICALL
Java_org_koitharu_kotatsu_local_files_TextExchange_swap(
        JNIEnv *env, jobject self, jbyteArray first, jbyteArray second) {
    typedef int (*rename_fn)(int, const char *, int, const char *, unsigned);
    rename_fn exchange = (rename_fn)dlsym(RTLD_DEFAULT, "renameat2");
    if (!exchange) return JNI_FALSE;
    // The caller supplies NUL-terminated UTF-8 (JNI modified UTF-8 corrupts supplementary characters).
    jbyte *a = (*env)->GetByteArrayElements(env, first, NULL);
    if (!a) return JNI_FALSE;
    jbyte *b = (*env)->GetByteArrayElements(env, second, NULL);
    const unsigned exchange_flag = 2; // RENAME_EXCHANGE
    int ok = b && exchange(AT_FDCWD, (char *)a, AT_FDCWD, (char *)b, exchange_flag) == 0;
    if (b) (*env)->ReleaseByteArrayElements(env, second, b, JNI_ABORT);
    (*env)->ReleaseByteArrayElements(env, first, a, JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}
