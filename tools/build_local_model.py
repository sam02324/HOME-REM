"""Build Jarvis's CPU-only Android model engine from a pinned llama.cpp archive."""

import argparse
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
from urllib.request import urlopen

TAG = "b5662"
SHA256 = "e1277175e5851f01b03a403275aaf27f762db54124f604d644bc56aca37184d9"
ROOT = Path(__file__).resolve().parents[1]


def main():
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument("--ndk", type=Path, required=True)
    args.add_argument("--cmake", default="cmake")
    args.add_argument("--ninja", default="ninja")
    args.add_argument("--abi", action="append", choices=("arm64-v8a", "x86_64"))
    args.add_argument("--cache", type=Path, default=ROOT / "app/build/llm-work")
    args = args.parse_args()

    cache = args.cache.resolve()
    cache.mkdir(parents=True, exist_ok=True)
    archive = cache / f"llama-{TAG}.tar.gz"
    if not archive.exists():
        part = archive.with_suffix(".part")
        with urlopen(f"https://codeload.github.com/ggml-org/llama.cpp/tar.gz/refs/tags/{TAG}", timeout=45) as src:
            with part.open("wb") as dest:
                shutil.copyfileobj(src, dest)
        part.replace(archive)
    with archive.open("rb") as src:
        checksum = hashlib.file_digest(src, "sha256").hexdigest()
    if checksum != SHA256:
        raise RuntimeError("Unexpected llama.cpp source checksum")

    source = cache / f"llama.cpp-{TAG}"
    if not (source / "CMakeLists.txt").exists():
        with tarfile.open(archive) as bundle:
            bundle.extractall(cache, filter="data")
    toolchain = args.ndk / "build/cmake/android.toolchain.cmake"
    if not toolchain.is_file():
        raise RuntimeError("Android NDK toolchain file not found")
    strip_name = "llvm-strip.exe" if os.name == "nt" else "llvm-strip"
    strip = next((args.ndk / "toolchains/llvm/prebuilt").glob(f"*/bin/{strip_name}"))
    for abi in args.abi or ["arm64-v8a"]:
        build = cache / f"jarvis-{abi}"
        subprocess.run([
            args.cmake, "-S", str(ROOT / "app/src/main/cpp"), "-B", str(build), "-G", "Ninja",
            "-DCMAKE_BUILD_TYPE=Release", f"-DCMAKE_MAKE_PROGRAM={args.ninja}",
            f"-DCMAKE_TOOLCHAIN_FILE={toolchain.resolve()}", f"-DANDROID_ABI={abi}",
            "-DANDROID_PLATFORM=android-23", "-DANDROID_STL=c++_static", f"-DLLAMA_SOURCE_DIR={source}",
        ], check=True)
        subprocess.run([args.cmake, "--build", str(build), "--target", "jarvis_llm", "--parallel", str(min(4, os.cpu_count() or 2))], check=True)
        output = ROOT / "app/build/generated/llm-jni" / abi / "libjarvis_llm.so"
        output.parent.mkdir(parents=True, exist_ok=True)
        subprocess.run([str(strip), "--strip-unneeded", "-o", str(output), str(build / "libjarvis_llm.so")], check=True)
        print(f"Built {output}", flush=True)


if __name__ == "__main__":
    main()
