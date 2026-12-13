#include "neural_predictor.hpp"
#include <fstream>
#include <json.hpp>

namespace intelligence {
Tokens tokenize(std::string_view source) {
    Tokens result;
    auto word = [](unsigned char c) {
        return (c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z') ||
               (c >= 'a' && c <= 'z') || c == '_' || c == '$';
    };
    for (size_t i = 0; i < source.size();) {
        size_t begin = i++;
        if (word(source[begin])) {
            while (i < source.size() && word(source[i])) ++i;
        } else if (source[begin] < '!' || source[begin] > '~') continue;
        result.emplace_back(source.substr(begin, i - begin));
    }
    return result;
}

WordPiece::WordPiece(const std::filesystem::path& vocab) {
    labels = nlohmann::json::parse(std::ifstream(vocab)).get<Tokens>();
    if (labels.size() < 2 || labels[0] != "[PAD]" || labels[1] != "[UNK]")
        throw std::runtime_error("Invalid IntelliSense vocabulary");
    for (size_t i = 0; i < labels.size(); ++i) ids.emplace(labels[i], i);
}

std::vector<int64_t> WordPiece::encode(const Tokens& context) const {
    std::vector<int64_t> out;
    for (const auto& word : context) {
        size_t checkpoint = out.size();
        for (size_t start = 0; start < word.size();) {
            size_t end = word.size() > 64 ? start : word.size();
            for (; end > start; --end) {
                auto it = ids.find((start ? "##" : "") + word.substr(start, end - start));
                if (it != ids.end()) {
                    out.push_back(it->second);
                    break;
                }
            }
            if (end == start) {
                out.resize(checkpoint);
                out.push_back(1);
                break;
            }
            start = end;
        }
    }
    if (out.size() > 128) out.erase(out.begin(), out.end() - 128);
    return out;
}
}
