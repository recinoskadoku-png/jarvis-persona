package com.jarvis.personal

/**
 * JNI bridge for the local llama.cpp engine.
 * Native generation is serialized internally and uses a 2048-token context.
 */
object NativeLlamaBridge {
    init {
        System.loadLibrary("jarvis_llama")
    }

    external fun nativeIsModelLoaded(): Boolean
    external fun nativeRuntimeInfo(): String
    external fun nativeLoadModel(modelPath: String): String
    external fun nativeGenerate(prompt: String, maxTokens: Int): String
    external fun nativeUnloadModel()

    fun isModelLoaded(): Boolean = nativeIsModelLoaded()

    fun loadModel(modelPath: String): String? =
        nativeLoadModel(modelPath).takeIf { it.isNotBlank() }

    fun generate(prompt: String, maxTokens: Int = 160): String =
        nativeGenerate(prompt, maxTokens)

    fun unload() = nativeUnloadModel()
}
