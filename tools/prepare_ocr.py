"""Prepare verified ARM64 OCR binaries and offline models. No runtime downloads."""
import hashlib
from pathlib import Path
import shutil
import sys
import urllib.request
import zipfile

CACHE = Path(__file__).resolve().parents[1] / "build" / "dependencies"
AAR = "tesseract4android-4.9.0.aar"
TESS = "https://jitpack.io/cz/adaptech/tesseract4android/tesseract4android/4.9.0/"
DATA = "https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/4.1.0/"
NATIVE = ("libjpeg.so", "libpngx.so", "libleptonica.so", "libtesseract.so")
MODELS = {
    "chi_sim.traineddata": "a5fcb6f0db1e1d6d8522f39db4e848f05984669172e584e8d76b6b3141e1f730",
    "eng.traineddata": "7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2",
}


def verified(url, name, expected):
    target = CACHE / name
    if not target.is_file():
        partial = target.with_suffix(".download")
        try:
            with urllib.request.urlopen(url + name, timeout=60) as incoming, partial.open("wb") as out:
                shutil.copyfileobj(incoming, out)
            if hashlib.sha256(partial.read_bytes()).hexdigest() != expected:
                raise SystemExit(f"OCR download checksum mismatch: {name}")
            partial.replace(target)
        finally:
            partial.unlink(missing_ok=True)
    if hashlib.sha256(target.read_bytes()).hexdigest() != expected:
        raise SystemExit(f"OCR cache checksum mismatch: {target}")
    return target


def main(output):
    CACHE.mkdir(parents=True, exist_ok=True)
    archive = verified(TESS, AAR, "bce5d6413a1a5ae3d7240033fbbc851ba3217d0a08d9769400e17a077f42cb2a")
    with zipfile.ZipFile(archive) as aar:
        aar.extract("classes.jar", output)
        for lib in NATIVE:
            aar.extract("jni/arm64-v8a/" + lib, output)
    for name, digest in MODELS.items():
        shutil.copyfile(verified(DATA, name, digest), output / name)
    print("    Tesseract4Android 4.9.0, tessdata_fast 4.1.0 verified (chi_sim + eng)")


if __name__ == "__main__":
    main(Path(sys.argv[1]))
