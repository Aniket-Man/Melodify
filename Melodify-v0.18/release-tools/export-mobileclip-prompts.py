"""One-time build preparation for MobileCLIP2-S0; no app runtime text encoder."""
import base64
import hashlib
import json
import pathlib
import tempfile
import urllib.request
import numpy as np
import onnxruntime as ort
from tokenizers import Tokenizer

REV = "9971c65bae8897db04f882b936a382226caf84b5"
BASE = "https://huggingface.co/AX1Y2JP/MobileCLIP2-S0-ONNX/resolve/" + REV + "/"
TEXT_SHA = "acc13bc3824eea6ec0ae56d6ec3b8ba910d05aba8e54b61da19994f0016dcf52"
PROMPTS = [
    ("performance", "a cinematic music video of an energetic dance performance"),
    ("closeup", "an expressive close-up of a singer performing a song"),
    ("scenic", "a beautiful cinematic landscape shot in a music video"),
    ("credits", "a video opening title card with text and credits"),
    ("empty", "a blank black screen with no visible subject"),
    ("blurred", "a severely blurred low quality unfocused video frame"),
    ("test_person", "a photograph of an astronaut wearing a space suit"),
    ("test_cat", "a photograph of a domestic cat"),
]

def download(name, directory, max_bytes, expected=None):
    path = directory / name.replace("/", "_")
    digest = hashlib.sha256()
    size = 0
    with urllib.request.urlopen(BASE + name, timeout=90) as src, path.open("wb") as out:
        while chunk := src.read(1024 * 1024):
            size += len(chunk)
            if size > max_bytes:
                raise ValueError(f"{name} exceeds bound")
            digest.update(chunk)
            out.write(chunk)
    print("MOBILECLIP_SOURCE", name, digest.hexdigest(), size, flush=True)
    if expected and digest.hexdigest() != expected:
        raise ValueError(f"SHA256 mismatch for {name}")
    return path

def main():
    with tempfile.TemporaryDirectory() as temp:
        directory = pathlib.Path(temp)
        text = download("onnx/text_model.onnx", directory, 280*1024*1024, TEXT_SHA)
        tokenizer_path = download("tokenizer.json", directory, 3*1024*1024)
        license_path = download("LICENSE", directory, 32768)
        tokenizer = Tokenizer.from_file(str(tokenizer_path))
        # OpenCLIP pads with zero, not EOT. Preserve start/end tokens.
        tokenizer.enable_truncation(max_length=77)
        tokenizer.enable_padding(length=77, pad_id=0, pad_token="!")
        opts = ort.SessionOptions()
        opts.intra_op_num_threads = 2
        opts.inter_op_num_threads = 1
        session = ort.InferenceSession(str(text), sess_options=opts, providers=["CPUExecutionProvider"])
        rows = []
        for key, phrase in PROMPTS:
            ids = tokenizer.encode(phrase).ids
            assert len(ids)==77 and ids[0]==49406 and 49407 in ids and ids[-1]==0
            data = session.run(None, {session.get_inputs()[0].name: np.array([ids],dtype=np.int64)})[0]
            data = np.asarray(data, dtype=np.float32).reshape(-1)
            assert data.shape==(512,) and np.isfinite(data).all()
            data = (data / np.linalg.norm(data)).astype("<f4")
            content = base64.b64encode(data.tobytes()).decode("ascii")
            rows.append({"key":key,"phrase":phrase,"vector":content})
            print("MOBILECLIP_VECTOR",key,content,flush=True)
        result = {"revision":REV,"textSha256":TEXT_SHA,"dimension":512,"prompts":rows}
        content = json.dumps(result, separators=(",",":"), ensure_ascii=True).encode("utf-8")
        print("MOBILECLIP_EMBEDDINGS_SHA256",hashlib.sha256(content).hexdigest(),flush=True)
        pathlib.Path("mobileclip-prompts.json").write_bytes(content)
        print("MOBILECLIP_LICENSE",base64.b64encode(license_path.read_bytes()).decode("ascii"),flush=True)
if __name__ == "__main__":
    main()
