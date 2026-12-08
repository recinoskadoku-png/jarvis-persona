package com.jarvis.personal

/**
 * Thin JNI entry point for the bundled llama.cpp runtime.
 *
 * This bootstrap only reports runtime capabilities. Model loading and token
 * generation are deliberately added in the next implementation stage.
 */
object NativeLlamaBridge {
    init {
        System.loadLibrary("jarvis_llama")
    }

    external fun nativeRuntimeInfo(): String
}
