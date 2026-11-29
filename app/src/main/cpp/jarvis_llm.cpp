#include <jni.h>
#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <string>
#include <vector>
#include "llama.h"

namespace {
using Clock = std::chrono::steady_clock;
std::once_flag setup_once;
std::atomic<int> cancelled_id{-1};

struct Request {
    int id;
    Clock::time_point deadline;
};

bool stopped(void *opaque) {
    const auto &request = *static_cast<Request *>(opaque);
    return cancelled_id.load(std::memory_order_relaxed) == request.id || Clock::now() >= request.deadline;
}

void ensure_running(Request &request) {
    if (stopped(&request)) throw std::runtime_error("TV request timed out.");
}

std::string bytes(JNIEnv *env, jbyteArray value) {
    if (value == nullptr) throw std::runtime_error("Missing local model input.");
    const auto length = env->GetArrayLength(value);
    std::string result(length, '\0');
    env->GetByteArrayRegion(value, 0, length, reinterpret_cast<jbyte *>(result.data()));
    return result;
}

void raise(JNIEnv *env, const char *message) {
    const auto error = env->FindClass("java/lang/IllegalStateException");
    if (error) env->ThrowNew(error, message);
}

std::string classify(const std::string &path, const std::string &text, Request &request, int threads) {
    std::call_once(setup_once, [] { llama_backend_init(); });
    auto model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0;
    model_params.use_mmap = true;
    model_params.progress_callback = [](float, void *data) { return !stopped(data); };
    model_params.progress_callback_user_data = &request;
    const std::unique_ptr<llama_model, decltype(&llama_model_free)> model(
        llama_model_load_from_file(path.c_str(), model_params), llama_model_free);
    ensure_running(request);
    if (!model) throw std::runtime_error("Couldn’t load the model on this phone.");

    auto params = llama_context_default_params();
    params.n_ctx = 512;
    params.n_batch = 320;
    params.n_ubatch = 128;
    params.n_threads = std::clamp(threads, 1, 3);
    params.n_threads_batch = params.n_threads;
    const std::unique_ptr<llama_context, decltype(&llama_free)> ctx(llama_init_from_model(model.get(), params), llama_free);
    if (!ctx) throw std::runtime_error("There isn’t enough memory to start the local model.");
    llama_set_abort_callback(ctx.get(), stopped, &request);
    const auto *vocab = llama_model_get_vocab(model.get());
    const std::string prompt =
        "<|im_start|>system\nClassify TV request, one letter only: W=start watching, S=turn off or sleep, "
        "C=connection, U=setup or IP/MAC, P=pairing, N=wake problem, X=other or unclear.<|im_end|>\n"
        "<|im_start|>user\n" + text + "<|im_end|>\n<|im_start|>assistant\n";
    std::vector<llama_token> tokens(320);
    const auto count = llama_tokenize(vocab, prompt.data(), static_cast<int>(prompt.size()), tokens.data(),
                                      static_cast<int>(tokens.size()), false, true);
    if (count <= 0) throw std::runtime_error("Try a shorter message for this model.");
    if (llama_decode(ctx.get(), llama_batch_get_one(tokens.data(), count)) != 0) {
        ensure_running(request);
        throw std::runtime_error("The local model couldn’t process that message.");
    }

    const std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(llama_sampler_init_greedy(), llama_sampler_free);
    if (!sampler) throw std::runtime_error("Couldn’t start the local model reply.");
    std::string answer;
    for (int i = 0; i < 4; i++) {
        ensure_running(request);
        auto token = llama_sampler_sample(sampler.get(), ctx.get(), -1);
        if (llama_vocab_is_eog(vocab, token)) break;
        std::array<char, 256> piece{};
        const int size = llama_token_to_piece(vocab, token, piece.data(), piece.size(), 0, false);
        if (size > 0) {
            answer.append(piece.data(), size);
            if (answer.find_first_not_of(" \t\r\n") != std::string::npos) break;
        }
        if (llama_decode(ctx.get(), llama_batch_get_one(&token, 1)) != 0) break;
    }
    if (answer.empty()) ensure_running(request);
    return answer;
}
} // namespace

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_home_rem_jarvis_NativeModel_infer(JNIEnv *env, jobject, jbyteArray path, jbyteArray prompt, jint id, jint threads) {
    try {
        Request request{id, Clock::now() + std::chrono::seconds(35)};
        ensure_running(request);
        const auto result = classify(bytes(env, path), bytes(env, prompt), request, threads);
        auto output = env->NewByteArray(static_cast<jsize>(result.size()));
        if (output) env->SetByteArrayRegion(output, 0, static_cast<jsize>(result.size()), reinterpret_cast<const jbyte *>(result.data()));
        return output;
    } catch (const std::exception &error) {
        raise(env, error.what());
        return nullptr;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_home_rem_jarvis_NativeModel_cancel(JNIEnv *, jobject, jint id) {
    cancelled_id.store(id, std::memory_order_relaxed);
}
