#include <jni.h>
#include "llama.h"

extern "C"
JNIEXPORT jstring JNICALL
Java_com_jarvis_personal_NativeLlamaBridge_nativeRuntimeInfo(JNIEnv *env, jobject /* thiz */) {
    const char *info = llama_print_system_info();
    return env->NewStringUTF(info != nullptr ? info : "llama.cpp disponible; información no disponible");
}
