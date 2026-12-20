#!/usr/bin/env python3
"""Build a signed, zero-permission universal audio -> MP3 APK without Gradle.

Usage:
    python tools/build_apk.py

Run tools/bootstrap.py once first; it downloads JDK 17, Android build-tools 34,
platform 34 and jump3r into .toolchain/. Everything is compiled with
aapt2 + javac + d8 + zipalign + apksigner.
"""
import hashlib
import os
import re
import shutil
import subprocess
import sys
import zipfile

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
TC = os.environ.get("A2M_TOOLCHAIN")
if not TC:
    _local = os.path.join(ROOT, ".toolchain")
    _parent = os.path.join(os.path.dirname(ROOT), ".toolchain")
    TC = _local if os.path.isdir(_local) else _parent
JDK = os.path.join(TC, "jdk17")
BT = os.path.join(TC, "build-tools")
PLATFORM = os.path.join(TC, "platform-34")
APP = os.path.join(ROOT, "app")
BUILD = os.path.join(ROOT, "build")
DIST = os.path.join(ROOT, "dist")
KEYSTORE = os.path.join(ROOT, ".keystore", "any2mp3.jks")

JAVA = os.path.join(JDK, "bin", "java.exe")
JAVAC = os.path.join(JDK, "bin", "javac.exe")
KEYTOOL = os.path.join(JDK, "bin", "keytool.exe")
AAPT2 = os.path.join(BT, "aapt2.exe")
ZIPALIGN = os.path.join(BT, "zipalign.exe")
D8_BAT = os.path.join(BT, "d8.bat")
APKSIGNER_BAT = os.path.join(BT, "apksigner.bat")
ANDROID_JAR = os.path.join(PLATFORM, "android.jar")
JUMP3R = os.path.join(TC, "jump3r.jar")

VERSION = "1.0"
APK_NAME = f"Any2MP3-v{VERSION}.apk"
KS_PASS = "any2mp3"
KS_ALIAS = "any2mp3"


def log(msg):
    print(msg, flush=True)


def fail(msg, result=None):
    print("ERROR: " + msg, file=sys.stderr)
    if result is not None:
        if result.stdout:
            print("--- stdout ---\n" + result.stdout, file=sys.stderr)
        if result.stderr:
            print("--- stderr ---\n" + result.stderr, file=sys.stderr)
    sys.exit(1)


def run(cmd, cwd=ROOT, check=True):
    log("$ " + " ".join('"%s"' % c if " " in c else c for c in cmd))
    env = os.environ.copy()
    env["JAVA_HOME"] = JDK
    env["PATH"] = os.path.join(JDK, "bin") + os.pathsep + env.get("PATH", "")
    result = subprocess.run(cmd, cwd=cwd, env=env, text=True, encoding="utf-8",
                            errors="replace", capture_output=True)
    if check and result.returncode != 0:
        fail("command failed with exit code %d" % result.returncode, result)
    return result


def fresh_dir(path):
    if os.path.exists(path):
        shutil.rmtree(path)
    os.makedirs(path, exist_ok=True)


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def check_toolchain():
    missing = [p for p in [JAVA, JAVAC, KEYTOOL, AAPT2, ZIPALIGN, D8_BAT,
                           APKSIGNER_BAT, ANDROID_JAR, JUMP3R] if not os.path.exists(p)]
    if missing:
        for p in missing:
            print("missing: " + p, file=sys.stderr)
        fail("toolchain incomplete; run: python tools/bootstrap.py")


def trim_jump3r():
    out = os.path.join(BUILD, "jump3r-android.jar")
    if os.path.exists(out):
        os.remove(out)
    with zipfile.ZipFile(JUMP3R) as zin, zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as zout:
        kept = 0
        for info in zin.infolist():
            name = info.filename
            if not name.endswith(".class"):
                continue
            if name.startswith("de/sciss/jump3r/mp3/") or name.startswith("de/sciss/jump3r/mpg/"):
                zout.writestr(info, zin.read(name))
                kept += 1
    if kept < 100:
        fail("jump3r trimming produced too few classes: %d" % kept)
    log("[ok  ] trimmed jump3r: %d classes" % kept)
    return out


def compile_resources():
    res_zip = os.path.join(BUILD, "resources.zip")
    if os.path.exists(res_zip):
        os.remove(res_zip)
    run([AAPT2, "compile", "--dir", os.path.join(APP, "res"), "-o", res_zip])
    return res_zip


def link_resources(res_zip):
    gen = os.path.join(BUILD, "gen")
    fresh_dir(gen)
    apk = os.path.join(BUILD, "unsigned.apk")
    if os.path.exists(apk):
        os.remove(apk)
    run([
        AAPT2, "link",
        "-o", apk,
        "-I", ANDROID_JAR,
        "--manifest", os.path.join(APP, "AndroidManifest.xml"),
        "-R", res_zip,
        "-A", os.path.join(APP, "assets"),
        "--java", gen,
        "--auto-add-overlay",
        "--min-sdk-version", "24",
        "--target-sdk-version", "34",
        "--version-code", "1",
        "--version-name", VERSION,
    ])
    return apk, gen


def compile_java(gen, jump3r_jar):
    classes = os.path.join(BUILD, "classes")
    fresh_dir(classes)
    sources = []
    for base, _, files in os.walk(os.path.join(APP, "src")):
        for name in files:
            if name.endswith(".java"):
                sources.append(os.path.join(base, name))
    for base, _, files in os.walk(gen):
        for name in files:
            if name.endswith(".java"):
                sources.append(os.path.join(base, name))
    sources.sort()
    argfile = os.path.join(BUILD, "sources.txt")
    with open(argfile, "w", encoding="utf-8") as f:
        for path in sources:
            f.write(path.replace("\\", "/") + "\n")
    run([
        JAVAC,
        "-encoding", "UTF-8",
        "-source", "8",
        "-target", "8",
        "-bootclasspath", ANDROID_JAR,
        "-classpath", jump3r_jar,
        "-d", classes,
        "-Xlint:none",
        "@" + argfile,
    ])
    return classes


def jar_classes(classes):
    out = os.path.join(BUILD, "classes.jar")
    if os.path.exists(out):
        os.remove(out)
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
        for base, _, files in os.walk(classes):
            for name in files:
                if name.endswith(".class"):
                    path = os.path.join(base, name)
                    z.write(path, os.path.relpath(path, classes).replace("\\", "/"))
    return out


def dex(classes, jump3r_jar):
    classes_jar = jar_classes(classes)
    dex_dir = os.path.join(BUILD, "dex")
    fresh_dir(dex_dir)
    run([
        D8_BAT,
        "--release",
        "--min-api", "24",
        "--lib", ANDROID_JAR,
        "--classpath", jump3r_jar,
        "--output", dex_dir,
        classes_jar,
        jump3r_jar,
    ])
    dex_file = os.path.join(dex_dir, "classes.dex")
    if not os.path.exists(dex_file):
        fail("d8 did not produce classes.dex")
    log("[ok  ] classes.dex: %.1f KB" % (os.path.getsize(dex_file) / 1024.0))
    return dex_file


def package_apk(unsigned_apk, dex_file):
    unaligned = os.path.join(BUILD, "app-unaligned.apk")
    shutil.copyfile(unsigned_apk, unaligned)
    with zipfile.ZipFile(unaligned, "a", zipfile.ZIP_DEFLATED) as z:
        z.write(dex_file, "classes.dex")
    aligned = os.path.join(BUILD, "app-aligned.apk")
    if os.path.exists(aligned):
        os.remove(aligned)
    run([ZIPALIGN, "-f", "4", unaligned, aligned])
    return aligned


def ensure_keystore():
    if os.path.exists(KEYSTORE):
        return
    os.makedirs(os.path.dirname(KEYSTORE), exist_ok=True)
    run([
        KEYTOOL, "-genkeypair",
        "-keystore", KEYSTORE,
        "-storepass", KS_PASS,
        "-keypass", KS_PASS,
        "-alias", KS_ALIAS,
        "-keyalg", "RSA",
        "-keysize", "2048",
        "-validity", "10000",
        "-dname", "CN=Any2MP3, OU=Local Build, O=Local, L=Local, ST=Local, C=CN",
    ])


def sign(aligned):
    ensure_keystore()
    out = os.path.join(BUILD, "app-release.apk")
    if os.path.exists(out):
        os.remove(out)
    run([
        APKSIGNER_BAT, "sign",
        "--ks", KEYSTORE,
        "--ks-pass", "pass:" + KS_PASS,
        "--key-pass", "pass:" + KS_PASS,
        "--ks-key-alias", KS_ALIAS,
        "--v1-signing-enabled", "true",
        "--v2-signing-enabled", "true",
        "--out", out,
        aligned,
    ])
    verify = run([APKSIGNER_BAT, "verify", "--verbose", "--print-certs", out], check=False)
    if verify.returncode != 0:
        fail("apksigner verification failed", verify)
    log(verify.stdout.strip())
    return out


def check_manifest(apk):
    badging = run([AAPT2, "dump", "badging", apk], check=False)
    perms = run([AAPT2, "dump", "permissions", apk], check=False)
    if badging.returncode != 0:
        fail("aapt2 dump badging failed", badging)
    if re.search(r"uses-permission:", badging.stdout + "\n" + perms.stdout):
        fail("APK declares a permission:\n" + badging.stdout + "\n" + perms.stdout)
    log("[ok  ] no uses-permission entries")
    for line in badging.stdout.splitlines():
        if (line.startswith("package:") or line.startswith("application-label:")
                or line.startswith("launchable-activity:") or line.startswith("sdkVersion:")
                or line.startswith("targetSdkVersion:")):
            log("        " + line)


def main():
    check_toolchain()
    os.makedirs(BUILD, exist_ok=True)
    os.makedirs(DIST, exist_ok=True)
    log("Building Any2MP3 " + VERSION)

    jump3r_jar = trim_jump3r()
    res_zip = compile_resources()
    unsigned, gen = link_resources(res_zip)
    classes = compile_java(gen, jump3r_jar)
    dex_file = dex(classes, jump3r_jar)
    aligned = package_apk(unsigned, dex_file)
    signed = sign(aligned)
    check_manifest(signed)

    final = os.path.join(DIST, APK_NAME)
    shutil.copyfile(signed, final)
    size = os.path.getsize(final)
    log("")
    log("APK: " + final)
    log("Size: %.2f MB" % (size / (1024.0 * 1024.0)))
    log("SHA-256: " + sha256(final))
    log("Signing certificate: locally generated, 10000 days")


if __name__ == "__main__":
    main()
