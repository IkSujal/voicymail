#!/usr/bin/env python3
"""Check exact assets, metadata and DEX class definitions in the debug APK."""
from pathlib import Path
from struct import unpack_from
from zipfile import ZipFile
import re

root = Path(__file__).resolve().parents[1]
main = root / "app/src/main"
apk = root / "app/build/outputs/apk/debug/app-debug.apk"


def classes(dex):
    def u32(offset):
        return unpack_from("<I", dex, offset)[0]

    strings, types = u32(60), u32(68)
    count, table = u32(96), u32(100)
    for offset in range(table, table + 32 * count, 32):
        idx = u32(types + 4 * u32(offset))
        start = u32(strings + idx * 4)
        while dex[start] & 128:
            start += 1
        start += 1
        yield dex[start:dex.index(b"\0", start)].decode("ascii", "replace")


def check(condition, detail):
    if not condition:
        raise SystemExit(f"Verification failed: {detail}")


def verify_models(archive):
    names = set(archive.namelist())
    assets = []
    for name in ("model-hi", "model-en-in"):
        model = main / "assets" / name
        for component in ("am/final.mdl", "conf/model.conf", "conf/mfcc.conf",
                          "graph/Gr.fst", "graph/HCLr.fst", "graph/phones/word_boundary.int",
                          "graph/disambig_tid.int", "ivector/final.ie", "ivector/final.mat",
                          "ivector/final.dubm", "ivector/global_cmvn.stats",
                          "ivector/online_cmvn.conf", "ivector/splice.conf"):
            path = model / component
            check(path.is_file(), f"missing {path}")
            if component != "ivector/online_cmvn.conf":
                check(path.stat().st_size > 0, f"empty {path}")
        assets.extend(p for p in model.rglob("*") if p.is_file())
    for path in assets:
        entry = path.relative_to(main).as_posix()
        check(entry in names and archive.read(entry) == path.read_bytes(), path)
    return len(assets)


with ZipFile(apk) as archive:
    names = set(archive.namelist())
    for name in ("module.prop", "java_init.list", "scope.list"):
        path = f"META-INF/xposed/{name}"
        check(archive.read(path) == (main / "resources" / path).read_bytes(), path)
    asset_count = verify_models(archive)
    for lib in ("libvosk.so", "libjnidispatch.so"):
        check(f"lib/arm64-v8a/{lib}" in names, lib)
    check("android/telecom/LocalVoicemailService.class" not in names, "stub class")
    defined = set()
    dexes = [n for n in names if re.fullmatch(r"classes\d*\.dex", n)]
    for dex in dexes:
        defined.update(classes(archive.read(dex)))
    for cls in ("xposed/LiveVoicemailModule", "ui/MainActivity", "ui/LiveVoicemailOverlayActivity",
                "service/VoicemailService", "service/VoicemailSessionService"):
        check(f"Lcom/sujal/livevoicemail/{cls};" in defined, cls)
    check("Landroid/telecom/LocalVoicemailService;" not in defined, "framework stub in DEX")
    check("Lio/github/libxposed/api/XposedModule;" not in defined, "Xposed API in DEX")
    check("Lio/github/libxposed/service/XposedService;" in defined, "Xposed service missing")
    print(f"Verified Xposed metadata, {asset_count} model files, arm64 audio libraries and {len(dexes)} DEX files.")
