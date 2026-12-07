// Standalone local-only S9 harness. Never link into the Android application.
#include "llama.h"
#include <algorithm>
#include <array>
#include <chrono>
#include <cstdlib>
#include <fstream>
#include <iostream>
#include <memory>
#include <random>
#include <stdexcept>
#include <string>
#include <sys/resource.h>
#include <vector>

namespace {
using Clock = std::chrono::steady_clock;
using Millis = std::chrono::duration<double, std::milli>;
constexpr int kContext = 512;
constexpr char kGrammar[] = R"(root ::= "{" "\"k\":" [0-7] "}")";
constexpr char kInstructions[] = "Classify this one notification by its actual event, not words it quotes. "
    "Use 0 unclear/no event, 1 newsletter, 2 payment receipt or refund, 3 parcel delivery/shipped, "
    "4 login code, 5 a personal message, 6 booked travel, 7 promotion. Output only {\"k\":number}.";
constexpr std::array<const char *, 8> kClasses = {
    "plain", "newsletter", "receipt", "shipping", "otp", "people", "travel", "promo"
};

struct Fixture { size_t id; int kind; std::string title; std::string body; };
struct Measurement {
    int kind = -1, promptTokens = 0, reusedTokens = 0, generatedTokens = 0;
    double prefillMs = 0, generationMs = 0, elapsedMs = 0;
};

std::vector<std::string> split(const std::string &input, char delimiter) {
    std::vector<std::string> result;
    size_t start = 0;
    while (true) {
        const size_t next = input.find(delimiter, start);
        result.push_back(input.substr(start, next - start));
        if (next == std::string::npos) return result;
        start = next + 1;
    }
}

std::vector<Fixture> fixtures(const char *file) {
    std::ifstream in(file);
    if (!in) throw std::runtime_error("fixtures_missing");
    std::vector<Fixture> result;
    std::string line;
    while (std::getline(in, line)) {
        if (line.empty() || line[0] == '#') continue;
        auto fields = split(line, '\t');
        if (fields.size() != 4) throw std::runtime_error("fixture_shape");
        const auto k = std::find(kClasses.begin(), kClasses.end(), fields[0]);
        const auto slot = fields[2].find("{}");
        const auto variants = split(fields[3], ';');
        if (k == kClasses.end() || slot == std::string::npos || variants.size() != 5) throw std::runtime_error("fixture_shape");
        for (const auto &value : variants) {
            auto body = fields[2];
            body.replace(slot, 2, value);
            result.push_back({result.size(), int(k - kClasses.begin()), fields[1], std::move(body)});
        }
    }
    if (result.size() < 200) throw std::runtime_error("too_few_fixtures");
    std::mt19937 rng(14207);
    std::shuffle(result.begin(), result.end(), rng);
    return result;
}

long peakRss() {
    std::ifstream status("/proc/self/status");
    std::string line;
    while (std::getline(status, line)) if (line.rfind("VmHWM:", 0) == 0) return std::stol(line.substr(6));
    return -1;
}

bool expired(void *data) { return Clock::now() >= *static_cast<Clock::time_point *>(data); }

int renderPrompt(llama_model *model, const std::string &content, std::array<char, 8192> &prompt) {
    const llama_chat_message chat{"user", content.c_str()};
    const char *tmpl = llama_model_chat_template(model, nullptr);
    const int n = tmpl ? llama_chat_apply_template(tmpl, &chat, 1, true, prompt.data(), prompt.size()) : -1;
    return n >= 1 && size_t(n) < prompt.size() ? n : -1;
}

int trustedLength(const llama_vocab *vocab, const char *text, int length, const llama_token *ids, int count) {
    std::array<llama_token, kContext> prefix{};
    const auto offset = std::string(text, length).find("\nTitle: ");
    if (offset == std::string::npos) return 0;
    const int n = llama_tokenize(vocab, text, offset, prefix.data(), prefix.size(), true, true);
    int safe = 0;
    while (safe + 1 < n && safe < count && prefix[safe] == ids[safe]) ++safe;
    return safe;
}

std::vector<llama_token> prewarm(llama_model *model, llama_context *ctx) {
    std::array<char, 8192> prompt{};
    const int n = renderPrompt(model, std::string(kInstructions) + "\nTitle: x\nText: x", prompt);
    if (n < 1) return {};
    const auto *vocab = llama_model_get_vocab(model);
    std::array<llama_token, kContext> ids{};
    const int count = llama_tokenize(vocab, prompt.data(), n, ids.data(), ids.size(), true, true);
    if (count < 1) return {};
    const int prefix = trustedLength(vocab, prompt.data(), n, ids.data(), count);
    if (prefix < 1 || llama_decode(ctx, llama_batch_get_one(ids.data(), prefix)) != 0) return {};
    return std::vector<llama_token>(ids.begin(), ids.begin() + prefix);
}

Measurement classify(llama_model *model, llama_context *ctx, const Fixture &fixture, int budgetMs,
                     std::vector<llama_token> &trustedCache) {
    const auto start = Clock::now();
    auto deadline = start + std::chrono::milliseconds(budgetMs);
    // The callback points to the deadline only during one blocking decode; always remove it on return.
    struct AbortReset { llama_context *ctx; ~AbortReset() { llama_set_abort_callback(ctx, nullptr, nullptr); } } cleanup{ctx};
    llama_set_abort_callback(ctx, &expired, &deadline);
    const std::string content = std::string(kInstructions) + "\nTitle: " + fixture.title + "\nText: " + fixture.body;
    std::array<char, 8192> prompt{};
    const int length = renderPrompt(model, content, prompt);
    Measurement out;
    if (length < 1 || size_t(length) >= prompt.size()) return out;
    const auto *vocab = llama_model_get_vocab(model);
    std::array<llama_token, kContext> ids{};
    const int count = llama_tokenize(vocab, prompt.data(), length, ids.data(), ids.size(), true, true);
    if (count < 1 || count + 12 > kContext) return out;
    out.promptTokens = count;
    // Retain only the fixed instruction prefix, never any part of a fixture or an answer.
    const int trustedCount = trustedLength(vocab, prompt.data(), length, ids.data(), count);
    const auto memory = llama_get_memory(ctx);
    if (!trustedCache.empty() && int(trustedCache.size()) <= trustedCount &&
        std::equal(trustedCache.begin(), trustedCache.end(), ids.begin()) &&
        llama_memory_seq_rm(memory, 0, trustedCache.size(), -1)) out.reusedTokens = trustedCache.size();
    else llama_memory_clear(memory, false);
    trustedCache.clear();
    const auto prefill = Clock::now();
    const int decoded = llama_decode(ctx, llama_batch_get_one(ids.data() + out.reusedTokens, count - out.reusedTokens));
    out.prefillMs = Millis(Clock::now() - prefill).count();
    if (decoded == 0 && !expired(&deadline)) {
        const auto generation = Clock::now();
        std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> samples(
            llama_sampler_chain_init(llama_sampler_chain_default_params()), &llama_sampler_free);
        llama_sampler_chain_add(samples.get(), llama_sampler_init_grammar(vocab, kGrammar, "root"));
        llama_sampler_chain_add(samples.get(), llama_sampler_init_greedy());
        std::string json;
        for (int i = 0; i < 12 && !expired(&deadline); ++i) {
            llama_token token = llama_sampler_sample(samples.get(), ctx, -1);
            if (llama_vocab_is_eog(vocab, token)) break;
            const int n = llama_token_to_piece(vocab, token, prompt.data(), prompt.size(), 0, false);
            if (n < 0 || size_t(n) > prompt.size()) break;
            ++out.generatedTokens;
            json.append(prompt.data(), n);
            if (json.size() == 7 && json.compare(0, 5, "{\"k\":") == 0 && json.back() == '}' &&
                json[5] >= '0' && json[5] <= '7') {
                if (!expired(&deadline)) out.kind = json[5] - '0';
                break;
            }
            if (json.size() >= 7 || llama_decode(ctx, llama_batch_get_one(&token, 1)) != 0) break;
        }
        out.generationMs = Millis(Clock::now() - generation).count();
    }
    out.elapsedMs = Millis(Clock::now() - start).count();
    if (out.kind >= 0) trustedCache.assign(ids.begin(), ids.begin() + trustedCount);
    return out;
}
} // namespace

int main(int argc, char **argv) {
    if (argc != 6 && argc != 7) return 2; // model, fixture set, threads, limit, budget ms, optional prewarm
    try {
        const auto records = fixtures(argv[2]);
        const int threads = std::stoi(argv[3]), limit = std::stoi(argv[4]), budget = std::stoi(argv[5]);
        if (threads < 1 || threads > 8 || limit < 1 || limit > int(records.size()) || budget < 1 || budget > 30000) return 2;
        setpriority(PRIO_PROCESS, 0, 10);
        llama_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
        llama_backend_init();
        const auto start = Clock::now();
        auto parameters = llama_model_default_params();
        parameters.n_gpu_layers = 0;
        std::unique_ptr<llama_model, decltype(&llama_model_free)> model(llama_model_load_from_file(argv[1], parameters), &llama_model_free);
        if (!model) throw std::runtime_error("model_open");
        auto options = llama_context_default_params();
        options.n_ctx = kContext;
        options.n_batch = kContext;
        options.n_ubatch = 128;
        options.n_threads = threads;
        options.n_threads_batch = threads;
        std::unique_ptr<llama_context, decltype(&llama_free)> ctx(llama_init_from_model(model.get(), options), &llama_free);
        if (!ctx) throw std::runtime_error("context_open");
        const double loadMs = Millis(Clock::now() - start).count();
        const auto warmStart = Clock::now();
        std::vector<llama_token> trustedCache = argc == 7 && std::string(argv[6]) == "prewarm" ? prewarm(model.get(), ctx.get()) : std::vector<llama_token>();
        std::cout << "cold_load_ms\t" << loadMs << "\tpeak_rss_kib\t" << peakRss()
                  << "\tprewarm_ms\t" << Millis(Clock::now() - warmStart).count() << "\tprewarm_tokens\t" << trustedCache.size() << std::endl;
        std::cout << "id\tlabel\tprediction\tprompt_tokens\treused_tokens\tprefill_ms\tgenerated_tokens\tgeneration_ms\telapsed_ms\tpeak_rss_kib" << std::endl;
        for (int i = 0; i < limit; ++i) {
            const auto &item = records[i];
            const auto m = classify(model.get(), ctx.get(), item, budget, trustedCache);
            std::cout << item.id << '\t' << kClasses[item.kind] << '\t' << (m.kind < 0 ? "null" : kClasses[m.kind]) << '\t'
                      << m.promptTokens << '\t' << m.reusedTokens << '\t' << m.prefillMs << '\t' << m.generatedTokens << '\t'
                      << m.generationMs << '\t' << m.elapsedMs << '\t' << peakRss() << std::endl;
        }
        return 0;
    } catch (const std::exception &) {
        std::cerr << "benchmark_failed\n";
        return 1;
    }
}
