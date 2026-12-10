#!/usr/bin/env python3
"""Minified smoke for the hosted emulator (CI only; see docs/RELEASING.md, "Minified smoke").

verify-apk: checks the smoke APK before anything is installed: applicationId, not debuggable,
  signed with the disposable debug key, only the x86_64 native libraries, and minified by R8.
run: installs that APK, pushes a tiny GGUF to Downloads, and drives the real UI with uiautomator:
  onboarding, Settings and Models (twice), an import through the system picker, loading the model,
  and a real chat whose reply finishes with a tok/s line (the native engine ran through JNI).
  It fails on a crash of the app process, a timed-out wait, or a missing reply. Every wait is bounded.

Standard library only. The model is the CI tiny GGUF that scripts/ci/emulator-e2e.sh fetched.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
import zipfile
from glob import glob
from pathlib import Path

PACKAGE = "dev.lomio.smoke"
ACTIVITY = "dev.lomio.MainActivity"
MODEL_FILE = "smoke-tiny-model.gguf"  # pushed to Downloads; the picker lists it there
MODEL_ROW = re.compile(r"smoke[ _-]tiny", re.IGNORECASE)  # the display name, however the app separates words
PROMPT = "Once upon a time"
ABI_DIR = "x86_64"
DUMP_PATH = "/data/local/tmp/smoke-window.xml"  # uiautomator's dump file on the device
MIN_RENAMED_NAMES = 100  # R8 renames far more than this in the app; fewer means no minification

_BOUNDS = re.compile(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]")
_CRASH = re.compile(r"FATAL EXCEPTION|Fatal signal \d+|Process: dev\.lomio\.smoke|\(dev\.lomio\.smoke")
_DEBUGGABLE = re.compile(r"android:debuggable\([^)]*\)=\(type 0x12\)0xffffffff")
_SECRET = re.compile(r"(?i)(token|password|secret|authorization)([=:]\s*)(?:(?:bearer|basic)\s+)?\S+")


class SmokeFailure(Exception):
    """A step the smoke could not pass. The message goes into the summary and the CI annotation."""


# --- pure helpers (unit-tested) -------------------------------------------------------------------


def parse_identity(badging: str, manifest: str, signer: str, abis: set[str], has_jni: bool,
                   renamed_names: int) -> dict:
    match = re.search(r"package: name='([^']+)'", badging)
    package = match.group(1) if match else ""
    debuggable = bool(_DEBUGGABLE.search(manifest))
    debug_signed = "CN=Android Debug" in signer
    problems = []
    if package != PACKAGE:
        problems.append(f"applicationId is {package or 'missing'}, not {PACKAGE}")
    if debuggable:
        problems.append("the smoke APK is debuggable")
    if not debug_signed:
        problems.append("the smoke APK is not signed with the disposable debug key")
    if abis != {ABI_DIR}:
        problems.append(f"native ABIs are {sorted(abis) or 'none'}, not only {ABI_DIR}")
    if not has_jni:
        problems.append("lib/x86_64/liblomio_jni.so is missing")
    if renamed_names < MIN_RENAMED_NAMES:
        problems.append(f"the R8 mapping renames {renamed_names} names (at least {MIN_RENAMED_NAMES} expected)")
    return {
        "package": package,
        "debuggable": debuggable,
        "debug_signed": debug_signed,
        "native_abis": sorted(abis),
        "renamed_names": renamed_names,
        "problems": problems,
    }


def native_abis(names: list[str]) -> set[str]:
    return {name.split("/")[1] for name in names if name.startswith("lib/") and name.count("/") >= 2}


def screen_size(wm_output: str) -> tuple[int, int]:
    match = re.search(r"(\d+)x(\d+)", wm_output)
    if match is None:
        raise SmokeFailure(f"wm size printed no size: {wm_output.strip()!r}")
    return int(match.group(1)), int(match.group(2))


def parse_hierarchy(raw: str) -> ET.Element | None:
    start = raw.find("<?xml")
    end = raw.rfind("</hierarchy>")
    if start == -1 or end == -1:
        return None
    return ET.fromstring(raw[start : end + len("</hierarchy>")])


def center(node: ET.Element) -> tuple[int, int]:
    match = _BOUNDS.fullmatch(node.get("bounds", ""))
    if match is None:
        raise SmokeFailure(f"a node has no bounds: {dict(node.attrib)!r}")
    x1, y1, x2, y2 = (int(value) for value in match.groups())
    return (x1 + x2) // 2, (y1 + y2) // 2


def on_screen(node: ET.Element, screen: tuple[int, int]) -> bool:
    match = _BOUNDS.fullmatch(node.get("bounds", ""))
    if match is None:
        return False
    x1, y1, x2, y2 = (int(value) for value in match.groups())
    width, height = screen
    return x1 >= 0 and y1 >= 0 and x2 <= width and y2 <= height and x2 > x1 and y2 > y1


def find(root: ET.Element, screen: tuple[int, int], *, text: str | None = None, contains: str | None = None,
         desc: str | None = None, pattern: re.Pattern | None = None, clickable: bool = False) -> ET.Element | None:
    """The first node on screen that matches. Off-screen nodes (the closed drawer) never match."""
    for node in root.iter("node"):
        if not on_screen(node, screen):
            continue
        if clickable and node.get("clickable") != "true":
            continue
        if text is not None and node.get("text") == text:
            return node
        if contains is not None and contains in node.get("text", ""):
            return node
        if desc is not None and node.get("content-desc") == desc:
            return node
        if pattern is not None and pattern.search(node.get("text", "")):
            return node
    return None


def composer(root: ET.Element, screen: tuple[int, int]) -> ET.Element | None:
    """The bottom-most text field on screen: the chat composer (the drawer's search field is off screen)."""
    fields = [node for node in root.iter("node")
              if node.get("class") == "android.widget.EditText" and on_screen(node, screen)]
    if not fields:
        return None
    return max(fields, key=lambda node: center(node)[1])


def prompt_for_shell(text: str) -> str:
    """`adb shell input text` wants %s for a space."""
    return text.replace(" ", "%s")


def redact(text: str) -> str:
    """Saved logs and UI dumps keep no token, password or authorization value."""
    return _SECRET.sub(lambda match: f"{match.group(1)}{match.group(2)}[REDACTED]", text)


def crash_lines(log: str) -> list[str]:
    return [line for line in log.splitlines() if _CRASH.search(line)]


def first_match(*nodes: ET.Element | None) -> ET.Element | None:
    """The first node that was found. Compared with None: an element without children is falsy."""
    return next((node for node in nodes if node is not None), None)


def poll(what: str, probe, timeout_s: float, fetch, check=lambda: None, *, clock=time.monotonic,
         sleep=time.sleep, interval_s: float = 2.0):
    deadline = clock() + timeout_s
    while True:
        check()
        found = probe(fetch())
        if found is not None:
            return found
        if clock() >= deadline:
            raise SmokeFailure(f"timed out after {timeout_s:g}s waiting for {what}")
        sleep(interval_s)


def one_apk(directory: str) -> Path:
    paths = sorted(glob(str(Path(directory) / "*.apk")))
    if len(paths) != 1:
        raise SmokeFailure(f"expected one smoke APK in {directory}, found {len(paths)}")
    return Path(paths[0])


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def run_tool(path: Path, *args: str) -> str:
    return subprocess.run([str(path), *args], capture_output=True, text=True, check=True, timeout=300).stdout


# --- verify-apk ----------------------------------------------------------------------------------


def verify_apk(args: argparse.Namespace) -> int:
    apk = one_apk(args.apk_dir)
    tools = Path(args.build_tools)
    badging = run_tool(tools / "aapt2", "dump", "badging", str(apk))
    manifest = run_tool(tools / "aapt2", "dump", "xmltree", "--file", "AndroidManifest.xml", str(apk))
    signer = run_tool(tools / "apksigner", "verify", "--print-certs", str(apk))
    with zipfile.ZipFile(apk) as archive:
        names = archive.namelist()
    mapping = Path(args.mapping)
    renamed = sum(1 for line in mapping.read_text().splitlines() if " -> " in line) if mapping.is_file() else 0
    identity = parse_identity(
        badging, manifest, signer, native_abis(names),
        has_jni=f"lib/{ABI_DIR}/liblomio_jni.so" in names, renamed_names=renamed,
    )
    identity.update({"apk": apk.name, "apk_sha256": sha256(apk)})
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    (out / "identity.json").write_text(json.dumps(identity, indent=2) + "\n")
    print(json.dumps(identity, indent=2))
    if identity["problems"]:
        raise SmokeFailure("; ".join(identity["problems"]))
    return 0


# --- run -----------------------------------------------------------------------------------------


class Smoke:
    """Drives the installed smoke app through the UI and keeps the evidence of each step."""

    def __init__(self, out: Path, model: Path) -> None:
        self.out = out
        self.model = model
        self.frames = 0
        self.expect_running = False
        self.screen: tuple[int, int] = (0, 0)
        self.steps: list[dict] = []
        (out / "frames").mkdir(parents=True, exist_ok=True)

    # device ----------------------------------------------------------------------------------

    def adb(self, *args: str, timeout: float = 60, check: bool = True) -> str:
        return subprocess.run(["adb", *args], capture_output=True, text=True, timeout=timeout, check=check).stdout

    def shell(self, *args: str, timeout: float = 60, check: bool = True) -> str:
        return self.adb("shell", *args, timeout=timeout, check=check)

    def logcat(self) -> str:
        return self.shell("logcat", "-d", "-v", "time", timeout=120, check=False)

    def pid(self) -> str:
        return self.shell("pidof", "-s", PACKAGE, timeout=30, check=False).strip()

    def assert_running(self, what: str) -> None:
        if self.expect_running and not self.pid():
            crashes = "; ".join(crash_lines(self.logcat())[:5]) or "no crash line in logcat"
            raise SmokeFailure(f"{PACKAGE} stopped while waiting for {what}: {crashes}")

    def dump(self) -> ET.Element:
        # Written to a device file and read back: the dump to /dev/tty gave no XML on the hosted emulator. The
        # status line uiautomator prints is kept, so a failure names its cause.
        status = ""
        for _ in range(3):
            status = self.shell("uiautomator", "dump", DUMP_PATH, timeout=45, check=False)
            root = parse_hierarchy(self.shell("cat", DUMP_PATH, timeout=30, check=False))
            if root is not None:
                return root
            time.sleep(1)
        raise SmokeFailure(f"uiautomator returned no window hierarchy three times: {redact(status.strip()[:200])}")

    def wait(self, what: str, probe, timeout_s: float = 90) -> ET.Element:
        return poll(what, probe, timeout_s, fetch=self.dump, check=lambda: self.assert_running(what))

    def maybe_wait(self, what: str, probe, timeout_s: float) -> ET.Element | None:
        """Like wait, but returns None at the deadline: for a step with a fallback."""
        try:
            return self.wait(what, probe, timeout_s)
        except SmokeFailure:
            return None

    def tap(self, node: ET.Element) -> None:
        x, y = center(node)
        self.shell("input", "tap", str(x), str(y))

    def frame(self, name: str) -> None:
        self.frames += 1
        png = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60, check=True).stdout
        (self.out / "frames" / f"{self.frames:02d}-{name}.png").write_bytes(png)

    def back(self) -> None:
        self.shell("input", "keyevent", "KEYCODE_BACK")

    def step(self, name: str, action) -> None:
        started = time.monotonic()
        try:
            action()
        except SmokeFailure as failure:
            self.steps.append({"name": name, "ok": False, "detail": str(failure),
                               "seconds": round(time.monotonic() - started, 1)})
            raise
        self.steps.append({"name": name, "ok": True, "seconds": round(time.monotonic() - started, 1)})

    # app -------------------------------------------------------------------------------------

    def prepare(self, apk: Path) -> None:
        self.adb("wait-for-device", timeout=300)
        self.shell("svc", "power", "stayon", "true", check=False)
        self.shell("input", "keyevent", "KEYCODE_WAKEUP", check=False)
        self.shell("wm", "dismiss-keyguard", check=False)
        self.adb("install", "-r", "-g", str(apk), timeout=300)
        if "package:" not in self.shell("pm", "path", PACKAGE, check=False):
            raise SmokeFailure(f"{PACKAGE} did not install")
        self.adb("push", str(self.model), f"/sdcard/Download/{MODEL_FILE}", timeout=300)
        self.shell("am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE",
                   "-d", f"file:///sdcard/Download/{MODEL_FILE}", check=False)
        self.screen = screen_size(self.shell("wm", "size"))
        self.shell("logcat", "-c", check=False)

    def launch(self) -> None:
        self.shell("am", "start", "-W", "-n", f"{PACKAGE}/{ACTIVITY}")
        poll(f"{PACKAGE} to start", lambda _: True if self.pid() else None, 60, fetch=lambda: None)
        self.expect_running = True

    # traversal -------------------------------------------------------------------------------

    def run_traversal(self) -> None:
        self.step("launch and get past onboarding", self.onboarding)
        self.step("Settings, twice", lambda: [self.visit_settings(round_) for round_ in (1, 2)])
        self.step("Models: import the tiny GGUF through the system picker", self.import_model)
        self.step("choose the imported model and wait for it to load", self.load_model)
        self.step("send a brief chat and see the reply finish", self.chat)

    def open_menu(self) -> None:
        self.tap(self.wait("the navigation menu button", lambda r: find(r, self.screen, desc="Open menu"), 60))

    def onboarding(self) -> None:
        # OnboardingScreen.kt: WELCOME has only "Get started"; PICK, the next step, has "Skip for now". A launch
        # that finished onboarding before goes straight to the chat. An element with no children is falsy, so each
        # probe is compared with None rather than tested with `or`.
        first = self.wait("the first screen (onboarding or chat)",
                          lambda r: first_match(find(r, self.screen, text="Get started"),
                                                find(r, self.screen, text="Skip for now"),
                                                find(r, self.screen, desc="Open menu")),
                          timeout_s=120)
        if first.get("text") == "Get started":
            self.tap(first)
            first = self.wait("the model step of onboarding",
                              lambda r: first_match(find(r, self.screen, text="Skip for now"),
                                                    find(r, self.screen, desc="Open menu")),
                              timeout_s=60)
        if first.get("text") == "Skip for now":
            self.tap(first)
        self.wait("the chat after onboarding", lambda r: find(r, self.screen, desc="Open menu"), 60)
        self.frame("chat-first-screen")

    def visit_settings(self, round_: int) -> None:
        self.open_menu()
        # The drawer's label is a Text; clickable is on its parent row, so the text alone is matched.
        self.tap(self.wait("the Settings drawer item", lambda r: find(r, self.screen, text="Settings"), 30))
        time.sleep(3)
        self.assert_running("the Settings screen")
        self.frame(f"settings-{round_}")
        self.back()
        self.wait("the chat after Settings", lambda r: find(r, self.screen, desc="Open menu"), 60)

    def visit_models(self) -> None:
        self.open_menu()
        self.tap(self.wait("the Models drawer item", lambda r: find(r, self.screen, text="Models"), 30))
        # The section heading is in the dump; the "Add model" label is not (see import_model).
        self.wait("the Models screen", lambda r: find(r, self.screen, text="On this device"), 60)
        self.frame("models")

    def import_model(self) -> None:
        self.visit_models()
        # "Import local file" is an item of the "Add model" menu (ModelsScreen.kt). On the hosted emulator the
        # extended FAB's label was missing from uiautomator's dump, though the frame showed it: if the label is
        # not found, tap the FAB where the frame shows it (bottom end, 79% across and 93% down the screen).
        fab = self.maybe_wait("the Add model button", lambda r: find(r, self.screen, text="Add model"), 20)
        if fab is not None:
            self.tap(fab)
        else:
            width, height = self.screen
            self.shell("input", "tap", str(int(width * 0.79)), str(int(height * 0.933)))
        self.tap(self.wait("the Import local file menu item", lambda r: find(r, self.screen, text="Import local file"), 30))
        self.pick_model_file()
        self.wait("the imported model in the Models list", lambda r: find(r, self.screen, pattern=MODEL_ROW), 180)
        self.frame("models-imported")
        self.back()
        self.wait("the chat after the import", lambda r: find(r, self.screen, desc="Open menu"), 60)

    def pick_model_file(self) -> None:
        """The system picker opens on Recent or Downloads. Tap the pushed file, going to Downloads if needed."""
        node = self.maybe_wait("the pushed model in the picker", lambda r: find(r, self.screen, text=MODEL_FILE), 20)
        if node is None:
            self.tap(self.wait("the picker's roots button", lambda r: find(r, self.screen, desc="Show roots"), 30))
            self.tap(self.wait("Downloads in the picker's roots", lambda r: find(r, self.screen, text="Downloads"), 30))
            node = self.wait("the pushed model in Downloads", lambda r: find(r, self.screen, text=MODEL_FILE), 60)
        self.tap(node)

    def load_model(self) -> None:
        self.wait("the chat with a Choose model button", lambda r: find(r, self.screen, desc="Choose model"), 60)
        self.tap(self.wait("the Choose model button", lambda r: find(r, self.screen, desc="Choose model"), 30))
        self.tap(self.wait("the imported model in the chooser",
                           lambda r: find(r, self.screen, pattern=MODEL_ROW), 60))
        # Not loaded while the chat says "Loading …" or still offers "Load <model>" in its empty state.
        not_loaded = re.compile(r"^(Loading|Load )")

        def loaded(root: ET.Element) -> ET.Element | None:
            if find(root, self.screen, pattern=not_loaded) is not None:
                return None
            return find(root, self.screen, desc="Send")

        self.wait("the model to finish loading", loaded, timeout_s=300)
        self.frame("model-loaded")

    def chat(self) -> None:
        field = self.wait("the message composer", lambda r: composer(r, self.screen), 60)
        self.tap(field)
        time.sleep(1)
        self.shell("input", "text", prompt_for_shell(PROMPT))
        time.sleep(1)
        self.tap(self.wait("the Send button", lambda r: find(r, self.screen, desc="Send"), 30))
        self.wait("the reply's tok/s line", lambda r: find(r, self.screen, contains="tok/s"), timeout_s=420)
        self.frame("chat-reply")
        self.assert_running("the finished reply")


def run_smoke(args: argparse.Namespace) -> int:
    apk = one_apk(args.apk_dir)
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    summary: dict = {"package": PACKAGE, "apk": apk.name, "result": "fail"}
    smoke = Smoke(out, Path(args.model))
    try:
        smoke.prepare(apk)
        smoke.step("launch the smoke app", smoke.launch)
        smoke.run_traversal()
        crashes = crash_lines(smoke.logcat())
        if crashes:
            raise SmokeFailure("crash lines in logcat: " + "; ".join(crashes[:5]))
        summary["result"] = "pass"
    except (SmokeFailure, subprocess.SubprocessError, OSError) as failure:
        summary["failure"] = str(failure)
        try:
            smoke.frame("failure")
            (out / "ui-failure.xml").write_text(redact(ET.tostring(smoke.dump(), encoding="unicode")))
        except (SmokeFailure, subprocess.SubprocessError, OSError) as evidence_error:
            summary["evidence_error"] = str(evidence_error)
    finally:
        try:
            log = smoke.logcat()
        except (subprocess.SubprocessError, OSError) as log_error:
            log = f"logcat could not be read: {log_error}"
        (out / "logcat.txt").write_text(redact(log))
        summary.update(steps=smoke.steps, frames=smoke.frames, crash_lines=crash_lines(log)[:20])
        (out / "summary.json").write_text(json.dumps(summary, indent=2) + "\n")
    print(json.dumps({"result": summary["result"], "steps": len(smoke.steps)}))
    return 0 if summary["result"] == "pass" else 1


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Minified smoke for the hosted emulator.")
    commands = parser.add_subparsers(dest="command", required=True)

    verify = commands.add_parser("verify-apk", help="check the smoke APK before install")
    verify.add_argument("--apk-dir", required=True)
    verify.add_argument("--build-tools", required=True)
    verify.add_argument("--mapping", required=True)
    verify.add_argument("--out", required=True)

    run = commands.add_parser("run", help="install, drive the UI and check the reply")
    run.add_argument("--apk-dir", required=True)
    run.add_argument("--model", required=True)
    run.add_argument("--out", required=True)

    args = parser.parse_args(argv)
    try:
        return verify_apk(args) if args.command == "verify-apk" else run_smoke(args)
    except SmokeFailure as failure:
        print(f"::error::{failure}")
        return 1


if __name__ == "__main__":
    sys.exit(main())
