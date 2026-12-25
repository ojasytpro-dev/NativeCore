"""Probe staged vtsls against an existing RN workspace without writing source files."""
import json
import os
from pathlib import Path
import subprocess
import sys
import time

root = Path(sys.argv[1]).resolve()
home = Path(Path("build/nativecore-platform.path").read_text(encoding="utf-8-sig").strip()) / "plugins/ide-platform/native"
uri = (root / "src/app/index.tsx").as_uri()
tailwind = "--tailwind" in sys.argv
settings = {"inlayHints": {"parameterNames": {"enabled": "all"}, "variableTypes": {"enabled": True},
                           "functionLikeReturnTypes": {"enabled": True}},
    "tsserver": {"useSyntaxServer": "never", "useSeparateSyntaxServer": False, "maxTsServerMemory": 4096},
    "suggest": {"autoImports": True, "enabled": True, "includeCompletionsForImportStatements": True,
                "completeFunctionCalls": True},
    "preferences": {"includePackageJsonAutoImports": "on", "preferTypeOnlyAutoImports": True},
    "autoClosingTags": False,
}
config = {
    "tailwindCSS": {"classAttributes": ["class", "className"], "suggestions": True, "colorDecorators": True},
    "editor": {"tabSize": 2},
    "typescript": settings,
    "javascript": {"suggest": settings["suggest"], "preferences": {"includePackageJsonAutoImports": "on"}},
    "js/ts": {"implicitProjectConfig": {"checkJs": True}},
    "vtsls": {"autoUseWorkspaceTsdk": True, "experimental": {"completion": {"enableServerSideFuzzyMatch": True}}},
}


diagnostics = {}


def send(**body):
    data = json.dumps(dict(jsonrpc="2.0", **body)).encode()
    server.stdin.write(f"Content-Length: {len(data)}\r\n\r\n".encode() + data)
    server.stdin.flush()


def request(number, method, params):
    send(id=number, method=method, params=params)
    while True:
        length = 0
        while (line := server.stdout.readline()) != b"\r\n":
            if not line:
                raise RuntimeError("Language server closed")
            if line.lower().startswith(b"content-length:"):
                length = int(line.split(b":")[1])
        message = json.loads(server.stdout.read(length))
        if message.get("method") == "textDocument/publishDiagnostics":
            diagnostics[message["params"]["uri"].lower()] = message["params"]["diagnostics"]
        if "method" in message and "id" in message:
            result = None
            if message["method"] == "workspace/configuration":
                result = [config.get(item["section"]) if item.get("section") else config
                          for item in message["params"]["items"]]
            send(id=message["id"], result=result)
        elif message.get("id") == number:
            if "error" in message:
                raise RuntimeError(message["error"])
            return message["result"]


with subprocess.Popen([home/"core-server.exe", "--lsp", str(os.getpid()), home/"node/node.exe",
                       home/("tailwind/bin/tailwindcss-language-server" if tailwind else "node_modules/@vtsls/language-server/bin/vtsls.js")],
                      cwd=root, stdin=subprocess.PIPE, stdout=subprocess.PIPE) as server:
    try:
        request(1, "initialize", dict(workspaceFolders=[dict(uri=root.as_uri(),name=root.name)],processId=os.getpid(), rootUri=root.as_uri(), capabilities={
            "workspace": {"configuration": True}, "textDocument": {"publishDiagnostics": {"relatedInformation": True}, "codeAction":{"codeActionLiteralSupport":{"codeActionKind":{"valueSet":["quickfix"]}}},"completion": {"completionItem": {
                "snippetSupport": True, "resolveSupport": {"properties": ["additionalTextEdits"]}}}}}))
        send(method="initialized", params={})
        if tailwind:
            text = 'const element = <View className="px-" />;'
            send(method="textDocument/didOpen", params={"textDocument": dict(uri=uri, languageId="typescriptreact",
                                                                              version=1, text=text)})
            for i in range(12):
                result = request(20+i, "textDocument/completion", {"textDocument": {"uri":uri},
                    "position":{"line":0,"character":text.index('px-')+3},"context":{"triggerKind":1}})
                items = result.get("items",[]) if isinstance(result,dict) else result
                choice = next((x for x in items or [] if x["label"]=="px-4"),None)
                if choice:
                    detail = request(40, "completionItem/resolve", choice)
                    assert detail.get("detail") or detail.get("documentation"), detail
                    print("NativeWind px-4 resolved", str(detail.get("detail"))[:150])
                    break
                time.sleep(1)
            else:
                raise AssertionError("No NativeWind utilities")
            sys.exit()
        text = """import { TextInput } from 'react-native';
const element = <TextInput />;
const other = <FlatLis />;
const input = <TextInput keyboardType="" />;
function twice(value: number) { return value * 2 }
const answer = twice(21);"""
        send(method="textDocument/didOpen", params={"textDocument": dict(uri=uri, languageId="typescriptreact",
                                                                          version=1, text=text)})
        for i in range(5):
            line = 1 if i == 0 else 2
            result = request(i+2, "textDocument/completion", {
                "textDocument": {"uri": uri}, "position": {"line": line, "character": text.splitlines()[line].index("/") - (line==2)},
                "context": {"triggerKind": 1}})
            items = result.get("items", []) if isinstance(result, dict) else result
            labels = {x["label"].rstrip("?"): x for x in items or []}
            print(len(labels), "candidates")
            if i == 0:
                assert {"style", "onLayout", "keyboardType", "onChangeText"} <= labels.keys()
            elif "FlatList" in labels:
                item = request(10, "completionItem/resolve", labels["FlatList"])
                assert "react-native" in str(item.get("additionalTextEdits")), item
                print("TSX props and resolved auto-import passed")
                break
            time.sleep(1)
        else:
            raise AssertionError("Missing auto-import")
        doc = {"uri":uri}
        pos = {"line":3,"character":text.splitlines()[3].index('""')+1}
        result = request(12,"textDocument/completion",{"textDocument":doc,"position":pos,"context":{"triggerKind":1}})
        assert "email-address" in str(result)
        assert request(13,"textDocument/hover",dict(textDocument=doc,position=dict(line=5,character=16)))
        assert request(14,"textDocument/signatureHelp",dict(textDocument=doc,position=dict(line=5,character=21)))
        assert request(19,"textDocument/definition",dict(textDocument=doc,position=dict(line=5,character=16)))
        assert request(15,"textDocument/documentSymbol",dict(textDocument=doc))
        assert request(16,"workspace/symbol",dict(query="twice"))
        assert request(17,"textDocument/inlayHint",dict(textDocument=doc,range=dict(
            start=dict(line=0,character=0),end=dict(line=5,character=25))))
        send(method="textDocument/didChange", params={
            "textDocument":dict(uri=uri,version=2),
            "contentChanges":[{"range":{"start":{"line":2,"character":22},"end":{"line":2,"character":22}},
                               "text":"t"}]})
        send(method="textDocument/didSave", params={"textDocument":doc})
        for i in range(12):
            time.sleep(.5)
            request(50+i,"textDocument/hover",dict(textDocument=doc,position=dict(line=2,character=17)))
            problem = next((entry for batch in diagnostics.values() for entry in batch
                            if "FlatList" in entry["message"]), None)
            if problem:
                break
        assert problem, str(diagnostics)[:300]
        actions = request(70, "textDocument/codeAction",dict(textDocument=doc,range=problem["range"],
            context={"diagnostics":[problem],"only":["quickfix"]}))
        assert any("import" in a["title"].lower() for a in actions), str(actions)[:300]
        print("Incremental change, diagnostic and missing import quick fix passed")
        send(method="textDocument/didClose",params={"textDocument":doc})
        print("Union, hover, signature, symbols and inlay hints passed")
    finally:
        if server.poll() is None:
            request(11, "shutdown", None)
            send(method="exit", params=None)
