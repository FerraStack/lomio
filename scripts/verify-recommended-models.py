#!/usr/bin/env python3
"""Checks android/app/src/main/assets/recommended_models.json against Hugging Face.

For every entry (and its projector) the file must exist at the pinned revision with the same
size and LFS sha256. Run it when refreshing the list; it needs network access only.
Usage: python3 -I scripts/verify-recommended-models.py
"""
import json
import pathlib
import re
import sys
import urllib.request

CATALOG = pathlib.Path(__file__).resolve().parent.parent / "android/app/src/main/assets/recommended_models.json"
SPLIT_GGUF = re.compile(r"-[0-9]{5}-of-[0-9]{5}\.gguf$", re.IGNORECASE)


def get(url):
    with urllib.request.urlopen(url, timeout=30) as r:
        return json.load(r)


def main():
    bad = 0
    files = [CATALOG, CATALOG.with_name("coding_models.json")]
    for m in (model for asset in files for model in json.loads(asset.read_text(encoding="utf-8"))["models"]):
        entries = [m] + ([m["projector"]] if "projector" in m else [])
        split = [e["file"] for e in entries if SPLIT_GGUF.search(e["file"])]
        if split:
            for path in split:
                print("FAIL", m["repo"], path, "(catalog v1 requires a single GGUF)")
            bad += len(split)
            continue
        tree = {f["path"]: f for f in get(f"https://huggingface.co/api/models/{m['repo']}/tree/{m['revision']}?recursive=true")}
        for e in entries:
            t = tree.get(e["file"])
            ok = t is not None and t["size"] == e["sizeBytes"] and (t.get("lfs") or {}).get("oid") == e["sha256"]
            bad += not ok
            print("ok  " if ok else "FAIL", m["repo"], e["file"])
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
