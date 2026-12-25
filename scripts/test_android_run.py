"""Windows integration smoke. Requires Rust, Node and unused port 8081.

Uses real core-server and npx with local Expo and ADB test doubles. Pass a serial to use real ADB.
"""
import json
import os
from pathlib import Path
import secrets
import socket
import subprocess
import sys
import tempfile
import time
import urllib.request

binary = Path(sys.argv[1]).resolve()
serial = sys.argv[2] if len(sys.argv) > 2 else "emulator-5554"
token = secrets.token_hex(32)
with socket.socket() as sock:
    sock.bind(("127.0.0.1", 8081))

with tempfile.TemporaryDirectory() as path:
    root = Path(path)
    (root / "package.json").write_text(json.dumps({"name":"run-test", "dependencies":{"expo":"1.0.0"}}))
    expo = root / "node_modules/expo"
    expo.mkdir(parents=True)
    (expo / "package.json").write_text('{"name":"expo","version":"1.0.0","bin":"cli.js"}')
    shims = root / "node_modules/.bin"
    shims.mkdir()
    (shims / "expo.cmd").write_text('@node "%~dp0..\\expo\\cli.js" %*\n')
    (expo / "cli.js").write_text(r"""
const fs = require("fs");
const args = process.argv.slice(2);
const log = line => fs.appendFileSync("events.txt", line + "\n");
log(args.join(" "));
if (args[0] === "start") {
  setTimeout(() => require("http").createServer((req,res) => {
    if (req.url !== "/status") throw Error(req.url);
    res.setHeader("X-React-Native-Project-Root", encodeURI(process.cwd()));
    log("ready");
    res.end("packager-status:running");
  }).listen(8081, "127.0.0.1"), 1200);
}
""")
    env = dict(os.environ, NATIVECORE_SESSION_TOKEN=token, npm_config_offline="true")
    if len(sys.argv) == 2:
        tools = root / "platform-tools"
        tools.mkdir()
        stub = root / "adb.rs"
        stub.write_text("""
fn main() {
    let args: Vec<_> = std::env::args().skip(1).collect();
    assert_eq!(args, ["-s", "emulator-5554", "reverse", "tcp:8081", "tcp:8081"]);
    let file = std::env::var("TEST_REVERSE").unwrap();
    let mut events = std::fs::read_to_string(&file).unwrap_or_default();
    events.push('1');
    std::fs::write(file, events).unwrap();
}
""")
        subprocess.run(["rustc", stub, "-o", tools / "adb.exe"], check=True)
        env.update(ANDROID_HOME=path, TEST_REVERSE=str(root / "reverse.txt"))
    with subprocess.Popen([binary, str(os.getpid())], env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE) as proc:
        port = int(proc.stdout.readline())

        def call(endpoint, body=None):
            payload = json.dumps(body).encode() if body is not None else None
            request = urllib.request.Request(f"http://127.0.0.1:{port}/{endpoint}", payload,
                {"Authorization":"Bearer " + token, "Content-Type":"application/json"})
            try:
                with urllib.request.urlopen(request, timeout=100) as response:
                    return json.load(response)
            except urllib.error.HTTPError as e:
                raise RuntimeError(e.read().decode()) from e

        try:
            assert call("workspace", {"path":path})["expo"]
            assert not call("metro/status")["running"]
            for count in (1, 2):
                call("rn/action", {"action":"run_android", "serial":serial})
                assert call("metro/status")["running"]
                for _ in range(300):
                    events = (root / "events.txt").read_text().splitlines()
                    if events.count(f"run:android --device {serial} --no-bundler") == count:
                        break
                    time.sleep(.1)
                else:
                    raise AssertionError(events)
                assert events[:2] == ["start --max-workers 2 --port 8081", "ready"], events
                assert events.count(events[0]) == 1
                time.sleep(1)
            if len(sys.argv) == 2:
                assert (root / "reverse.txt").read_text() == "11"
            print("Cold start, readiness, serial targeting and reuse passed", events)
        finally:
            try:
                call("metro/stop", {})
            finally:
                proc.stdin.close()
