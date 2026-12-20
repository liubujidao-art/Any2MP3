#!/usr/bin/env python3
"""Compile and run the pure-Java Any2MP3 regression harness (no Android needed)."""
import os
import subprocess
import sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
TC = os.environ.get("A2M_TOOLCHAIN")
if not TC:
    _local = os.path.join(ROOT, ".toolchain")
    _parent = os.path.join(os.path.dirname(ROOT), ".toolchain")
    TC = _local if os.path.isdir(_local) else _parent
JDK = os.path.join(TC, "jdk17")
JAVA = os.path.join(JDK, "bin", "java.exe")
JAVAC = os.path.join(JDK, "bin", "javac.exe")
JUMP3R = os.path.join(TC, "jump3r.jar")
BUILD = os.path.join(ROOT, "build", "jvm-test")
CLASSES = os.path.join(BUILD, "classes")
SOURCES = os.path.join(ROOT, "app", "src")
HARNESS = os.path.join(ROOT, "tools", "jvm", "TestHarness.java")


def run(cmd, **kwargs):
    print("$", " ".join('"%s"' % c if " " in c else c for c in cmd), flush=True)
    return subprocess.run(cmd, check=True, **kwargs)


def main():
    if not os.path.exists(JAVAC):
        raise SystemExit("missing JDK: " + JAVAC)
    if not os.path.exists(JUMP3R):
        raise SystemExit("missing jump3r.jar")
    os.makedirs(BUILD, exist_ok=True)
    if os.path.isdir(CLASSES):
        import shutil
        shutil.rmtree(CLASSES)
    os.makedirs(CLASSES, exist_ok=True)

    files = [
        os.path.join(SOURCES, "com", "any2mp3", "FormatDetector.java"),
    ]
    for base, _, names in os.walk(os.path.join(SOURCES, "com", "any2mp3", "metadata")):
        for name in names:
            if name.endswith(".java"):
                files.append(os.path.join(base, name))
    pure_converters = [
        "FlacDecoder.java", "FlacStreamInfo.java", "FlacConverter.java",
        "LameMp3Encoder.java", "PcmPipeline.java", "WavFile.java", "WavConverter.java",
        "AiffFile.java", "AiffConverter.java",
    ]
    for name in pure_converters:
        files.append(os.path.join(SOURCES, "com", "any2mp3", "converter", name))
    files.append(HARNESS)

    argfile = os.path.join(BUILD, "sources.txt")
    with open(argfile, "w", encoding="utf-8") as f:
        for path in files:
            f.write(path.replace("\\", "/") + "\n")

    run([
        JAVAC, "-encoding", "UTF-8", "-source", "8", "-target", "8",
        "-classpath", JUMP3R, "-d", CLASSES, "-Xlint:none", "@" + argfile,
    ])
    run([
        JAVA, "-Dfile.encoding=UTF-8", "-cp", CLASSES + os.pathsep + JUMP3R,
        "com.any2mp3.test.TestHarness",
        os.path.join(ROOT, "testdata"), BUILD,
    ])


if __name__ == "__main__":
    main()
