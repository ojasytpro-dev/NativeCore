#include <winsock2.h>
#include <windows.h>
#include <json.hpp>
#include "neural_predictor.hpp"
#include <iostream>
#include <chrono>

using namespace intelligence;
using Json = nlohmann::json;

static Json dispatch(NeuralPredictor& predictor, const Json& req) {
    auto start = std::chrono::steady_clock::now();
    Tokens tokens = req.contains("context_tokens") ? req.at("context_tokens").get<Tokens>()
                                                 : tokenize(req.at("source").get<std::string>());
    if (tokens.size() > 128) tokens.erase(tokens.begin(), tokens.end()-128);
    Json result;
    if (req.at("method") == "predict_next")
        result["items"] = predictor.predict_next(tokens, std::min(100u, req.value("top_k", 8u)));
    else if (req.at("method") == "score_candidates")
        result["scores"] = predictor.score_candidates(tokens, req.at("candidate_labels").get<Tokens>());
    else return {{"error","Unknown method"}};
    result["neural"] = predictor.neural();
    result["inference_us"] = std::chrono::duration_cast<std::chrono::microseconds>(
        std::chrono::steady_clock::now()-start).count();
    return result;
}

static bool sendLine(SOCKET client, std::string data) {
    data += '\n';
    for (size_t pos = 0; pos < data.size();) {
        int n = send(client, data.data()+pos, int(data.size()-pos), 0);
        if (n <= 0) return false;
        pos += n;
    }
    return true;
}

int wmain(int argc, wchar_t** argv) {
    if (argc != 3) return 1;
    std::string secret;
    if (!std::getline(std::cin, secret) || secret.size() != 36) return 1;
    NeuralPredictor predictor(argv[1], argv[2]);
    WSADATA data;
    if (WSAStartup(MAKEWORD(2,2), &data)) return 1;
    SOCKET listener = socket(AF_INET, SOCK_STREAM, 0);
    BOOL exclusive = TRUE;
    setsockopt(listener, SOL_SOCKET, SO_EXCLUSIVEADDRUSE, (char*)&exclusive, sizeof(exclusive));
    sockaddr_in addr{};
    addr.sin_family = AF_INET;
    addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    addr.sin_port = htons(49152);
    if (bind(listener, (sockaddr*)&addr, sizeof(addr))) {
        addr.sin_port = 0; // other open projects own independent indexes
        if (bind(listener, (sockaddr*)&addr, sizeof(addr))) return 1;
    }
    int len = sizeof(addr);
    if (listen(listener, 1) || getsockname(listener, (sockaddr*)&addr, &len)) return 1;
    std::cout << ntohs(addr.sin_port) << std::endl;
    // One private IDE connection. Exit on parent disconnect or failed startup.
    fd_set ready;
    FD_ZERO(&ready);
    FD_SET(listener, &ready);
    timeval wait{10,0};
    if (select(0, &ready, nullptr, nullptr, &wait) <= 0) return 1;
    SOCKET client = accept(listener, nullptr, nullptr);
    closesocket(listener);
    DWORD timeout = 5000;
    setsockopt(client, SOL_SOCKET, SO_RCVTIMEO, (char*)&timeout, sizeof(timeout));
    char auth[36];
    if (recv(client, auth, sizeof(auth), MSG_WAITALL) != sizeof(auth) ||
        std::string_view(auth, sizeof(auth)) != secret || !sendLine(client, "ready")) return 1;
    timeout = 0;
    setsockopt(client, SOL_SOCKET, SO_RCVTIMEO, (char*)&timeout, sizeof(timeout));
    std::string pending;
    char buf[8192];
    while (true) {
        int n = recv(client, buf, sizeof(buf), 0);
        if (n <= 0) break;
        pending.append(buf, n);
        if (pending.size() > 65536) break;
        size_t end;
        while ((end = pending.find('\n')) != std::string::npos) {
            try {
                if (!sendLine(client, dispatch(predictor, Json::parse(pending.substr(0,end))).dump())) return 1;
            } catch (const std::exception&) {
                if (!sendLine(client, R"({"error":"Invalid request"})")) return 1;
            }
            pending.erase(0,end+1);
        }
    }
    closesocket(client);
    WSACleanup();
    return 0;
}
