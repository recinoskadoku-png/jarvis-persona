#include <jni.h>
#include "llama.h"

#include <algorithm>
#include <android/log.h>
#include <mutex>
#include <string>
#include <vector>

namespace {
constexpr const char *kLogTag = "JarvisLlama";
#define JARVIS_LOGI(...) __android_log_print(ANDROID_LOG_INFO, kLogTag, __VA_ARGS__)
#define JARVIS_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, kLogTag, __VA_ARGS__)
std::mutex g_mutex;
llama_model * g_model = nullptr;
llama_context * g_context = nullptr;
bool g_backend_initialized = false;
constexpr uint32_t kContextSize = 2048;
constexpr uint32_t kBatchSize = 128;
constexpr uint32_t kMicroBatchSize = 64;

void release_model() {
    if (g_context != nullptr) {
        llama_free(g_context);
        g_context = nullptr;
    }
    if (g_model != nullptr) {
        llama_model_free(g_model);
        g_model = nullptr;
    }
}

std::string token_piece(const llama_vocab * vocab, llama_token token) {
    std::vector<char> buffer(256);
    int32_t size = llama_token_to_piece(vocab, token, buffer.data(),
                                        static_cast<int32_t>(buffer.size()), 0, true);
    if (size < 0) {
        buffer.resize(static_cast<size_t>(-size));
        size = llama_token_to_piece(vocab, token, buffer.data(),
                                    static_cast<int32_t>(buffer.size()), 0, true);
    }
    if (size <= 0) return {};
    return std::string(buffer.data(), static_cast<size_t>(size));
}
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_com_jarvis_personal_NativeLlamaBridge_nativeIsModelLoaded(JNIEnv * /* env */, jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return (g_model != nullptr && g_context != nullptr) ? JNI_TRUE : JNI_FALSE;
}

extern "C"
JNIEXPORT jstring JNICALL
Java_com_jarvis_personal_NativeLlamaBridge_nativeRuntimeInfo(JNIEnv *env, jobject /* thiz */) {
    const char *info = llama_print_system_info();
    return env->NewStringUTF(info != nullptr ? info : "llama.cpp disponible; información no disponible");
}

extern "C"
JNIEXPORT jstring JNICALL
Java_com_jarvis_personal_NativeLlamaBridge_nativeLoadModel(JNIEnv *env, jobject /* thiz */, jstring model_path) {
    if (model_path == nullptr) return env->NewStringUTF("Ruta del modelo vacía.");
    const char *path = env->GetStringUTFChars(model_path, nullptr);
    if (path == nullptr) return env->NewStringUTF("No se pudo leer la ruta del modelo.");

    std::lock_guard<std::mutex> lock(g_mutex);
    release_model();
    if (!g_backend_initialized) {
        llama_backend_init();
        g_backend_initialized = true;
    }

    llama_model_params model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0;
    g_model = llama_model_load_from_file(path, model_params);
    env->ReleaseStringUTFChars(model_path, path);
    if (g_model == nullptr) {
        return env->NewStringUTF("No se pudo cargar el archivo GGUF.");
    }

    llama_context_params context_params = llama_context_default_params();
    context_params.n_ctx = kContextSize;
    context_params.n_batch = kBatchSize;
    context_params.n_ubatch = kMicroBatchSize;
    context_params.n_threads = 4;
    context_params.n_threads_batch = 4;
    g_context = llama_init_from_model(g_model, context_params);
    if (g_context == nullptr) {
        release_model();
        return env->NewStringUTF("No se pudo crear el contexto de inferencia.");
    }
    return env->NewStringUTF("");
}

extern "C"
JNIEXPORT jstring JNICALL
Java_com_jarvis_personal_NativeLlamaBridge_nativeGenerate(JNIEnv *env, jobject /* thiz */,
                                                           jstring user_prompt, jint max_tokens) {
    if (user_prompt == nullptr) return env->NewStringUTF("ERROR: El mensaje está vacío.");
    const char *input = env->GetStringUTFChars(user_prompt, nullptr);
    if (input == nullptr) return env->NewStringUTF("ERROR: No se pudo leer el mensaje.");
    const std::string user_text(input);
    env->ReleaseStringUTFChars(user_prompt, input);

    JARVIS_LOGI("nativeGenerate: solicitud recibida");
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_model == nullptr || g_context == nullptr) {
        return env->NewStringUTF("ERROR: El modelo local todavía no está cargado.");
    }

    const std::string prompt =
        "<|im_start|>system\nEres JARVIS 3.0, un asistente personal útil, claro y respetuoso. "
        "Responde siempre en español, de forma directa. No afirmes haber realizado acciones "
        "en el teléfono; las acciones se validan por los módulos locales de Android.<|im_end|>\n"
        "<|im_start|>user\n" + user_text + "\n/no_think<|im_end|>\n"
        "<|im_start|>assistant\n";

    const llama_vocab *vocab = llama_model_get_vocab(g_model);
    const int32_t needed = -llama_tokenize(vocab, prompt.c_str(),
        static_cast<int32_t>(prompt.size()), nullptr, 0, true, true);
    if (needed <= 0 || needed >= static_cast<int32_t>(kContextSize)) {
        return env->NewStringUTF("ERROR: El mensaje supera el contexto disponible.");
    }
    JARVIS_LOGI("nativeGenerate: prompt tokenizado, %d tokens", needed);
    std::vector<llama_token> tokens(static_cast<size_t>(needed));
    const int32_t token_count = llama_tokenize(vocab, prompt.c_str(),
        static_cast<int32_t>(prompt.size()), tokens.data(), needed, true, true);
    if (token_count < 0) return env->NewStringUTF("ERROR: No se pudo tokenizar el mensaje.");

    JARVIS_LOGI("nativeGenerate: iniciando prefill");
    llama_memory_clear(llama_get_memory(g_context), true);
    llama_batch_ext *batch = llama_batch_ext_init(g_context);
    if (batch == nullptr) return env->NewStringUTF("ERROR: No se pudo preparar el lote de inferencia.");

    bool prompt_ok = true;
    int32_t position = 0;
    while (position < token_count) {
        llama_batch_ext_clear(batch);
        const int32_t count = std::min(static_cast<int32_t>(kBatchSize), token_count - position);
        for (int32_t i = 0; i < count; ++i) {
            const int32_t index = llama_batch_ext_add_token(batch, 0, tokens[position + i]);
            const llama_pos pos = position + i;
            if (index < 0 || !llama_batch_ext_set_pos(batch, index, &pos)) {
                prompt_ok = false;
                break;
            }
            if (position + i == token_count - 1) {
                llama_batch_ext_set_output_logits(batch, index, true);
            }
        }
        if (!prompt_ok || llama_process(g_context, LLAMA_PROCESS_TYPE_DECODE, batch) != 0) {
            prompt_ok = false;
            break;
        }
        position += count;
    }

    if (!prompt_ok) {
        JARVIS_LOGE("nativeGenerate: fallo durante prefill en posicion %d", position);
        llama_batch_ext_free(batch);
        return env->NewStringUTF("ERROR: Falló el procesamiento del mensaje.");
    }

    llama_sampler_chain_params sampler_params = llama_sampler_chain_default_params();
    llama_sampler *sampler = llama_sampler_chain_init(sampler_params);
    if (sampler == nullptr) {
        llama_batch_ext_free(batch);
        return env->NewStringUTF("ERROR: No se pudo iniciar el muestreador.");
    }
    // Qwen3 puede entrar en bucles de repetición con greedy decoding.
    // Usa muestreo recomendado para diálogo rápido sin razonamiento extendido.
    llama_sampler_chain_add(sampler, llama_sampler_init_temp(0.7f));
    llama_sampler_chain_add(sampler, llama_sampler_init_top_k(20));
    llama_sampler_chain_add(sampler, llama_sampler_init_top_p(0.8f, 1));
    llama_sampler_chain_add(sampler, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    JARVIS_LOGI("nativeGenerate: prefill completado, iniciando generación");
    std::string answer;
    const int32_t limit = std::max(1, std::min(static_cast<int32_t>(max_tokens), 128));
    for (int32_t generated = 0; generated < limit; ++generated) {
        const llama_token token = llama_sampler_sample(sampler, g_context, -1);
        if (llama_vocab_is_eog(vocab, token)) break;
        llama_sampler_accept(sampler, token);

        answer += token_piece(vocab, token);
        llama_batch_ext_clear(batch);
        const int32_t index = llama_batch_ext_add_token(batch, 0, token);
        const llama_pos pos = token_count + generated;
        if (index < 0 || !llama_batch_ext_set_pos(batch, index, &pos) ||
            !llama_batch_ext_set_output_logits(batch, index, true) ||
            llama_process(g_context, LLAMA_PROCESS_TYPE_DECODE, batch) != 0) {
            break;
        }
    }

    llama_sampler_free(sampler);
    llama_batch_ext_free(batch);
    JARVIS_LOGI("nativeGenerate: generación finalizada, %zu caracteres", answer.size());
    if (answer.empty()) answer = "No pude generar una respuesta. Inténtalo de nuevo.";
    return env->NewStringUTF(answer.c_str());
}

extern "C"
JNIEXPORT void JNICALL
Java_com_jarvis_personal_NativeLlamaBridge_nativeUnloadModel(JNIEnv * /* env */, jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(g_mutex);
    release_model();
}
