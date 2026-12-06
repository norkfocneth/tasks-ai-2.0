#include <android/log.h>
#include <jni.h>
#include <unistd.h>
#include <algorithm>
#include <array>
#include <atomic>
#include <cstdint>
#include <mutex>
#include <sstream>
#include <string>
#include <string_view>
#include <vector>

#include "chat.h"
#include "common.h"
#include "llama.h"
#include "sampling.h"

#define TAG "TaskAI-Llama"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {
constexpr int kContextSize = 2048;
constexpr int kBatchSize = 256;

constexpr std::array<std::string_view, 6> kStopTokens = {
    "<|im_end|>",
    "<|endoftext|>",
    "<|im_start|>",
    "<|eot_id|>",
    "<end_of_turn>",
    "<start_of_turn>",
};

std::mutex g_mutex;
std::atomic<bool> g_abort{false};
bool g_backend_ready = false;
llama_model * g_model = nullptr;
llama_context * g_context = nullptr;
common_chat_templates_ptr g_chat_templates;
common_sampler * g_sampler = nullptr;
std::vector<llama_token> g_cached_tokens;

void android_log_cb(enum ggml_log_level level, const char * text, void *) {
    if (!text) return;
    int prio = ANDROID_LOG_DEBUG;
    if (level == GGML_LOG_LEVEL_ERROR) prio = ANDROID_LOG_ERROR;
    else if (level == GGML_LOG_LEVEL_WARN) prio = ANDROID_LOG_WARN;
    else if (level == GGML_LOG_LEVEL_INFO) prio = ANDROID_LOG_INFO;
    __android_log_write(prio, TAG, text);
}

std::string jstring_to_utf8(JNIEnv * env, jstring jstr) {
    if (!jstr) return {};
    const jsize len = env->GetStringLength(jstr);
    if (len <= 0) return {};
    const jchar * chars = env->GetStringChars(jstr, nullptr);
    if (!chars) return {};

    std::string out;
    out.reserve(static_cast<size_t>(len) * 2);
    for (jsize i = 0; i < len; ++i) {
        uint32_t cp = chars[i];
        if (cp >= 0xD800 && cp <= 0xDBFF && (i + 1) < len) {
            const uint32_t low = chars[i + 1];
            if (low >= 0xDC00 && low <= 0xDFFF) {
                cp = 0x10000 + (((cp - 0xD800) << 10) | (low - 0xDC00));
                ++i;
            } else {
                cp = 0xFFFD;
            }
        } else if (cp >= 0xDC00 && cp <= 0xDFFF) {
            cp = 0xFFFD;
        }

        if (cp <= 0x7F) {
            out.push_back(static_cast<char>(cp));
        } else if (cp <= 0x7FF) {
            out.push_back(static_cast<char>(0xC0 | ((cp >> 6) & 0x1F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else if (cp <= 0xFFFF) {
            out.push_back(static_cast<char>(0xE0 | ((cp >> 12) & 0x0F)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else {
            out.push_back(static_cast<char>(0xF0 | ((cp >> 18) & 0x07)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 12) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        }
    }
    env->ReleaseStringChars(jstr, chars);
    return out;
}

jstring utf8_to_jstring(JNIEnv * env, const std::string & s) {
    if (s.empty()) {
        const jchar empty = 0;
        return env->NewString(&empty, 0);
    }
    std::vector<jchar> utf16;
    utf16.reserve(s.size());

    const auto * bytes = reinterpret_cast<const unsigned char *>(s.data());
    const size_t n = s.size();
    size_t i = 0;
    while (i < n) {
        const unsigned char c0 = bytes[i];
        uint32_t cp = 0xFFFD;
        size_t adv = 1;

        if (c0 < 0x80) {
            cp = c0;
            adv = 1;
        } else if ((c0 & 0xE0) == 0xC0 && i + 1 < n) {
            const unsigned char c1 = bytes[i + 1];
            if ((c1 & 0xC0) == 0x80) {
                const uint32_t decoded = ((c0 & 0x1Fu) << 6) | (c1 & 0x3Fu);
                if (decoded >= 0x80) {
                    cp = decoded;
                    adv = 2;
                }
            }
        } else if ((c0 & 0xF0) == 0xE0 && i + 2 < n) {
            const unsigned char c1 = bytes[i + 1];
            const unsigned char c2 = bytes[i + 2];
            if ((c1 & 0xC0) == 0x80 && (c2 & 0xC0) == 0x80) {
                const uint32_t decoded = ((c0 & 0x0Fu) << 12) | ((c1 & 0x3Fu) << 6) | (c2 & 0x3Fu);
                if (decoded >= 0x800 && !(decoded >= 0xD800 && decoded <= 0xDFFF)) {
                    cp = decoded;
                    adv = 3;
                }
            }
        } else if ((c0 & 0xF8) == 0xF0 && i + 3 < n) {
            const unsigned char c1 = bytes[i + 1];
            const unsigned char c2 = bytes[i + 2];
            const unsigned char c3 = bytes[i + 3];
            if ((c1 & 0xC0) == 0x80 && (c2 & 0xC0) == 0x80 && (c3 & 0xC0) == 0x80) {
                const uint32_t decoded =
                    ((c0 & 0x07u) << 18) | ((c1 & 0x3Fu) << 12) | ((c2 & 0x3Fu) << 6) | (c3 & 0x3Fu);
                if (decoded >= 0x10000 && decoded <= 0x10FFFF) {
                    cp = decoded;
                    adv = 4;
                }
            }
        }

        if (cp <= 0xFFFF) {
            utf16.push_back(static_cast<jchar>(cp));
        } else {
            const uint32_t adj = cp - 0x10000;
            utf16.push_back(static_cast<jchar>(0xD800 + (adj >> 10)));
            utf16.push_back(static_cast<jchar>(0xDC00 + (adj & 0x3FF)));
        }
        i += adv;
    }

    if (utf16.empty()) {
        const jchar empty = 0;
        return env->NewString(&empty, 0);
    }
    return env->NewString(utf16.data(), static_cast<jsize>(utf16.size()));
}

std::string extract_valid_utf8_prefix(std::string & buf) {
    std::string out;
    size_t i = 0;
    const size_t n = buf.size();
    while (i < n) {
        const unsigned char c0 = static_cast<unsigned char>(buf[i]);
        if (c0 < 0x80) {
            out.push_back(static_cast<char>(c0));
            ++i;
            continue;
        }
        size_t seq_len = 0;
        uint32_t cp = 0;
        uint32_t min_cp = 0;
        if ((c0 & 0xE0) == 0xC0) {
            seq_len = 2;
            cp = c0 & 0x1Fu;
            min_cp = 0x80;
        } else if ((c0 & 0xF0) == 0xE0) {
            seq_len = 3;
            cp = c0 & 0x0Fu;
            min_cp = 0x800;
        } else if ((c0 & 0xF8) == 0xF0) {
            seq_len = 4;
            cp = c0 & 0x07u;
            min_cp = 0x10000;
        } else {
            ++i;
            continue;
        }

        bool incomplete = false;
        bool invalid = false;
        for (size_t k = 1; k < seq_len; ++k) {
            if (i + k >= n) {
                incomplete = true;
                break;
            }
            const unsigned char ck = static_cast<unsigned char>(buf[i + k]);
            if ((ck & 0xC0) != 0x80) {
                invalid = true;
                break;
            }
            cp = (cp << 6) | (ck & 0x3Fu);
        }
        if (incomplete) {
            break;
        }
        if (invalid || cp < min_cp || cp > 0x10FFFF || (cp >= 0xD800 && cp <= 0xDFFF)) {
            ++i;
            continue;
        }
        out.append(buf, i, seq_len);
        i += seq_len;
    }
    buf.erase(0, i);
    return out;
}

size_t find_earliest_stop(const std::string & s) {
    size_t earliest = std::string::npos;
    for (const auto stop : kStopTokens) {
        const size_t pos = s.find(stop);
        if (pos != std::string::npos && (earliest == std::string::npos || pos < earliest)) {
            earliest = pos;
        }
    }
    return earliest;
}

size_t partial_stop_suffix_len(const std::string & s) {
    size_t max_stop_len = 0;
    for (const auto stop : kStopTokens) {
        max_stop_len = std::max(max_stop_len, stop.size());
    }
    const size_t max_check = std::min(s.size(), max_stop_len > 0 ? max_stop_len - 1 : 0);
    for (size_t len = max_check; len >= 1; --len) {
        const std::string_view suf(s.data() + (s.size() - len), len);
        for (const auto stop : kStopTokens) {
            if (len < stop.size() && stop.substr(0, len) == suf) {
                return len;
            }
        }
    }
    return 0;
}

void release_unlocked() {
    g_cached_tokens.clear();
    if (g_sampler) {
        common_sampler_free(g_sampler);
        g_sampler = nullptr;
    }
    g_chat_templates.reset();
    if (g_context) {
        llama_free(g_context);
        g_context = nullptr;
    }
    if (g_model) {
        llama_model_free(g_model);
        g_model = nullptr;
    }
}

std::string build_fallback_chatml(const std::vector<common_chat_msg> & msgs, bool add_gen_prompt) {
    std::ostringstream oss;
    for (const auto & m : msgs) {
        oss << "<|im_start|>" << m.role << "\n" << m.content << "<|im_end|>\n";
    }
    if (add_gen_prompt) {
        oss << "<|im_start|>assistant\n";
    }
    return oss.str();
}

std::string format_chat_prompt(const std::vector<common_chat_msg> & msgs, bool add_gen_prompt) {
    std::string prompt;
    const bool has_template = g_chat_templates && common_chat_templates_was_explicit(g_chat_templates.get());
    if (has_template) {
        common_chat_templates_inputs inputs;
        inputs.messages = msgs;
        inputs.add_generation_prompt = add_gen_prompt;
        inputs.use_jinja = true;
        inputs.enable_thinking = false;
        try {
            auto chat_params = common_chat_templates_apply(g_chat_templates.get(), inputs);
            prompt = chat_params.prompt.str();
        } catch (...) {
            prompt.clear();
        }
        if (prompt.empty()) {
            inputs.use_jinja = false;
            try {
                auto chat_params = common_chat_templates_apply(g_chat_templates.get(), inputs);
                prompt = chat_params.prompt.str();
            } catch (...) {
                prompt.clear();
            }
        }
    }
    if (prompt.empty()) {
        prompt = build_fallback_chatml(msgs, add_gen_prompt);
    }
    return prompt;
}

template <typename EmitFn>
bool run_generation_locked(
    JNIEnv * env,
    jstring jsystem_prompt,
    jobjectArray jroles,
    jobjectArray jcontents,
    jstring juser_message,
    jint jmax_tokens,
    EmitFn && on_emit
) {
    if (!g_model || !g_context || !g_sampler) return false;
    g_abort.store(false);

    common_chat_msg sys_msg;
    bool has_sys = false;
    {
        std::string sys_s = jstring_to_utf8(env, jsystem_prompt);
        if (!sys_s.empty()) {
            sys_msg.role = "system";
            sys_msg.content = std::move(sys_s);
            has_sys = true;
        }
    }

    std::vector<common_chat_msg> hist_msgs;
    const jsize hist_len = (jroles && jcontents)
        ? std::min(env->GetArrayLength(jroles), env->GetArrayLength(jcontents))
        : 0;
    hist_msgs.reserve(static_cast<size_t>(hist_len));
    for (jsize i = 0; i < hist_len; ++i) {
        auto jrole = static_cast<jstring>(env->GetObjectArrayElement(jroles, i));
        auto jmsg = static_cast<jstring>(env->GetObjectArrayElement(jcontents, i));
        std::string r_s = jstring_to_utf8(env, jrole);
        std::string m_s = jstring_to_utf8(env, jmsg);
        if (jrole) env->DeleteLocalRef(jrole);
        if (jmsg) env->DeleteLocalRef(jmsg);
        if (!r_s.empty() && !m_s.empty()) {
            common_chat_msg m;
            m.role = std::move(r_s);
            m.content = std::move(m_s);
            hist_msgs.push_back(std::move(m));
        }
    }

    common_chat_msg user_msg;
    bool has_user = false;
    {
        std::string user_s = jstring_to_utf8(env, juser_message);
        if (!user_s.empty()) {
            user_msg.role = "user";
            user_msg.content = std::move(user_s);
            has_user = true;
        }
    }

    const int reserve_gen = std::clamp(static_cast<int>(jmax_tokens), 32, 220);
    const int max_prompt_tokens = kContextSize - reserve_gen - 8;

    llama_tokens tokens;
    std::vector<common_chat_msg> current_msgs;
    while (true) {
        current_msgs.clear();
        if (has_sys) current_msgs.push_back(sys_msg);
        for (const auto & h : hist_msgs) current_msgs.push_back(h);
        if (has_user) current_msgs.push_back(user_msg);

        const std::string prompt = format_chat_prompt(current_msgs, true);
        tokens = common_tokenize(g_context, prompt, true, true);
        if (static_cast<int>(tokens.size()) <= max_prompt_tokens) {
            break;
        }
        if (!hist_msgs.empty()) {
            // Evict oldest middle history turn first, preserving system prompt and latest user turn.
            hist_msgs.erase(hist_msgs.begin());
            continue;
        }
        if (has_sys && max_prompt_tokens > 32) {
            const std::string sys_prompt_str = format_chat_prompt({sys_msg}, false);
            const llama_tokens sys_tokens = common_tokenize(g_context, sys_prompt_str, true, true);
            const int keep_sys = std::min(static_cast<int>(sys_tokens.size()), max_prompt_tokens / 2);
            const int keep_tail = std::max(0, max_prompt_tokens - keep_sys);
            llama_tokens trimmed;
            trimmed.reserve(static_cast<size_t>(max_prompt_tokens));
            trimmed.insert(trimmed.end(), tokens.begin(), tokens.begin() + std::min<int>(keep_sys, tokens.size()));
            if (keep_tail > 0 && static_cast<int>(tokens.size()) > keep_sys) {
                const int tail_start = std::max(keep_sys, static_cast<int>(tokens.size()) - keep_tail);
                trimmed.insert(trimmed.end(), tokens.begin() + tail_start, tokens.end());
            }
            tokens = std::move(trimmed);
        } else if (static_cast<int>(tokens.size()) > max_prompt_tokens) {
            tokens.erase(tokens.begin(), tokens.end() - max_prompt_tokens);
        }
        break;
    }

    if (tokens.empty()) return false;

    llama_memory_t mem = llama_get_memory(g_context);
    size_t lcp = 0;
    while (lcp < g_cached_tokens.size() && lcp < tokens.size() && g_cached_tokens[lcp] == tokens[lcp]) {
        ++lcp;
    }
    if (lcp == tokens.size() && lcp > 0) {
        --lcp;
    }
    if (lcp > 0) {
        if (!llama_memory_seq_rm(mem, 0, static_cast<llama_pos>(lcp), -1)) {
            llama_memory_clear(mem, false);
            lcp = 0;
        }
    } else {
        llama_memory_clear(mem, false);
    }
    g_cached_tokens.resize(lcp);
    common_sampler_reset(g_sampler);

    common_batch batch(g_context);
    int pos = static_cast<int>(lcp);
    for (size_t i = lcp; i < tokens.size(); i += kBatchSize) {
        if (g_abort.load()) {
            g_cached_tokens.clear();
            llama_memory_clear(mem, false);
            return true;
        }
        const int cur = std::min(static_cast<int>(tokens.size() - i), kBatchSize);
        batch.clear();
        for (int j = 0; j < cur; ++j) {
            const bool need_logits = (i + static_cast<size_t>(j) == tokens.size() - 1);
            batch.add(tokens[i + static_cast<size_t>(j)], pos++, 0, need_logits);
        }
        if (llama_process(g_context, LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) {
            LOGE("Prompt decode failed");
            g_cached_tokens.clear();
            llama_memory_clear(mem, false);
            return false;
        }
    }
    g_cached_tokens = tokens;

    const llama_vocab * vocab = llama_model_get_vocab(g_model);
    std::string utf8_buf;
    std::string pending;
    bool hit_stop = false;
    bool callback_stopped = false;

    for (int step = 0; step < reserve_gen; ++step) {
        if (g_abort.load() || pos >= kContextSize - 4) break;

        const llama_token tid = common_sampler_sample(g_sampler, g_context, -1);
        common_sampler_accept(g_sampler, tid, true);
        if (llama_vocab_is_eog(vocab, tid)) break;

        utf8_buf += common_token_to_piece(g_context, tid);
        const std::string valid = extract_valid_utf8_prefix(utf8_buf);
        if (!valid.empty()) {
            pending += valid;
            const size_t stop_pos = find_earliest_stop(pending);
            if (stop_pos != std::string::npos) {
                if (stop_pos > 0) {
                    if (!on_emit(pending.substr(0, stop_pos))) {
                        callback_stopped = true;
                    }
                }
                pending.clear();
                hit_stop = true;
                break;
            }
            const size_t hold = partial_stop_suffix_len(pending);
            const size_t emit_len = pending.size() - hold;
            if (emit_len > 0) {
                const std::string emit = pending.substr(0, emit_len);
                pending.erase(0, emit_len);
                if (!on_emit(emit)) {
                    callback_stopped = true;
                    break;
                }
            }
        }

        batch.clear();
        batch.add(tid, pos++, 0, true);
        if (llama_process(g_context, LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) {
            LOGE("Token decode failed");
            g_cached_tokens.clear();
            llama_memory_clear(mem, false);
            break;
        }
        g_cached_tokens.push_back(tid);
    }

    if (!hit_stop && !callback_stopped && !g_abort.load() && !pending.empty()) {
        const size_t stop_pos = find_earliest_stop(pending);
        if (stop_pos != std::string::npos) {
            if (stop_pos > 0) {
                on_emit(pending.substr(0, stop_pos));
            }
        } else {
            const size_t hold = partial_stop_suffix_len(pending);
            if (hold < pending.size()) {
                on_emit(pending.substr(0, pending.size() - hold));
            }
        }
    }

    return true;
}
}  // namespace

extern "C"
JNIEXPORT jboolean JNICALL
Java_dev_taskai_LlamaBridge_nativeLoad(JNIEnv * env, jobject, jstring jmodel_path, jint jthreads) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_backend_ready) {
        llama_log_set(android_log_cb, nullptr);
        llama_backend_init();
        g_backend_ready = true;
    }
    release_unlocked();

    const std::string path = jstring_to_utf8(env, jmodel_path);
    if (path.empty()) return JNI_FALSE;

    llama_model_params mparams = llama_model_default_params();
    g_model = llama_model_load_from_file(path.c_str(), mparams);
    if (!g_model) {
        LOGE("Failed to load GGUF model");
        return JNI_FALSE;
    }

    const int online = std::max(1, static_cast<int>(sysconf(_SC_NPROCESSORS_ONLN)));
    const int n_threads = std::clamp(static_cast<int>(jthreads), 2, std::max(2, std::min(4, online)));
    const int n_threads_batch = std::clamp(online - 1, 2, 6);
    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = kContextSize;
    cparams.n_batch = kBatchSize;
    cparams.n_ubatch = kBatchSize;
    cparams.n_threads = n_threads;
    cparams.n_threads_batch = n_threads_batch;
    cparams.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_AUTO;

    g_context = llama_init_from_model(g_model, cparams);
    if (!g_context) {
        LOGE("Failed to initialize llama context");
        release_unlocked();
        return JNI_FALSE;
    }

    g_chat_templates = common_chat_templates_init(g_model, "");
    common_params_sampling sparams;
    sparams.temp = 0.65f;
    sparams.top_p = 0.90f;
    sparams.top_k = 30;
    sparams.min_p = 0.05f;
    sparams.penalty_repeat = 1.12f;
    sparams.penalty_last_n = 64;
    g_sampler = common_sampler_init(g_model, sparams);
    if (!g_sampler) {
        LOGE("Failed to create sampler");
        release_unlocked();
        return JNI_FALSE;
    }
    LOGI("Loaded Qwen/TaskAI GGUF with %d decode / %d batch threads", n_threads, n_threads_batch);
    return JNI_TRUE;
}

extern "C"
JNIEXPORT void JNICALL
Java_dev_taskai_LlamaBridge_nativeAbort(JNIEnv *, jobject) {
    g_abort.store(true);
}

extern "C"
JNIEXPORT void JNICALL
Java_dev_taskai_LlamaBridge_nativeRelease(JNIEnv *, jobject) {
    g_abort.store(true);
    std::lock_guard<std::mutex> lock(g_mutex);
    release_unlocked();
}

extern "C"
JNIEXPORT jstring JNICALL
Java_dev_taskai_LlamaBridge_nativeGenerate(
    JNIEnv * env,
    jobject,
    jstring jsystem_prompt,
    jobjectArray jroles,
    jobjectArray jcontents,
    jstring juser_message,
    jint jmax_tokens
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    std::string output;
    const bool ok = run_generation_locked(
        env,
        jsystem_prompt,
        jroles,
        jcontents,
        juser_message,
        jmax_tokens,
        [&output](const std::string & chunk) -> bool {
            output += chunk;
            return true;
        }
    );
    if (!ok) {
        return utf8_to_jstring(env, "");
    }
    const size_t stop_pos = find_earliest_stop(output);
    if (stop_pos != std::string::npos) {
        output.resize(stop_pos);
    }
    return utf8_to_jstring(env, output);
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_dev_taskai_LlamaBridge_nativeGenerateStream(
    JNIEnv * env,
    jobject,
    jstring jsystem_prompt,
    jobjectArray jroles,
    jobjectArray jcontents,
    jstring juser_message,
    jint jmax_tokens,
    jobject jcallback
) {
    if (!jcallback) return JNI_FALSE;
    jclass cb_cls = env->GetObjectClass(jcallback);
    if (!cb_cls) return JNI_FALSE;
    jmethodID on_chunk_mid = env->GetMethodID(cb_cls, "onChunk", "(Ljava/lang/String;)Z");
    env->DeleteLocalRef(cb_cls);
    if (!on_chunk_mid) return JNI_FALSE;

    std::lock_guard<std::mutex> lock(g_mutex);
    const bool ok = run_generation_locked(
        env,
        jsystem_prompt,
        jroles,
        jcontents,
        juser_message,
        jmax_tokens,
        [env, jcallback, on_chunk_mid](const std::string & chunk) -> bool {
            if (chunk.empty()) return true;
            jstring jchunk = utf8_to_jstring(env, chunk);
            if (!jchunk) return false;
            const jboolean cont = env->CallBooleanMethod(jcallback, on_chunk_mid, jchunk);
            env->DeleteLocalRef(jchunk);
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
                return false;
            }
            return cont == JNI_TRUE;
        }
    );
    return ok ? JNI_TRUE : JNI_FALSE;
}
