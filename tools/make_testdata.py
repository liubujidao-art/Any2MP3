#!/usr/bin/env python3
"""Generate reproducible audio fixtures for the Any2MP3 JVM harness.

Only ffmpeg and mutagen are required. If no source FLAC/cover is supplied, a
small sine FLAC and a solid-colour cover are generated automatically.
"""
import base64
import os
import shutil
import struct
import subprocess
import sys

from mutagen.flac import FLAC, Picture
from mutagen.id3 import (APIC, COMM, ID3, TALB, TCOM, TCON, TDRC, TIT2,
                         TPE1, TPE2, TPOS, TRCK, USLT)
from mutagen.mp4 import MP4, MP4Cover
from mutagen.oggopus import OggOpus
from mutagen.oggvorbis import OggVorbis

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
OUT = os.path.join(ROOT, "testdata")
LYRICS = "[00:00.00]First line\n[00:01.00]Second line\n[00:02.00]Third line"


def find_ffmpeg():
    candidates = []
    if os.environ.get("FFMPEG"):
        candidates.append(os.environ["FFMPEG"])
    which = shutil.which("ffmpeg")
    if which:
        candidates.append(which)
    for parent in (ROOT, os.path.dirname(ROOT)):
        candidates.append(os.path.join(parent, ".toolchain", "ffmpeg",
                                       "ffmpeg-win-x86_64-v9.0.2.exe"))
    for candidate in candidates:
        if candidate and os.path.exists(candidate):
            return candidate
    raise SystemExit("ffmpeg not found; set FFMPEG to its path or add it to PATH")


def run(cmd):
    print("$", " ".join(cmd))
    subprocess.run(cmd, check=True)


def main():
    os.makedirs(OUT, exist_ok=True)
    ffmpeg = find_ffmpeg()

    src_flac = os.path.join(OUT, "flac", "test.flac")
    cover = os.path.join(OUT, "cover.jpg")
    if not os.path.exists(cover):
        run([ffmpeg, "-y", "-hide_banner", "-loglevel", "error",
             "-f", "lavfi", "-i", "color=c=0x5B5FEF:s=600x600",
             "-frames:v", "1", "-q:v", "3", cover])
    if not os.path.exists(src_flac):
        os.makedirs(os.path.dirname(src_flac), exist_ok=True)
        run([ffmpeg, "-y", "-hide_banner", "-loglevel", "error",
             "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=44100:duration=3",
             "-ac", "2", "-c:a", "flac", src_flac])
        tag_flac(src_flac)

    mp3 = os.path.join(OUT, "test.mp3")
    ogg = os.path.join(OUT, "test.ogg")
    opus = os.path.join(OUT, "test.opus")
    wav = os.path.join(OUT, "test.wav")
    wav24 = os.path.join(OUT, "test24.wav")
    wavfloat = os.path.join(OUT, "testfloat.wav")
    aiff = os.path.join(OUT, "test.aiff")
    aiffsowt = os.path.join(OUT, "test-sowt.aiff")
    aifffloat = os.path.join(OUT, "testfloat.aiff")
    m4a = os.path.join(OUT, "test.m4a")

    common = [ffmpeg, "-y", "-hide_banner", "-loglevel", "error", "-i", src_flac]
    run(common + ["-map", "0:a", "-c:a", "libmp3lame", "-b:a", "192k",
                  "-id3v2_version", "3", mp3])
    run(common + ["-map", "0:a", "-c:a", "libvorbis", "-q:a", "6", ogg])
    run(common + ["-map", "0:a", "-c:a", "libopus", "-b:a", "128k", opus])
    run(common + ["-map", "0:a", "-c:a", "pcm_s16le", wav])
    run(common + ["-map", "0:a", "-c:a", "pcm_s24le", wav24])
    run(common + ["-map", "0:a", "-c:a", "pcm_f32le", wavfloat])
    run(common + ["-map", "0:a", "-c:a", "pcm_s16be", "-f", "aiff", aiff])
    run(common + ["-map", "0:a", "-c:a", "pcm_s16le", "-f", "aiff", aiffsowt])
    run(common + ["-map", "0:a", "-c:a", "pcm_f32be", "-f", "aiff", aifffloat])
    run([ffmpeg, "-y", "-hide_banner", "-loglevel", "error",
         "-i", src_flac, "-i", cover, "-map", "0:a", "-map", "1:v",
         "-c:a", "aac", "-b:a", "128k", "-c:v", "copy",
         "-disposition:v", "attached_pic", m4a])

    tag_mp3(mp3, cover)
    tag_ogg(ogg, OggVorbis, cover)
    tag_ogg(opus, OggOpus, cover)
    tag_m4a(m4a, cover)
    add_wav_chunks(wav, take_id3(mp3))
    print("test data ready in", OUT)


def tag_flac(path):
    audio = FLAC(path)
    audio["title"] = "Test Song"
    audio["artist"] = "Test Artist"
    audio["album"] = "Test Album"
    audio["lyrics"] = LYRICS
    picture = Picture()
    picture.type = 3
    picture.mime = "image/jpeg"
    picture.desc = "Cover"
    with open(os.path.join(OUT, "cover.jpg"), "rb") as f:
        picture.data = f.read()
    audio.clear_pictures()
    audio.add_picture(picture)
    audio.save()


def tag_mp3(path, cover):
    tags = ID3()
    tags.add(TIT2(encoding=3, text="Test Song"))
    tags.add(TPE1(encoding=3, text="Test Artist"))
    tags.add(TALB(encoding=3, text="Test Album"))
    tags.add(TPE2(encoding=3, text="Various Artists"))
    tags.add(TCOM(encoding=3, text="Test Composer"))
    tags.add(TCON(encoding=3, text="Pop"))
    tags.add(TDRC(encoding=3, text="2024"))
    tags.add(TRCK(encoding=3, text="3/12"))
    tags.add(TPOS(encoding=3, text="1/2"))
    tags.add(COMM(encoding=3, lang="eng", desc="", text="Test comment"))
    tags.add(USLT(encoding=3, lang="eng", desc="", text=LYRICS))
    with open(cover, "rb") as f:
        image = f.read()
    tags.add(APIC(encoding=0, mime="image/jpeg", type=3, desc="Cover", data=image))
    tags.save(path, v2_version=3)


def tag_ogg(path, cls, cover):
    audio = cls(path)
    audio["title"] = ["Test Song"]
    audio["artist"] = ["Test Artist"]
    audio["album"] = ["Test Album"]
    audio["albumartist"] = ["Various Artists"]
    audio["composer"] = ["Test Composer"]
    audio["date"] = ["2024"]
    audio["genre"] = ["Rock"]
    audio["tracknumber"] = ["7/12"]
    audio["lyrics"] = [LYRICS]
    audio["comment"] = ["OGG comment"]
    with open(cover, "rb") as f:
        image = f.read()
    picture = Picture()
    picture.type = 3
    picture.mime = "image/jpeg"
    picture.desc = "Cover"
    picture.data = image
    audio["metadata_block_picture"] = [base64.b64encode(picture.write()).decode("ascii")]
    audio.save()


def tag_m4a(path, cover):
    audio = MP4(path)
    audio["\xa9nam"] = ["Test Song"]
    audio["\xa9ART"] = ["Test Artist"]
    audio["\xa9alb"] = ["Test Album"]
    audio["aART"] = ["Various Artists"]
    audio["\xa9lyr"] = [LYRICS]
    with open(cover, "rb") as f:
        image = f.read()
    audio["covr"] = [MP4Cover(image, MP4Cover.FORMAT_JPEG)]
    audio.save()


def take_id3(path):
    with open(path, "rb") as f:
        data = f.read()
    if data[:3] != b"ID3":
        raise SystemExit("no ID3 tag in " + path)
    size = ((data[6] & 0x7F) << 21) | ((data[7] & 0x7F) << 14) | ((data[8] & 0x7F) << 7) | (data[9] & 0x7F)
    return data[:10 + size]


def add_wav_chunks(path, id3):
    with open(path, "rb") as f:
        data = f.read()
    if data[:4] != b"RIFF" or data[8:12] != b"WAVE":
        raise SystemExit("not a WAV: " + path)
    pos = 12
    fmt = None
    pcm = None
    while pos + 8 <= len(data):
        cid = data[pos:pos + 4]
        size = struct.unpack_from("<I", data, pos + 4)[0]
        body = data[pos + 8:pos + 8 + size]
        if cid == b"fmt ":
            fmt = body
        elif cid == b"data":
            pcm = body
        pos += 8 + size + (size & 1)
    if fmt is None or pcm is None:
        raise SystemExit("WAV missing fmt/data")

    info = bytearray(b"INFO")
    for key, value in [
        (b"INAM", b"Test Song"),
        (b"IART", b"Test Artist"),
        (b"IPRD", b"Test Album"),
        (b"ICRD", b"2024"),
        (b"IGNR", b"Jazz"),
        (b"ICMT", b"WAV info comment"),
        (b"ITRK", b"5/9"),
    ]:
        payload = value + b"\0"
        info += key + struct.pack("<I", len(payload)) + payload
        if len(payload) & 1:
            info += b"\0"
    info_chunk = b"LIST" + struct.pack("<I", len(info)) + bytes(info)
    if len(info) & 1:
        info_chunk += b"\0"
    id3_chunk = b"id3 " + struct.pack("<I", len(id3)) + id3
    if len(id3) & 1:
        id3_chunk += b"\0"

    body = b"fmt " + struct.pack("<I", len(fmt)) + fmt
    if len(fmt) & 1:
        body += b"\0"
    body += info_chunk + id3_chunk
    body += b"data" + struct.pack("<I", len(pcm)) + pcm
    if len(pcm) & 1:
        body += b"\0"
    out = b"RIFF" + struct.pack("<I", len(body) + 4) + b"WAVE" + body
    with open(path, "wb") as f:
        f.write(out)


if __name__ == "__main__":
    main()
