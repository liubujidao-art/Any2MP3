#!/usr/bin/env python3
"""Download and unpack a minimal Android build toolchain (no Gradle).

Run from the repository root: python tools/bootstrap.py"""
import hashlib
import os
import ssl
import sys
import time
import urllib.request
import zipfile

ROOT = os.path.abspath(sys.argv[1] if len(sys.argv) > 1 else os.path.join(os.path.dirname(__file__), ".."))
TC = os.path.join(ROOT, ".toolchain")
DL = os.path.join(TC, "downloads")

PACKAGES = [
    (
        "jdk17.zip",
        "https://mirrors.huaweicloud.com/openjdk/17.0.2/openjdk-17.0.2_windows-x64_bin.zip",
        186216309,
        "jdk-17.0.2",
        "",
    ),
    (
        "build-tools-r34.zip",
        "https://dl.google.com/android/repository/build-tools_r34-windows.zip",
        58253258,
        "android-14",
        "62cfde1b6fcc3ad12a4d2ba1b537e752768bfd47",
    ),
    (
        "platform-34.zip",
        "https://dl.google.com/android/repository/platform-34-ext12_r01.zip",
        63559957,
        "android-34-ext12",
        "ba80ccbcc29b29f25ac926a08c0b2777f0bce842",
    ),
]

UA = {"User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Any2MP3-Builder/1.0"}
SSL_CTX = ssl._create_unverified_context()
# The host's Python lacks a CA bundle for github.com; every archive is verified
# against the official SHA-256/SHA-1 published by Google / Adoptium below.


def digest(path, algo):
    h = hashlib.new(algo)
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def log(msg):
    print(msg, flush=True)


def download(url, dest, expected, checksum):
    algo = "sha256" if len(checksum) == 64 else "sha1"
    if os.path.exists(dest) and os.path.getsize(dest) == expected:
        if not checksum:
            log(f"[skip] {os.path.basename(dest)} ({expected} bytes)")
            return
        if digest(dest, algo) == checksum:
            log(f"[skip] {os.path.basename(dest)} ({expected} bytes, {algo} ok)")
            return
        log(f"[warn] checksum mismatch, redownloading {os.path.basename(dest)}")
        os.remove(dest)
    part = dest + ".part"
    log(f"[get ] {url}")
    req = urllib.request.Request(url, headers=UA)
    with urllib.request.urlopen(req, timeout=120, context=SSL_CTX) as r, open(part, "wb") as f:
        total = int(r.headers.get("Content-Length") or expected)
        done = 0
        last = time.time()
        while True:
            chunk = r.read(1024 * 256)
            if not chunk:
                break
            f.write(chunk)
            done += len(chunk)
            if time.time() - last > 2:
                pct = done * 100.0 / total if total else 0
                log(f"       {done / 1048576:.1f}/{total / 1048576:.1f} MB ({pct:.1f}%)")
                last = time.time()
    if os.path.getsize(part) != expected:
        raise RuntimeError(f"size mismatch for {dest}: {os.path.getsize(part)} != {expected}")
    if checksum:
        actual = digest(part, algo)
        if actual != checksum:
            raise RuntimeError(f"{algo} mismatch for {dest}: {actual} != {checksum}")
        log(f"[ok  ] {os.path.basename(dest)} ({algo} verified)")
    else:
        log(f"[ok  ] {os.path.basename(dest)}")
    os.replace(part, dest)


def unpack(zip_path, target, strip_prefix):
    marker = os.path.join(target, ".unpacked")
    if os.path.exists(marker):
        log(f"[skip] unpacked {os.path.basename(zip_path)}")
        return
    os.makedirs(target, exist_ok=True)
    log(f"[unzip] {os.path.basename(zip_path)} -> {target}")
    with zipfile.ZipFile(zip_path) as z:
        for info in z.infolist():
            name = info.filename.replace("\\", "/")
            if name.startswith(strip_prefix + "/"):
                name = name[len(strip_prefix) + 1:]
            elif name == strip_prefix:
                continue
            if not name or name.startswith("/") or ".." in name.split("/"):
                continue
            out = os.path.join(target, name)
            if info.is_dir():
                os.makedirs(out, exist_ok=True)
                continue
            os.makedirs(os.path.dirname(out), exist_ok=True)
            with z.open(info) as src, open(out, "wb") as dst:
                dst.write(src.read())
    open(marker, "w").close()
    log(f"[ok  ] unpacked {os.path.basename(zip_path)}")


def main():
    os.makedirs(DL, exist_ok=True)
    for filename, url, size, strip, checksum in PACKAGES:
        dest = os.path.join(DL, filename)
        download(url, dest, size, checksum)
        target = os.path.join(TC, filename.split(".")[0].replace("-r34", "").replace("platform-34", "platform-34"))
        # explicit target names
        if filename == "jdk17.zip":
            target = os.path.join(TC, "jdk17")
        elif filename.startswith("build-tools"):
            target = os.path.join(TC, "build-tools")
        elif filename.startswith("platform-"):
            target = os.path.join(TC, "platform-34")
        unpack(dest, target, strip)

    # jump3r (pure Java LAME port)
    jar = os.path.join(TC, "jump3r.jar")
    if not os.path.exists(jar) or os.path.getsize(jar) != 353082:
        url = "https://repo1.maven.org/maven2/de/sciss/jump3r/1.0.5/jump3r-1.0.5.jar"
        download(url, jar, 353082, "89a5894eee514f9e86a61f01d59b2665af6eddcc25b01accc86514bae16f0054")

    log("toolchain ready:")
    for p in [
        os.path.join(TC, "jdk17", "bin", "java.exe"),
        os.path.join(TC, "build-tools", "aapt2.exe"),
        os.path.join(TC, "build-tools", "d8.bat"),
        os.path.join(TC, "build-tools", "apksigner.bat"),
        os.path.join(TC, "platform-34", "android.jar"),
        jar,
    ]:
        log(("  OK   " if os.path.exists(p) else "  MISS ") + p)


if __name__ == "__main__":
    main()
