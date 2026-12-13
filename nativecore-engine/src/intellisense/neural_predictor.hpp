#pragma once
#include <cstdint>
#include <filesystem>
#include <memory>
#include <string>
#include <string_view>
#include <unordered_map>
#include <vector>

namespace intelligence {
using Tokens = std::vector<std::string>;
using Scores = std::unordered_map<std::string, double>;
Tokens tokenize(std::string_view source);

struct WordPiece {
    Tokens labels;
    std::unordered_map<std::string, int64_t> ids;
    explicit WordPiece(const std::filesystem::path& vocab);
    std::vector<int64_t> encode(const Tokens& context) const;
};

// One serial inference consumer. Index construction runs independently.
class NeuralPredictor {
    struct State;
    std::unique_ptr<State> state;
    Scores distribution(const Tokens& context, size_t limit);
public:
    NeuralPredictor(const std::filesystem::path& models, const std::filesystem::path& workspace);
    ~NeuralPredictor();
    bool neural() const;
    using Ranked = std::vector<std::pair<std::string, double>>;
    Ranked predict_next(const Tokens& context, size_t top_k = 8);
    Scores score_candidates(const Tokens& context, const Tokens& labels);
};
}
