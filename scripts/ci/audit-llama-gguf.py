#!/usr/bin/env python3
"""Checks that Lomio's GGUF pre-validation still matches the pinned llama.cpp sources.

The native loader reads some metadata with typed `gguf_get_val_*` calls that abort the process when
a file stores another type, so GgufHeader.kt refuses such files first. Its tables are copied from
llama.cpp, and a submodule bump can silently outdate them. This script fails when:

1. the vision projector keys (and types) read without a type check differ from PROJECTOR_KEY_TYPES,
   or the reader's `prefix` for those keys can hold anything but the names in MODALITIES;
2. ggml has another number of tensor types than the BLOCK_SIZES / TYPE_SIZES tables;
3. the number of raw GGUF accessor uses in a llama.cpp file changed (RAW_ACCESSORS below), which
   means a person has to read the new call sites and decide whether they need a check.

What to do when it fails: docs/RELEASING.md, "Updating llama.cpp".

usage: python3 -I scripts/ci/audit-llama-gguf.py [repository-root]
"""
import re
import sys
from pathlib import Path

LLAMA = "android/llama/llama.cpp"
GGUF_HEADER = "android/llama/src/main/kotlin/dev/lomio/llama/GgufHeader.kt"
PROJECTOR_READER = "tools/mtmd/mtmd-model.cpp"
PROJECTOR_MACROS = "tools/mtmd/mtmd-impl.h"
GGML_HEADER = "ggml/include/ggml.h"

# Uses of gguf_get_val_* / gguf_get_arr_* per file of the pinned llama.cpp, as last reviewed.
# llama-adapter.cpp (LoRA), imatrix-loader.cpp and speculative.cpp are not reachable from the app.
RAW_ACCESSORS = {
    "common/common.cpp": 3,
    "common/imatrix-loader.cpp": 9,
    "common/speculative.cpp": 2,
    "src/llama-adapter.cpp": 7,
    "src/llama-impl.cpp": 6,
    "src/llama-model-loader.cpp": 23,
    "src/llama-model.cpp": 6,
    "src/llama-vocab.cpp": 19,
    "tools/mtmd/mtmd-impl.h": 6,
    "tools/mtmd/mtmd-model.cpp": 11,
}
SCANNED_DIRS = ("src", "common", "tools/mtmd")
SKIPPED_PARTS = {"legacy-models", "debug", "tests"}
SOURCE_SUFFIXES = {".c", ".cc", ".cpp", ".h", ".hpp"}

GETTER_TYPES = {"bool": "BOOL", "i32": "INT32", "u32": "UINT32", "f32": "FLOAT32", "string": "STRING"}
MODALITIES = ("vision", "audio", "gen.audio")
LITERAL = r'"(?:\\.|[^"\\\n])*"|\'(?:\\.|[^\'\\\n])*\''
PREFIX_DECLARATION = re.compile(r"\bconst\s+char\s*\*\s*prefix\s*=\s*([^;]+);")
# `condition ? "a" : (condition ? "b" : "c")`: every value it can take is written out.
LITERAL_CHOICE = re.compile(r'(?:\w+\s*\?\s*"[^"]*"\s*:\s*\(?\s*)*"[^"]*"[\s)]*')
PREFIX_READ = re.compile(r"(?:mtmd_format|string_format)\s*\(\s*KEY_\w+\s*,\s*prefix\s*\)")


class AuditError(Exception):
    """A source no longer looks the way this script reads it: fail, never pass by default."""


def read(root: Path, relative: str) -> str:
    path = root / relative
    if not path.is_file():
        raise AuditError(f"{relative} is missing (renamed upstream, or the submodule isn't checked out)")
    return path.read_text(encoding="utf-8", errors="replace")


def strip_comments(code: str) -> str:
    # String literals are matched first, so a "//" or "/*" inside one is not taken for a comment.
    pattern = re.compile(r'("(?:\\.|[^"\\\n])*")|(\'(?:\\.|[^\'\\\n])*\')|//[^\n]*|/\*.*?\*/', re.S)
    return pattern.sub(lambda m: m.group(1) or m.group(2) or " ", code)


def check_prefix(code: str, use: int) -> None:
    """Fails unless the `prefix` of the key read at code[use] can only be one of MODALITIES."""
    declarations = list(PREFIX_DECLARATION.finditer(code, 0, use))
    if not declarations:
        raise AuditError(f"assignment of `prefix` not found in {PROJECTOR_READER} before a key is built from it")
    declaration = declarations[-1]
    value = " ".join(declaration.group(1).split())
    found = set(re.findall(r'"([^"]*)"', value))
    if found != set(MODALITIES):
        new = ", ".join(sorted(found - set(MODALITIES))) or "none"
        gone = ", ".join(sorted(set(MODALITIES) - found)) or "none"
        raise AuditError(f"`prefix` in {PROJECTOR_READER} differs from the audited modalities: new: {new}; gone: {gone}")
    if not LITERAL_CHOICE.fullmatch(value):
        raise AuditError(f"`prefix` in {PROJECTOR_READER} may take a value this script can't read: {value}")
    between = re.sub(LITERAL, '""', code[declaration.end():use])
    depth = 0
    for brace in re.findall(r"[{}]", between):
        depth += 1 if brace == "{" else -1
        if depth < 0:
            raise AuditError(f"assignment of `prefix` not found in the block of {PROJECTOR_READER} that builds a key from it")
    if re.search(r"\bprefix\b", PREFIX_READ.sub("", between)):
        raise AuditError(f"`prefix` is changed or used another way in {PROJECTOR_READER} between its assignment and a key read")


def projector_keys(reader: str, macros_header: str) -> dict:
    """{key: TYPE} for every scalar the projector reader fetches through a typed getter."""
    macros = {}
    for text in (reader, macros_header):
        macros.update(re.findall(r'^\s*#define\s+(KEY_[A-Z0-9_]+)\s+"([^"]*)"', text, re.M))

    code = strip_comments(reader)
    call = re.compile(
        r"(?<![\w.])get_(bool|i32|u32|f32|string)\s*\(\s*"
        r"(?:(?:mtmd_format|string_format)\s*\(\s*(KEY_\w+)\s*,\s*([^)]+?)\s*\)|(KEY_\w+)|\"([^\"]*)\"|([^,()]+))\s*,"
    )
    mentions = len(re.findall(r"(?<![\w.])get_(?:bool|i32|u32|f32|string)\b", code))
    keys = {}
    matched = 0
    for m in call.finditer(code):
        matched += 1
        getter, fmt_macro, fmt_arg, macro, literal, other = m.groups()
        if other is not None:
            if "std::string" in other:
                continue  # the getter's own definition
            raise AuditError(f"can't tell which key this call reads: {' '.join(m.group(0).split())}")
        name = fmt_macro or macro
        if name and name not in macros:
            raise AuditError(f"no #define found for {name}")
        if fmt_macro:
            arg = fmt_arg.strip()
            if arg == "prefix":
                check_prefix(code, m.start())
                prefixes = MODALITIES
            elif re.fullmatch(r'"[^"]*"', arg):
                prefixes = (arg[1:-1],)
            else:
                raise AuditError(f"can't expand {fmt_macro} with the argument {arg}")
            found = [macros[fmt_macro].replace("%s", p) for p in prefixes]
        else:
            found = [macros[macro] if macro else literal]
        for key in found:
            if keys.setdefault(key, GETTER_TYPES[getter]) != GETTER_TYPES[getter]:
                raise AuditError(f"{key} is read with two different types")
    if not keys:
        raise AuditError("no typed getter calls found in the projector reader")
    if matched != mentions:
        raise AuditError(f"{mentions - matched} use(s) of a typed getter are not plain calls this script can read")
    return keys


def kotlin_keys(source: str) -> dict:
    """GgufHeader.PROJECTOR_KEY_TYPES, expanded."""
    block = re.search(r"PROJECTOR_KEY_TYPES: Map<String, Int> = buildMap \{\n(.*?)\n  \}\n", source, re.S)
    if not block:
        raise AuditError("PROJECTOR_KEY_TYPES not found in GgufHeader.kt")
    body = strip_comments(block.group(1))
    keys = {}
    for kind, listed in re.findall(r"typed\(\s*T_(\w+),(.*?)\)[ \t]*\n", body, re.S):
        for key in re.findall(r'"([^"]+)"', listed):
            keys[key] = kind
    modalities = re.search(r"for \(modality in listOf\((.*?)\)\)", body)
    names = re.search(r"for \(name in listOf\((.*?)\)\)", body, re.S)
    name_type = re.search(r'put\("clip\.\$modality\.\$name", T_(\w+)\)', body)
    if not (keys and modalities and names and name_type):
        raise AuditError("PROJECTOR_KEY_TYPES no longer has the shape this script reads")
    for modality in re.findall(r'"([^"]+)"', modalities.group(1)):
        for name in re.findall(r'"([^"]+)"', names.group(1)):
            keys[f"clip.{modality}.{name}"] = name_type.group(1)
        for name, kind in re.findall(r'put\("clip\.\$modality\.([^"$]+)", T_(\w+)\)', body):
            keys[f"clip.{modality}.{name}"] = kind
    return keys


def check_projector_keys(root: Path) -> list:
    native = projector_keys(read(root, f"{LLAMA}/{PROJECTOR_READER}"), read(root, f"{LLAMA}/{PROJECTOR_MACROS}"))
    ours = kotlin_keys(read(root, GGUF_HEADER))
    problems = []
    for key in sorted(native.keys() - ours.keys()):
        problems.append(f"projector key not checked by GgufHeader.kt: {key} ({native[key]})")
    for key in sorted(ours.keys() - native.keys()):
        problems.append(f"projector key checked but no longer read: {key} ({ours[key]})")
    for key in sorted(native.keys() & ours.keys()):
        if native[key] != ours[key]:
            problems.append(f"projector key type differs: {key} is {native[key]} upstream, {ours[key]} here")
    return problems


def check_tensor_types(root: Path) -> list:
    count = re.search(r"GGML_TYPE_COUNT\s*=\s*(\d+)", read(root, f"{LLAMA}/{GGML_HEADER}"))
    if not count:
        raise AuditError("GGML_TYPE_COUNT not found in ggml.h")
    source = read(root, GGUF_HEADER)
    problems = []
    for table in ("BLOCK_SIZES", "TYPE_SIZES"):
        match = re.search(rf"val {table} =\s*intArrayOf\((.*?)\)", source, re.S)
        if not match:
            raise AuditError(f"{table} not found in GgufHeader.kt")
        entries = len(re.findall(r"\d+", strip_comments(match.group(1))))
        if entries != int(count.group(1)):
            problems.append(f"{table} has {entries} entries, ggml has {count.group(1)} tensor types")
    return problems


def raw_accessors(root: Path) -> dict:
    llama = root / LLAMA
    found = {}
    for directory in SCANNED_DIRS:
        base = llama / directory
        if not base.is_dir():
            raise AuditError(f"{LLAMA}/{directory} is missing")
        for path in base.rglob("*"):
            relative = path.relative_to(llama)
            if path.suffix not in SOURCE_SUFFIXES or SKIPPED_PARTS & set(relative.parts) or not path.is_file():
                continue
            code = strip_comments(path.read_text(encoding="utf-8", errors="replace"))
            uses = len(re.findall(r"\bgguf_get_(?:val|arr)_\w+", code))
            if uses:
                found[relative.as_posix()] = uses
    return found


def check_raw_accessors(root: Path, reviewed: dict) -> list:
    found = raw_accessors(root)
    return [
        f"raw GGUF accessor uses changed in {name}: reviewed {reviewed.get(name, 0)}, now {found.get(name, 0)}"
        for name in sorted(found.keys() | reviewed.keys())
        if found.get(name, 0) != reviewed.get(name, 0)
    ]


def audit(root: Path, reviewed: dict = RAW_ACCESSORS) -> list:
    problems = []
    for check in (check_projector_keys, check_tensor_types, lambda r: check_raw_accessors(r, reviewed)):
        try:
            problems += check(root)
        except AuditError as e:
            problems.append(str(e))
    return problems


def main(argv: list) -> int:
    root = Path(argv[1]) if len(argv) > 1 else Path(__file__).resolve().parents[2]
    problems = audit(root)
    for problem in problems:
        print(f"::error::{problem}")
    if problems:
        print(f"{len(problems)} problem(s). See docs/RELEASING.md, 'Updating llama.cpp'.")
        return 1
    native = projector_keys(read(root, f"{LLAMA}/{PROJECTOR_READER}"), read(root, f"{LLAMA}/{PROJECTOR_MACROS}"))
    print(f"OK: {len(native)} projector keys match, tensor type tables match, raw accessor counts as reviewed.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
