"""Exercise both IPC operations, the workspace index and warm latency on Windows."""
import argparse
import json
from pathlib import Path
import socket
import statistics
import subprocess
import tempfile
import time
import uuid


def check(exe, models, workspace, neural):
    with subprocess.Popen([exe, models, workspace], stdin=subprocess.PIPE,
                          stdout=subprocess.PIPE, text=True) as child:
        token = str(uuid.uuid4())
        child.stdin.write(token + "\n")
        child.stdin.flush()
        port = int(child.stdout.readline())
        with socket.create_connection(("127.0.0.1", port), timeout=5) as client:
            client.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            client.sendall(token.encode())
            with client.makefile("rb") as stream:
                assert stream.readline() == b"ready\n"

                def call(**params):
                    client.sendall(json.dumps(params).encode() + b"\n")
                    reply = json.loads(stream.readline())
                    assert reply["neural"] == neural, reply
                    return reply

                for _ in range(50):
                    reply = call(method="score_candidates", context_tokens=["<", "LocalCard"],
                                 candidate_labels=["customProp", "customProp?", "ignoredProp"])
                    if reply["scores"]["customProp"] > .3:
                        break
                    time.sleep(.02)
                assert reply["scores"]["customProp"] > reply["scores"]["ignoredProp"]
                assert reply["scores"]["customProp"] == reply["scores"]["customProp?"]
                # The short list must retain the exact blended probabilities,
                # including project-only symbols and optional vtsls props.
                for context in (["<", "LocalCard"], ["<", "View"], ["React", "."]):
                    ranked = call(method="predict_next", context_tokens=context, top_k=3)["items"]
                    scores = call(method="score_candidates", context_tokens=context,
                                  candidate_labels=[label for label, _ in ranked])["scores"]
                    assert all(abs(scores[label] - prob) < 1e-7 for label, prob in ranked)
                timings, wall = [], []
                for i in range(300):
                    start = time.perf_counter_ns()
                    reply = call(method="predict_next", source="const x = useState(0);\n" * 16 + "<View ")
                    wall.append((time.perf_counter_ns() - start)/1000)
                    items = reply["items"]
                    assert 0 < len(items) <= 8
                    assert all(0 <= p <= 1 for _, p in items)
                    assert items == sorted(items, key=lambda item: -item[1])
                    if not neural:
                        assert items[0][0] == "style"
                    timings.append(reply["inference_us"])
                print("ONNX" if neural else "Markov", port, "microseconds")
                for name, data in [("native", timings), ("round trip", wall)]:
                    print(name, "median", statistics.median(data), "p95", sorted(data)[284], "max", max(data))
                assert sorted(timings)[284] < 5000
        assert child.wait(timeout=5) == 0


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--exe", type=Path, default=Path("nativecore-engine/build/nativecore-predictor.exe"))
    parser.add_argument("--models", type=Path)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as temp:
        root = Path(temp)
        (root / "test.tsx").write_text("<LocalCard customProp />\n" * 8)
        (root / "node_modules").mkdir()
        (root / "node_modules/noise.tsx").write_text("<LocalCard ignoredProp />\n" * 100)
        check(args.exe, root, root, False)
        if args.models:
            check(args.exe, args.models, root, True)
