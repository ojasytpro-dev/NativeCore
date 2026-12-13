"""CPU trainer. Use Python 3.12+, torch and onnx with a directory of licensed TS/TSX sources."""
import argparse
from collections import Counter
import json
from pathlib import Path
import re
import string
import random
import zipfile
from functools import lru_cache

import torch
from torch import nn

# Keep the lexer and longest-match continuation convention in sync with ts_tokenizer.cpp.
LEX = re.compile(r'[a-zA-Z_$0-9]+|[!-~]')
BASE = """View Text Image Pressable ScrollView SafeAreaView TouchableOpacity StyleSheet
FlatList TextInput Button ActivityIndicator useState useEffect useCallback useMemo useRef
useContext useRouter useNavigation useColorScheme style className onPress onChangeText
onLayout children source data renderItem keyExtractor flex backgroundColor color padding
margin alignItems justifyContent react native import export default from function const
let return async await interface type string boolean number null undefined true false""".split()
SKIP = {"node_modules", "build", "dist", "coverage", "vendor", "generated"}
WINDOW = 32


def pieces(word, ids):
    if word in ids:
        return [ids[word]]
    if len(word) > 64:
        return [1]
    result = []
    start = 0
    while start < len(word):
        for end in range(len(word), start, -1):
            key = ("" if not start else "##") + word[start:end]
            if key in ids:
                result.append(ids[key])
                start = end
                break
        else:
            return [1]
    return result


class NextSymbol(nn.Module):
    def __init__(self, size):
        super().__init__()
        self.embedding = nn.Embedding(size, 64)
        self.gru = nn.GRU(64, 64, num_layers=2, batch_first=True)
        self.head = nn.Linear(64, size)

    def forward(self, tokens):
        # Limit recurrent work to the trained span even with a longer IPC context.
        _, state = self.gru(self.embedding(tokens[:, -WINDOW:]))
        return self.head(state[-1])


def sources(root):
    """Read local trees or source archives without extracting or running project code."""
    extensions = (".ts", ".tsx", ".js", ".jsx")
    if root.is_file():
        with zipfile.ZipFile(root) as archive:
            for entry in archive.infolist():
                parts = entry.filename.split("/")
                if (entry.filename.endswith(extensions) and entry.file_size <= 2_000_000
                        and not any(x in SKIP or x == "baselines" or x.startswith(".") for x in parts)):
                    yield entry.filename, archive.read(entry).decode("utf8", errors="replace")
    else:
        for folder, dirs, files in root.walk():
            dirs[:] = sorted(d for d in dirs if not d.startswith(".") and d not in SKIP
                             and not (folder / d).is_junction())
            for name in sorted(files):
                path = folder / name
                if name.endswith(extensions) and not path.is_symlink() and path.stat().st_size <= 2_000_000:
                    yield str(path.relative_to(root)), path.read_text("utf8", errors="replace")


def words(text):
    # Ignore full comment lines and copyright headers in the training corpus.
    return LEX.findall("\\n".join(line for line in text.splitlines()
                                 if not line.lstrip().startswith(("//", "/*", "*"))))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path, nargs="+")
    parser.add_argument("--out", type=Path, default=Path("nativecore-engine/models"))
    parser.add_argument("--epochs", type=int, default=2)
    parser.add_argument("--vocab-size", type=int, default=3072)
    parser.add_argument("--samples", type=int, default=60000, help="Maximum training examples per source")
    args = parser.parse_args()
    if args.epochs < 1 or args.vocab_size < 256 or args.samples < 1:
        parser.error("Provide positive epochs and samples and at least 256 vocabulary slots")
    torch.manual_seed(42)
    torch.set_num_threads(2)
    rng = random.Random(42)
    counts = Counter()
    splits = []
    for root in args.source:
        held_out = set()
        files = 0
        for name, text in sources(root):
            files += 1
            if files > 1 and rng.random() < .05:
                held_out.add(name)
            else:
                counts.update(words(text))
        splits.append(held_out)
        print(root, "files", files, "held out", len(held_out), flush=True)
    vocab = ["[PAD]", "[UNK]", *BASE, *string.printable[:94]]
    vocab += ["##" + c for c in string.ascii_letters + string.digits + "_$"]
    vocab += [w for w, n in counts.most_common() if n >= 2 and len(w) <= 64]
    vocab = list(dict.fromkeys(vocab))[:args.vocab_size]
    ids = {word: i for i, word in enumerate(vocab)}

    @lru_cache(maxsize=32768)
    def encode(word):
        return pieces(word, ids)

    train, test = [], []
    for root, held_out in zip(args.source, splits):
        # Uniform reservoir sampling across each repository balances the two domains.
        reservoirs = [[], []]
        totals = [0, 0]
        for name, text in sources(root):
            split = int(name in held_out)
            pool = reservoirs[split]
            limit = 3000 if split else args.samples
            seq = []
            for word in words(text):
                target = ids.get(word)
                if target and len(seq) >= WINDOW and (word[0].isalpha() or word[0] in "_$"):
                    totals[split] += 1
                    pos = len(pool) if len(pool) < limit else rng.randrange(totals[split])
                    if pos < limit:
                        row = seq[-WINDOW:] + [target]
                        if pos == len(pool):
                            pool.append(row)
                        else:
                            pool[pos] = row
                seq.extend(encode(word))
        train.extend(reservoirs[0])
        test.extend(reservoirs[1])
        print(root, "eligible", totals, "sampled", list(map(len, reservoirs)), flush=True)
    if not train:
        parser.error("No usable training windows")
    data = torch.tensor(train)
    model = NextSymbol(len(vocab))
    opt = torch.optim.AdamW(model.parameters(), lr=0.003)
    for epoch in range(args.epochs):
        model.train()
        for step, batch in enumerate(torch.randperm(len(train)).split(256)):
            rows = data[batch]
            loss = nn.functional.cross_entropy(model(rows[:, :-1]), rows[:, -1])
            opt.zero_grad()
            loss.backward()
            opt.step()
            if step % 100 == 0:
                print("epoch", epoch + 1, "batch", step, "loss", round(loss.item(), 3), flush=True)
        model.eval()
        if test:
            with torch.no_grad():
                hits = []
                for rows in torch.tensor(test).split(256):
                    top = model(rows[:, :-1]).topk(8).indices
                    hits.append(top == rows[:, -1:])
                hits = torch.cat(hits)
                print("Held-out top-1/top-8", hits[:, 0].float().mean().item(),
                      hits.any(1).float().mean().item(), flush=True)
    args.out.mkdir(parents=True, exist_ok=True)
    model.eval()
    torch.onnx.export(model, torch.ones((1, WINDOW), dtype=torch.long),
                      str(args.out / "rn_intellisense.onnx"), dynamo=False, opset_version=17,
                      input_names=["tokens"], output_names=["logits"],
                      dynamic_axes={"tokens": {1: "length"}})
    (args.out / "rn_vocab.json").write_text(json.dumps(vocab, indent=2), "utf8")


if __name__ == "__main__":
    main()
