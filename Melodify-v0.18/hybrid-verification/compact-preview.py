"""Lossless preview APK repack. Align and sign the resulting APK before use."""
from pathlib import Path
import re
import sys
from zipfile import ZIP_DEFLATED, ZIP_STORED, ZipFile

dex = re.compile(r"classes(?:[0-9]+)?\.dex\Z")
signature = re.compile(r"META-INF/(?:MANIFEST\.MF|[^/]+\.(?:SF|RSA|DSA|EC)|SIG-[^/]+)\Z", re.I)

def payload(archive):
    return {e.filename: (e.file_size, e.CRC) for e in archive.infolist() if not signature.fullmatch(e.filename)}

def compact(original, output):
    with ZipFile(original) as src, ZipFile(output, "w", allowZip64=False) as dst:
        for entry in src.infolist():
            if signature.fullmatch(entry.filename):
                continue
            compression = ZIP_DEFLATED if dex.fullmatch(entry.filename) else entry.compress_type
            dst.writestr(entry.filename, src.read(entry), compress_type=compression, compresslevel=6)
    with ZipFile(original) as src, ZipFile(output) as dst:
        assert payload(src) == payload(dst), "APK contents changed"
        assert dst.testzip() is None, "Invalid ZIP entry"
        for e in dst.infolist():
            if e.filename == "resources.arsc" or e.filename.startswith("lib/"):
                assert e.compress_type == ZIP_STORED, e.filename

if __name__ == "__main__":
    if len(sys.argv) == 4 and sys.argv[1] == "--compare":
        with ZipFile(sys.argv[2]) as original, ZipFile(sys.argv[3]) as compacted:
            assert payload(original) == payload(compacted), "APK contents changed"
            for name in payload(original):
                assert original.read(name) == compacted.read(name), name
        sys.exit(0)
    pack, output = sys.argv[1:]
    assert Path(pack).resolve() != Path(output).resolve(), "Use a distinct output file"
    compact(pack, output)
