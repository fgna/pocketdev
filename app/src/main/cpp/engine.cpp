// The bridge between LlamaEngine.kt and llama.cpp. One engine holds one model; only cancel() may be called
// from another thread.
#include <jni.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <cstdio>
#include <mutex>
#include <string>
#include <vector>

#include "llama.h"

namespace {

std::mutex log_lock;
std::string last_error;

struct Engine {
    llama_model * model = nullptr;
    llama_context * context = nullptr;
    llama_sampler * sampler = nullptr;
    llama_batch_ext * batch = nullptr;
    std::atomic<bool> cancelled{false};
    std::vector<llama_token> pending;  // what to evaluate before the next token is chosen
    llama_pos position = 0;
    bool ended = true;
    std::string partial;  // bytes of a character that is not complete yet

    ~Engine() {
        if (batch) llama_batch_ext_free(batch);
        if (sampler) llama_sampler_free(sampler);
        if (context) llama_free(context);
        if (model) llama_model_free(model);
    }
};

Engine * engine(jlong handle) { return reinterpret_cast<Engine *>(handle); }

void fail(JNIEnv * env, const std::string & message) {
    env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), message.c_str());
}

std::string reason() {
    std::lock_guard<std::mutex> guard(log_lock);
    std::string text;
    // The message ends up in a Java string, which takes no arbitrary bytes from a file.
    for (char c : last_error) if (c >= 32 && c < 127) text += c;
    return text.substr(0, 300);
}

// Java's own UTF-8 encodes some characters differently, so texts cross the bridge as bytes.
std::string bytes(JNIEnv * env, jbyteArray array) {
    std::string text(env->GetArrayLength(array), '\0');
    env->GetByteArrayRegion(array, 0, text.size(), reinterpret_cast<jbyte *>(&text[0]));
    return text;
}

jbyteArray bytes(JNIEnv * env, const std::string & text) {
    jbyteArray array = env->NewByteArray(text.size());
    if (array) env->SetByteArrayRegion(array, 0, text.size(), reinterpret_cast<const jbyte *>(text.data()));
    return array;
}

// How many bytes at the start form complete characters.
size_t complete(const std::string & text) {
    for (size_t back = 1; back <= 3 && back <= text.size(); back++) {
        unsigned char c = text[text.size() - back];
        if ((c & 0xC0) == 0x80) continue;
        size_t length = c >= 0xF0 ? 4 : c >= 0xE0 ? 3 : c >= 0xC0 ? 2 : 1;
        return length > back ? text.size() - back : text.size();
    }
    return text.size();
}

// Some document providers do not allow mapping a file.
bool can_map(int fd) {
    void * page = mmap(nullptr, 4096, PROT_READ, MAP_SHARED, fd, 0);
    if (page == MAP_FAILED) return false;
    munmap(page, 4096);
    return true;
}

std::string prompt_for(const llama_model * model, const std::string & question) {
    const char * own = llama_model_chat_template(model, nullptr);
    if (!own) return question;  // not a chat model, so it continues the text
    llama_chat_message message{"user", question.c_str()};
    std::vector<char> text(question.size() + 4096);
    int length = -1;
    for (const char * format : {own, "chatml"}) {
        length = llama_chat_apply_template(format, &message, 1, true, text.data(), text.size());
        if (length > (int) text.size()) {
            text.resize(length);
            length = llama_chat_apply_template(format, &message, 1, true, text.data(), text.size());
        }
        if (length >= 0) break;
    }
    return length < 0 ? question : std::string(text.data(), length);
}

jlong create(JNIEnv *, jobject) { return reinterpret_cast<jlong>(new Engine()); }

void load(JNIEnv * env, jobject, jlong handle, jint fd, jint context_size, jint threads) {
    Engine * e = engine(handle);
    static std::once_flag once;
    std::call_once(once, [] {
        llama_log_set([](ggml_log_level level, const char * text, void *) {
            if (level != GGML_LOG_LEVEL_ERROR) return;
            std::lock_guard<std::mutex> guard(log_lock);
            // The first error names the cause.
            if (last_error.empty()) last_error = text;
        }, nullptr);
        llama_backend_init();
    });
    { std::lock_guard<std::mutex> guard(log_lock); last_error.clear(); }

    int own = dup(fd);
    FILE * file = own < 0 ? nullptr : fdopen(own, "rb");
    if (!file) {
        if (own >= 0) close(own);
        return fail(env, "The file could not be opened.");
    }
    rewind(file);
    llama_model_params model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0;
    model_params.load_mode = can_map(own) ? LLAMA_LOAD_MODE_MMAP : LLAMA_LOAD_MODE_NONE;
    model_params.progress_callback = [](float, void * data) { return !static_cast<Engine *>(data)->cancelled; };
    model_params.progress_callback_user_data = e;
    try {
        e->model = llama_model_load_from_file_ptr(file, model_params);
    } catch (const std::exception & error) {
        std::lock_guard<std::mutex> guard(log_lock);
        last_error = error.what();
    }
    fclose(file);
    if (e->cancelled) return;
    if (!e->model) return fail(env, "This file cannot be used as a model. " + reason());
    if (!llama_model_has_decoder(e->model) || llama_model_has_encoder(e->model)) {
        return fail(env, "This kind of model does not generate text.");
    }

    llama_context_params context_params = llama_context_default_params();
    int trained = llama_model_n_ctx_train(e->model);
    context_params.n_ctx = trained > 0 ? std::min<int>(context_size, trained) : context_size;
    context_params.n_batch = std::min<int>(context_params.n_ctx, 256);
    context_params.n_threads = threads;
    context_params.n_threads_batch = threads;
    context_params.no_perf = true;
    context_params.abort_callback = [](void * data) -> bool { return static_cast<Engine *>(data)->cancelled; };
    context_params.abort_callback_data = e;
    try {
        e->context = llama_init_from_model(e->model, context_params);
    } catch (const std::exception & error) {
        std::lock_guard<std::mutex> guard(log_lock);
        last_error = error.what();
    }
    if (!e->context) return fail(env, "There is not enough memory for this model. " + reason());
    e->batch = llama_batch_ext_init(e->context);
    e->sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(e->sampler, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(e->sampler, llama_sampler_init_min_p(0.05f, 1));
    llama_sampler_chain_add(e->sampler, llama_sampler_init_temp(0.7f));
    llama_sampler_chain_add(e->sampler, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
}

jbyteArray describe(JNIEnv * env, jobject, jlong handle) {
    char text[128] = "";
    if (engine(handle)->model) llama_model_desc(engine(handle)->model, text, sizeof(text));
    return bytes(env, text);
}

void ask(JNIEnv * env, jobject, jlong handle, jbyteArray question) {
    Engine * e = engine(handle);
    if (e->cancelled) return;
    if (!e->context) return fail(env, "No model is loaded.");
    const llama_vocab * vocab = llama_model_get_vocab(e->model);
    const std::string prompt = prompt_for(e->model, bytes(env, question));
    const int count = -llama_tokenize(vocab, prompt.data(), prompt.size(), nullptr, 0, true, true);
    if (count <= 0) return fail(env, "The question is empty.");
    if (count >= (int) llama_n_ctx(e->context)) {
        return fail(env, "The question is too long for this model (" + std::to_string(count) + " of " +
            std::to_string(llama_n_ctx(e->context)) + " tokens).");
    }
    e->pending.resize(count);
    llama_tokenize(vocab, prompt.data(), prompt.size(), e->pending.data(), count, true, true);
    llama_memory_clear(llama_get_memory(e->context), true);
    llama_sampler_reset(e->sampler);
    e->position = 0;
    e->partial.clear();
    e->ended = false;
}

// The next part of the answer, or null at its end.
jbyteArray next(JNIEnv * env, jobject, jlong handle) {
    Engine * e = engine(handle);
    while (!e->ended && !e->cancelled) {
        if (e->position + e->pending.size() > llama_n_ctx(e->context)) break;
        const size_t limit = llama_n_batch(e->context);
        for (size_t start = 0; start < e->pending.size(); start += limit) {
            const size_t end = std::min(start + limit, e->pending.size());
            llama_batch_ext_clear(e->batch);
            for (size_t i = start; i < end; i++) {
                const int32_t index = llama_batch_ext_add_token(e->batch, 0, e->pending[i]);
                const llama_pos position = e->position++;
                llama_batch_ext_set_pos(e->batch, index, &position);
            }
            if (end == e->pending.size()) llama_batch_ext_set_output_logits(e->batch, end - start - 1, true);
            const int result = llama_process(e->context, LLAMA_PROCESS_TYPE_DECODE, e->batch);
            if (e->cancelled) return nullptr;
            if (result != 0) {
                e->ended = true;
                fail(env, "The model could not continue (" + std::to_string(result) + ").");
                return nullptr;
            }
        }
        const llama_token token = llama_sampler_sample(e->sampler, e->context, -1);
        const llama_vocab * vocab = llama_model_get_vocab(e->model);
        if (llama_vocab_is_eog(vocab, token)) break;
        e->pending.assign(1, token);
        std::vector<char> piece(256);
        int length = llama_token_to_piece(vocab, token, piece.data(), piece.size(), 0, false);
        if (length < 0) {
            piece.resize(-length);
            length = llama_token_to_piece(vocab, token, piece.data(), piece.size(), 0, false);
        }
        e->partial.append(piece.data(), std::max(length, 0));
        const size_t ready = complete(e->partial);
        if (ready > 0) {
            jbyteArray result = bytes(env, e->partial.substr(0, ready));
            e->partial.erase(0, ready);
            return result;
        }
    }
    e->ended = true;
    return nullptr;
}

void cancel(JNIEnv *, jobject, jlong handle) { engine(handle)->cancelled = true; }

void proceed(JNIEnv *, jobject, jlong handle) { engine(handle)->cancelled = false; }

void destroy(JNIEnv *, jobject, jlong handle) { delete engine(handle); }

}  // namespace

extern "C" JNIEXPORT jint JNI_OnLoad(JavaVM * vm, void *) {
    JNIEnv * env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    const JNINativeMethod methods[] = {
        {const_cast<char *>("create"), const_cast<char *>("()J"), reinterpret_cast<void *>(create)},
        {const_cast<char *>("load"), const_cast<char *>("(JIII)V"), reinterpret_cast<void *>(load)},
        {const_cast<char *>("describe"), const_cast<char *>("(J)[B"), reinterpret_cast<void *>(describe)},
        {const_cast<char *>("ask"), const_cast<char *>("(J[B)V"), reinterpret_cast<void *>(ask)},
        {const_cast<char *>("next"), const_cast<char *>("(J)[B"), reinterpret_cast<void *>(next)},
        {const_cast<char *>("cancel"), const_cast<char *>("(J)V"), reinterpret_cast<void *>(cancel)},
        {const_cast<char *>("proceed"), const_cast<char *>("(J)V"), reinterpret_cast<void *>(proceed)},
        {const_cast<char *>("destroy"), const_cast<char *>("(J)V"), reinterpret_cast<void *>(destroy)},
    };
    jclass type = env->FindClass("de/fgna/pocketdev/localmodel/LlamaEngine");
    if (!type || env->RegisterNatives(type, methods, sizeof(methods) / sizeof(methods[0])) != JNI_OK) return JNI_ERR;
    return JNI_VERSION_1_6;
}
