#include "neural_predictor.hpp"
#include <onnxruntime_cxx_api.h>
#include <algorithm>
#include <atomic>
#include <cctype>
#include <cmath>
#include <fstream>
#include <iostream>
#include <thread>
#include <unordered_set>

namespace intelligence {
namespace fs = std::filesystem;
namespace {
bool symbol(const std::string& s) {
    return !s.empty() && s.size() <= 64 && (std::isalpha((unsigned char)s[0]) || s[0]=='_' || s[0]=='$');
}

struct Row {
    Scores counts;
    double total = 0;
    void add(const std::string& label, int weight = 1) {
        total += weight;
        if (symbol(label)) counts[label] += weight;
    }
};
using Index = std::unordered_map<std::string, Row>;

std::string key(const Tokens& tokens, size_t end, size_t n) {
    std::string result;
    for (size_t i = end - n; i < end; ++i) {
        if (tokens[i].size() > 64) return {};
        result += tokens[i] + ' ';
    }
    return result;
}

Index priors() {
    Index index;
    for (auto component : {"View", "Text", "Image", "ScrollView", "Pressable", "TextInput"}) {
        auto& row = index[std::string("< ") + component + " "];
        row.add("style", 4);
        row.add("className", 2);
        row.add("onLayout");
    }
    index["React . "].add("useState", 4);
    index["React . "].add("useEffect", 3);
    index["React . "].add("useRef", 2);
    index["< "].add("View", 4);
    index["< "].add("Text", 3);
    index["< "].add("Image");
    return index;
}

void scan(Index& index, const fs::path& root, std::stop_token stop) {
    static const std::unordered_set<std::string> excluded{
        "node_modules", "dist", "build", "coverage", "vendor", "generated", "out", "target"};
    size_t budget = 200000;
    std::error_code ec;
    fs::recursive_directory_iterator it(root, fs::directory_options::skip_permission_denied, ec);
    for (; !ec && it != fs::recursive_directory_iterator() && !stop.stop_requested(); it.increment(ec)) {
        const auto& p = it->path();
        auto name = p.filename().u8string();
        if (it->is_symlink() || name.starts_with(u8".") || it.depth() > 16 ||
            (it->is_directory() && excluded.contains(std::string(name.begin(), name.end())))) {
            it.disable_recursion_pending();
            continue;
        }
        if ((p.extension() != ".tsx" && p.extension() != ".ts") || !it->is_regular_file()
            || name.ends_with(u8".d.ts")) continue;
        auto size = it->file_size();
        if (size > 512000) continue;
        std::ifstream file(p, std::ios::binary);
        std::string source(size, '\0');
        if (!file.read(source.data(), source.size())) continue;
        auto words = tokenize(source);
        for (size_t i = 1; i < words.size(); ++i) {
            if (!--budget || index.size() >= 40000 || stop.stop_requested()) return;
            if (!symbol(words[i])) continue;
            for (size_t n = 1; n <= std::min<size_t>(3, i); ++n) {
                auto k = key(words, i, n);
                if (!k.empty()) index[k].add(words[i]);
            }
        }
    }
}

struct Model {
    WordPiece vocab;
    std::vector<size_t> symbols;
    Ort::Env env{ORT_LOGGING_LEVEL_ERROR, "NativeCore"};
    Ort::Session session{nullptr};
    explicit Model(const fs::path& dir) : vocab(dir / "rn_vocab.json") {
        Ort::SessionOptions options;
        // ORT's CPU provider dispatches AVX2 kernels where available.
        options.SetIntraOpNumThreads(1);
        options.SetInterOpNumThreads(1);
        options.SetGraphOptimizationLevel(GraphOptimizationLevel::ORT_ENABLE_ALL);
        session = Ort::Session(env, (dir / "rn_intellisense.onnx").c_str(), options);
        for (size_t i = 2; i < vocab.labels.size(); ++i)
            if (symbol(vocab.labels[i])) symbols.push_back(i);
        infer({"<", "View"}, 8, nullptr); // Validate and warm up before accepting completions.
    }
    Scores infer(const Tokens& context, size_t limit, const Row* local) {
        auto ids = vocab.encode(context);
        if (ids.empty()) return {};
        int64_t shape[] = {1, static_cast<int64_t>(ids.size())};
        auto memory = Ort::MemoryInfo::CreateCpu(OrtArenaAllocator, OrtMemTypeDefault);
        auto input = Ort::Value::CreateTensor<int64_t>(memory, ids.data(), ids.size(), shape, 2);
        const char *in = "tokens", *out = "logits";
        auto values = session.Run(Ort::RunOptions{nullptr}, &in, &input, 1, &out, 1);
        auto info = values[0].GetTensorTypeAndShapeInfo();
        auto n = vocab.labels.size();
        if (info.GetElementCount() != n || info.GetElementType() != ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT)
            throw std::runtime_error("Model/vocabulary mismatch");
        auto logits = values[0].GetTensorMutableData<float>();
        auto max = *std::max_element(logits, logits+n);
        double sum = 0;
        for (size_t i = 0; i < n; ++i) sum += (logits[i] = std::exp(logits[i] - max));
        if (!std::isfinite(sum)) throw std::runtime_error("Invalid model probabilities");
        // Only local labels can overtake the model's top K during blending.
        // Partition integer IDs first so the popup avoids thousands of string allocations.
        auto take = std::min(limit, symbols.size());
        if (take < symbols.size()) {
            std::nth_element(symbols.begin(), symbols.begin()+take, symbols.end(), [&](size_t a, size_t b) {
                return logits[a] == logits[b] ? vocab.labels[a] < vocab.labels[b] : logits[a] > logits[b];
            });
        }
        Scores result;
        result.reserve(take);
        for (size_t pos = 0; pos < take; ++pos) {
            auto i = symbols[pos];
            result.emplace(vocab.labels[i], logits[i] / sum);
        }
        if (local && take < symbols.size()) {
            for (const auto& [label, count] : local->counts) {
                auto found = vocab.ids.find(label);
                if (found != vocab.ids.end()) result.emplace(label, logits[found->second] / sum);
            }
        }
        return result;
    }
};
}

struct NeuralPredictor::State {
    std::unique_ptr<Model> model;
    std::atomic<std::shared_ptr<const Index>> index{std::make_shared<Index>(priors())};
    std::jthread worker;
};

NeuralPredictor::NeuralPredictor(const fs::path& models, const fs::path& workspace)
    : state(std::make_unique<State>()) {
    try {
        if (fs::exists(models / "rn_intellisense.onnx")) state->model = std::make_unique<Model>(models);
    } catch (const std::exception& e) { std::cerr << e.what() << '\n'; }
    state->worker = std::jthread([this, workspace](std::stop_token stop) {
        auto rows = std::make_shared<Index>(priors());
        try { scan(*rows, workspace, stop); }
        catch (const fs::filesystem_error& e) { std::cerr << e.what() << '\n'; }
        if (!stop.stop_requested()) state->index.store(rows);
    });
}
NeuralPredictor::~NeuralPredictor() = default;
bool NeuralPredictor::neural() const { return !!state->model; }

Scores NeuralPredictor::distribution(const Tokens& context, size_t limit) {
    auto index = state->index.load();
    const Row* local = nullptr;
    for (size_t n = std::min<size_t>(3, context.size()); n; --n) {
        auto it = index->find(key(context, context.size(), n));
        if (it == index->end() || it->second.total < 2) continue;
        local = &it->second;
        break;
    }
    Scores scores;
    if (neural()) {
        try { scores = state->model->infer(context, limit, local); }
        catch (const std::exception&) { state->model.reset(); }
    }
    if (local) {
        double mix = scores.empty() ? 1 : std::min(.7, local->total / (local->total + 5));
        for (auto& [_, score] : scores) score *= 1 - mix;
        for (auto& [label, count] : local->counts) scores[label] += mix * count / local->total;
    }
    return scores;
}

NeuralPredictor::Ranked NeuralPredictor::predict_next(const Tokens& context, size_t top_k) {
    auto scores = distribution(context, top_k);
    Ranked result(scores.begin(), scores.end());
    top_k = std::min(top_k, result.size());
    std::partial_sort(result.begin(), result.begin()+top_k, result.end(), [](auto& a, auto& b) {
        return a.second == b.second ? a.first < b.first : a.second > b.second;
    });
    result.resize(top_k);
    return result;
}
Scores NeuralPredictor::score_candidates(const Tokens& context, const Tokens& labels) {
    auto scores = distribution(context, SIZE_MAX);
    Scores result;
    for (const auto& label : labels) {
        const auto key = label.ends_with('?') ? label.substr(0, label.size()-1) : label;
        auto it = scores.find(key);
        result[label] = it == scores.end() ? 0 : it->second;
    }
    return result;
}
}
