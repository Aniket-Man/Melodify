"""Download reviewed model files from pinned public repositories for local smoke testing."""
import hashlib, json, pathlib, re, subprocess, sys
from concurrent.futures import ThreadPoolExecutor
from urllib.parse import quote
PACKS = {
    "edge-reference": ("Oomni/mithi-v1-edge", "7daa03162a35644293950c8db367d9690e9552ee", "?recursive=true", {
        "run.py", "config.json", "LICENSE", "decoder.safetensors", "writer.safetensors", "voices.safetensors",
        "indic_encoder/config.json", "indic_encoder/model.safetensors", "indic_encoder/old2new.npy", "indic_encoder/spiece.model",
    }),
    "edge": ("Oomni/mithi-v1-edge", "7daa03162a35644293950c8db367d9690e9552ee", "/onnx", None),
    "indic": ("naklitechie/indictrans2-en-indic-dist-200M-ONNX-int8", "e88c4f837dfbf2abecf239b5c89169dfa31580bb", "", {
        "encoder_model.onnx", "decoder_model.onnx", "decoder_with_past_model.onnx",
        "dict.SRC.json", "dict.TGT.json", "model.SRC", "model.TGT", "config.json", "generation_config.json",
        "LICENSE", "NOTICE.md",
    }),
}

def retrieve(url, output):
    subprocess.run(["curl", "--fail", "--silent", "--show-error", "--location",
                    "--proto", "=https", "--proto-redir", "=https", "--max-time", "140",
                    "--retry", "1", url, "-o", str(output)], check=True)

def verify(file, entry):
    if not file.is_file() or file.stat().st_size != entry["size"]:
        return False
    oid = entry.get("lfs", {}).get("oid")
    with file.open("rb") as src:
        if oid:
            return hashlib.file_digest(src, "sha256").hexdigest() == oid
        h = hashlib.sha1(f"blob {entry['size']}\0".encode())
        for block in iter(lambda: src.read(1024 * 1024), b""):
            h.update(block)
        return h.hexdigest() == entry["oid"]

def pack(name, directory):
    repo, rev, subdir, allow = PACKS[name]
    root = directory / name
    root.mkdir(parents=True, exist_ok=True)
    tree = root / "inventory.json"
    retrieve(f"https://huggingface.co/api/models/{repo}/tree/{rev}{subdir}", tree)
    entries = [x for x in json.loads(tree.read_text()) if x["type"] == "file"
               and (allow is None or x["path"] in allow)]
    if allow is not None and {x["path"] for x in entries} != allow:
        raise ValueError("Pack assets are missing")
    if allow is None and not {"onnx/mithi.json", "onnx/voices.json", "onnx/decoder.onnx.gz"} <= {x["path"] for x in entries}:
        raise ValueError("Edge export assets are missing")
    def one(entry):
        path = entry["path"]
        if not re.fullmatch(r"(?:(?:onnx|indic_encoder)/)?[a-zA-Z0-9_.-]+", path) or pathlib.PurePosixPath(path).name in (".", ".."):
            raise ValueError("Unsafe asset path")
        dest = root / path
        dest.parent.mkdir(exist_ok=True, parents=True)
        if verify(dest, entry):
            return entry["size"]
        tmp = dest.with_suffix(dest.suffix + ".part")
        try:
            retrieve(f"https://huggingface.co/{repo}/resolve/{rev}/{quote(path)}", tmp)
            if not verify(tmp, entry):
                raise ValueError(f"Size/hash mismatch: {path}")
            tmp.replace(dest)
            return entry["size"]
        finally:
            tmp.unlink(missing_ok=True)
    with ThreadPoolExecutor(max_workers=4) as threads:
        total = sum(threads.map(one, entries))
    print(f"{name}: {len(entries)} verified files, {total:,} bytes", flush=True)


def edge_vocab(directory):
    """Stage just the pronunciation vocabulary from the released demo (never execute it)."""
    import tempfile, zipfile
    revision = "dcdf741ae787846167245e7b6e78cc39735f689f"
    digest = "31372ac7e714a9acc65cc2401cef6da96f0e8f8e78371bb41637c65e4479ef1b"
    directory.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as tmp:
        path = pathlib.Path(tmp) / "frontend.zip"
        retrieve(f"https://huggingface.co/spaces/Oomni/mithi-v1-edge-demo/resolve/{revision}/mithi_py.zip", path)
        with path.open("rb") as stream:
            if hashlib.file_digest(stream, "sha256").hexdigest() != digest:
                raise ValueError("Mithi frontend checksum mismatch")
        with zipfile.ZipFile(path) as archive:
            payload = archive.read("mithi_tts/vocab.json")
        vocab = json.loads(payload)
        if vocab.get(" ") != 16 or vocab.get(".") != 4:
            raise ValueError("Unexpected Mithi phoneme vocabulary")
        (directory / "mithi-phone-vocab.json").write_bytes(payload)

    # The browser phonemizer is used only as a separate QA component, not shipped.
    allowed = {"espeak_g2p.mjs", "vendor/espeak/espeak-ng.js", "vendor/espeak/espeak-ng.data"}
    temp = directory / "espeak-web-tree.json"
    retrieve(f"https://huggingface.co/api/spaces/Oomni/mithi-v1-edge-demo/tree/{revision}?recursive=true", temp)
    entries = {entry["path"]:entry for entry in json.loads(temp.read_text()) if entry["path"] in allowed}
    if entries.keys() != allowed:
        raise ValueError("Incomplete pinned pronunciation assets")
    for path, entry in entries.items():
        dest = directory / "espeak-web" / path
        dest.parent.mkdir(parents=True, exist_ok=True)
        retrieve(f"https://huggingface.co/spaces/Oomni/mithi-v1-edge-demo/resolve/{revision}/{path}", dest)
        if not verify(dest, entry):
            raise ValueError(f"Pronunciation asset checksum mismatch: {path}")
    temp.unlink()


if __name__ == "__main__":
    if len(sys.argv) == 3 and sys.argv[1] == "edge-vocab":
        edge_vocab(pathlib.Path(sys.argv[2]))
        raise SystemExit(0)
    if len(sys.argv) != 3 or sys.argv[1] not in PACKS:
        raise SystemExit("Usage: python fetch_probe.py {indic|edge|edge-reference} OUTPUT_FOLDER")
    pack(sys.argv[1], pathlib.Path(sys.argv[2]))
