#include <jni.h>
#include <cstdint>
#include <string>
#include <vector>
#include "whisper.h"

namespace {
void discard_log(ggml_log_level, const char *, void *) {}
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_sudhansh6_lumo_SpeechNative_open(JNIEnv *env, jobject, jstring path) {
    whisper_log_set(discard_log, nullptr);
    const char *utf = env->GetStringUTFChars(path, nullptr);
    if (!utf) return 0;
    auto config = whisper_context_default_params();
    config.use_gpu = false;
    auto *ctx = whisper_init_from_file_with_params(utf, config);
    env->ReleaseStringUTFChars(path, utf);
    return reinterpret_cast<jlong>(ctx);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_sudhansh6_lumo_SpeechNative_decode(JNIEnv *env, jobject, jlong handle, jfloatArray pcm,
                                            jint count, jboolean partial, jbyteArray prompt, jstring preferred) {
    if (!handle || count < 0 || count > 29 * 16000 || count > env->GetArrayLength(pcm)) return nullptr;
    // Upstream skips inputs under 100 ms. Keep live windows short; file tails get more context.
    const int minimum = partial ? 1600 : 16000;
    const int samples = count < minimum ? minimum : count;
    std::vector<float> audio(samples, 0.f);
    env->GetFloatArrayRegion(pcm, 0, count, audio.data());
    const auto prompt_size = env->GetArrayLength(prompt);
    std::string hints(prompt_size, '\0');
    env->GetByteArrayRegion(prompt, 0, prompt_size, reinterpret_cast<jbyte *>(hints.data()));
    if (env->ExceptionCheck()) return nullptr;
    auto config = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    config.n_threads = 4;
    config.language = "auto";
    config.translate = false;
    auto *ctx = reinterpret_cast<whisper_context *>(handle);
    const char *raw_preferred = env->GetStringUTFChars(preferred, nullptr);
    if (!raw_preferred) return nullptr;
    const std::string preferences(raw_preferred);
    env->ReleaseStringUTFChars(preferred, raw_preferred);
    std::string selected;
    if ((!preferences.empty() || !hints.empty()) &&
        whisper_pcm_to_mel(ctx, audio.data(), samples, config.n_threads) == 0) {
        std::vector<float> probabilities(whisper_lang_max_id() + 1);
        const int automatic = whisper_lang_auto_detect(ctx, 0, config.n_threads, probabilities.data());
        int biased = -1;
        for (std::size_t start = 0; start < preferences.size();) {
            const auto end = preferences.find(',', start);
            const auto code = preferences.substr(start, end == std::string::npos ? end : end - start);
            const auto id = whisper_lang_id(code.c_str());
            if (id >= 0 && (biased < 0 || probabilities[id] > probabilities[biased])) biased = id;
            if (end == std::string::npos) break;
            start = end + 1;
        }
        // Break ambiguous ties only: a preferred language must be near the unconstrained winner.
        if (automatic >= 0) {
            const bool close = biased >= 0 && probabilities[biased] >= 0.7f * probabilities[automatic];
            selected = whisper_lang_str(close ? biased : automatic);
            config.language = selected.c_str();
        }
    }
    config.no_context = true;
    config.no_timestamps = true;
    config.print_progress = false;
    config.print_realtime = false;
    config.print_timestamps = false;
    config.greedy.best_of = 1;
    std::string hint;
    if (!selected.empty()) {
        const std::string prefix = selected + '\t';
        for (std::size_t start = 0; start < hints.size();) {
            const auto end = hints.find('\n', start);
            if (hints.compare(start, prefix.size(), prefix) == 0) {
                const auto first = start + prefix.size();
                hint = hints.substr(first, end == std::string::npos ? end : end - first);
                break;
            }
            if (end == std::string::npos) break;
            start = end + 1;
        }
    }
    config.initial_prompt = hint.empty() ? nullptr : hint.c_str();
    if (partial) {
        config.single_segment = true;
        config.audio_ctx = ((samples + 319) / 320) + 24;
        config.temperature_inc = 0; // Do not re-decode each partial at multiple temperatures.
        config.max_tokens = 2 + (samples * 6 + 15999) / 16000;
    }
    if (whisper_full(ctx, config, audio.data(), samples) != 0) return nullptr;
    const int language_id = whisper_full_lang_id(ctx);
    const char *language = language_id >= 0 ? whisper_lang_str(language_id) : nullptr;
    std::string text = language ? language : "";
    text += '\n';
    for (int i = 0; i < whisper_full_n_segments(ctx); ++i) text += whisper_full_get_segment_text(ctx, i);
    // Use ordinary UTF-8 instead of JNI's modified UTF-8 for transcript text.
    auto output = env->NewByteArray(static_cast<jsize>(text.size()));
    if (output && !text.empty()) {
        env->SetByteArrayRegion(output, 0, static_cast<jsize>(text.size()), reinterpret_cast<const jbyte *>(text.data()));
    }
    return output;
}

extern "C" JNIEXPORT void JNICALL
Java_com_sudhansh6_lumo_SpeechNative_free(JNIEnv *, jobject, jlong handle) {
    if (handle) whisper_free(reinterpret_cast<whisper_context *>(handle));
}
