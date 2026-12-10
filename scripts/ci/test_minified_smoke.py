"""Unit tests for scripts/ci/minified-smoke.py: the pure checks, with no emulator and no clock."""

import importlib.util
from pathlib import Path
import re
import tempfile
import unittest
import xml.etree.ElementTree as ET
import zipfile


SCRIPT = Path(__file__).resolve().parent / "minified-smoke.py"
SPEC = importlib.util.spec_from_file_location("minified_smoke", SCRIPT)
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)

SCREEN = (1080, 2400)


def node(*, bounds="[0,0][100,100]", **attributes):
    element = ET.Element("node")
    element.set("bounds", bounds)
    for name, value in attributes.items():
        element.set(name.replace("_", "-"), value)
    return element


def hierarchy(*nodes):
    root = ET.Element("hierarchy")
    for item in nodes:
        root.append(item)
    return root


GOOD_BADGING = "package: name='dev.lomio.smoke' versionCode='2' versionName='1.1.0-smoke'"
GOOD_MANIFEST = "A: android:debuggable(0x0101000f)=(type 0x12)0x0\n"
GOOD_SIGNER = "Signer #1 certificate DN: CN=Android Debug, O=Android, C=US\n"


class IdentityTest(unittest.TestCase):
    def check(self, **changes):
        args = dict(badging=GOOD_BADGING, manifest=GOOD_MANIFEST, signer=GOOD_SIGNER,
                    abis={"x86_64"}, has_jni=True, renamed_names=1200)
        args.update(changes)
        return MODULE.parse_identity(**args)

    def test_a_debug_signed_x86_64_minified_non_debuggable_smoke_build_has_no_problems(self):
        identity = self.check()
        self.assertEqual([], identity["problems"])
        self.assertEqual("dev.lomio.smoke", identity["package"])
        self.assertEqual(["x86_64"], identity["native_abis"])

    def test_each_wrong_identity_or_missing_configuration_is_reported(self):
        cases = {
            "wrong id": dict(badging=GOOD_BADGING.replace(".smoke", ".debug")),
            "debuggable": dict(manifest="A: android:debuggable(0x0101000f)=(type 0x12)0xffffffff\n"),
            "release key": dict(signer="Signer #1 certificate DN: CN=Lomio\n"),
            "arm64 left in": dict(abis={"arm64-v8a", "x86_64"}),
            "no jni": dict(has_jni=False),
            "no mapping": dict(renamed_names=0),
        }
        for name, changes in cases.items():
            with self.subTest(name):
                self.assertTrue(self.check(**changes)["problems"])

    def test_native_abis_come_from_the_lib_folders_of_the_apk(self):
        names = ["lib/x86_64/liblomio_jni.so", "lib/x86_64/libllama.so", "classes.dex", "lib/arm64-v8a/x.so"]
        self.assertEqual({"x86_64", "arm64-v8a"}, MODULE.native_abis(names))
        self.assertEqual(set(), MODULE.native_abis(["classes.dex", "META-INF/MANIFEST.MF"]))

    def test_an_apk_zip_is_read_for_its_abis_and_jni_library(self):
        with tempfile.TemporaryDirectory() as directory:
            apk = Path(directory) / "app-smoke.apk"
            with zipfile.ZipFile(apk, "w") as archive:
                archive.writestr("lib/x86_64/liblomio_jni.so", b"")
                archive.writestr("classes.dex", b"")
            with zipfile.ZipFile(apk) as archive:
                self.assertEqual({"x86_64"}, MODULE.native_abis(archive.namelist()))


class SelectionTest(unittest.TestCase):
    def test_first_match_keeps_a_leaf_node_that_is_falsy(self):
        # A leaf element has no children, so bool() is False: the first probe must still win over the next.
        skip = node(text="Skip for now", bounds="[0,2000][1000,2100]")
        self.assertFalse(skip)
        self.assertIs(skip, MODULE.first_match(None, skip, node(content_desc="Open menu")))
        self.assertIsNone(MODULE.first_match(None, None))

    def test_find_matches_text_content_description_and_pattern_on_screen_only(self):
        send = node(content_desc="Send", bounds="[900,2200][1000,2300]")
        self.assertIs(send, MODULE.find(hierarchy(send), SCREEN, desc="Send"))
        row = node(text="smoke tiny model", bounds="[0,500][1000,600]")
        self.assertIs(row, MODULE.find(hierarchy(row), SCREEN, pattern=MODULE.MODEL_ROW))
        self.assertIsNone(MODULE.find(hierarchy(row), SCREEN, pattern=re.compile("other")))

    def test_off_screen_drawer_items_never_match(self):
        drawer = node(text="Models", clickable="true", bounds="[-900,300][0,400]")
        self.assertIsNone(MODULE.find(hierarchy(drawer), SCREEN, text="Models", clickable=True))
        onscreen = node(text="Models", clickable="true", bounds="[40,300][800,400]")
        self.assertIs(onscreen, MODULE.find(hierarchy(drawer, onscreen), SCREEN, text="Models", clickable=True))

    def test_clickable_filter_keeps_plain_labels_out_of_tap_targets(self):
        label = node(text="Settings", clickable="false", bounds="[40,300][800,400]")
        self.assertIsNone(MODULE.find(hierarchy(label), SCREEN, text="Settings", clickable=True))

    def test_composer_is_the_bottom_most_visible_text_field(self):
        drawer_search = node(**{"class": "android.widget.EditText"}, bounds="[-900,100][0,200]")
        composer = node(**{"class": "android.widget.EditText"}, bounds="[40,2100][1040,2250]")
        older = node(**{"class": "android.widget.EditText"}, bounds="[40,300][1040,400]")
        self.assertIs(composer, MODULE.composer(hierarchy(drawer_search, older, composer), SCREEN))
        self.assertIsNone(MODULE.composer(hierarchy(drawer_search), SCREEN))

    def test_a_node_without_bounds_is_never_on_screen(self):
        self.assertFalse(MODULE.on_screen(node(bounds=""), SCREEN))

    def test_screen_size_and_hierarchy_parsing(self):
        self.assertEqual((1080, 2400), MODULE.screen_size("Physical size: 1080x2400\n"))
        with self.assertRaises(MODULE.SmokeFailure):
            MODULE.screen_size("")
        raw = ("<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>\n"
               "<hierarchy rotation=\"0\"><node text=\"x\" bounds=\"[0,0][1,1]\" /></hierarchy>\n"
               "UI hierchary dumped to: /dev/tty\n")
        self.assertEqual("hierarchy", MODULE.parse_hierarchy(raw).tag)
        self.assertIsNone(MODULE.parse_hierarchy("ERROR: null root node"))

    def test_center_reads_bounds_and_fails_without_them(self):
        self.assertEqual((20, 40), MODULE.center(node(bounds="[10,20][30,60]")))
        with self.assertRaises(MODULE.SmokeFailure):
            MODULE.center(node(bounds="nope"))


class RedactionTest(unittest.TestCase):
    def test_token_password_and_authorization_values_are_redacted(self):
        self.assertEqual("token=[REDACTED] ok", MODULE.redact("token=glpat-abc ok"))
        self.assertEqual("Authorization: [REDACTED]", MODULE.redact("Authorization: Bearer xyz"))
        self.assertEqual("password:[REDACTED]", MODULE.redact("password:hunter2"))

    def test_other_text_is_kept(self):
        self.assertEqual("Imported smoke tiny model", MODULE.redact("Imported smoke tiny model"))


class ShellAndCrashTest(unittest.TestCase):
    def test_spaces_are_escaped_for_input_text(self):
        self.assertEqual("Once%supon%sa%stime", MODULE.prompt_for_shell("Once upon a time"))
        self.assertEqual("plain", MODULE.prompt_for_shell("plain"))

    def test_crash_lines_catch_our_process_only(self):
        log = "\n".join([
            "05-01 10:00:00.000 I ActivityManager: start",
            "05-01 10:00:01.000 E AndroidRuntime: FATAL EXCEPTION: main",
            "05-01 10:00:01.000 E AndroidRuntime: Process: dev.lomio.smoke, PID: 2",
            "05-01 10:00:02.000 F libc : Fatal signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), fault addr 0x0 in tid 9 (dev.lomio.smoke)",
            "05-01 10:00:03.000 E AndroidRuntime: Process: dev.lomio.debug, PID: 3",
        ])
        found = MODULE.crash_lines(log)
        self.assertEqual(3, len(found))
        self.assertFalse(any("dev.lomio.debug" in line for line in found))
        self.assertEqual([], MODULE.crash_lines("05-01 I ActivityManager: start"))


class IdentityFunctionTest(unittest.TestCase):
    def test_one_apk_accepts_exactly_one(self):
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaises(MODULE.SmokeFailure):
                MODULE.one_apk(directory)
            (Path(directory) / "a.apk").write_bytes(b"")
            self.assertEqual("a.apk", MODULE.one_apk(directory).name)
            (Path(directory) / "b.apk").write_bytes(b"")
            with self.assertRaises(MODULE.SmokeFailure):
                MODULE.one_apk(directory)


class PollTest(unittest.TestCase):
    class FakeClock:
        def __init__(self):
            self.now = 0.0

        def __call__(self):
            return self.now

        def sleep(self, seconds):
            self.now += seconds

    def test_returns_the_first_found_value(self):
        clock = self.FakeClock()
        answers = iter([None, None, "found"])
        self.assertEqual("found", MODULE.poll("x", lambda _: next(answers), 60, fetch=lambda: None,
                                              clock=clock, sleep=clock.sleep))
        self.assertEqual(4.0, clock.now)

    def test_times_out_and_names_what_it_waited_for(self):
        clock = self.FakeClock()
        with self.assertRaises(MODULE.SmokeFailure) as timed_out:
            MODULE.poll("the reply", lambda _: None, 10, fetch=lambda: None, clock=clock, sleep=clock.sleep)
        self.assertIn("timed out after 10s waiting for the reply", str(timed_out.exception))

    def test_a_stopped_process_ends_the_wait_at_once(self):
        clock = self.FakeClock()

        def stopped():
            raise MODULE.SmokeFailure("stopped")

        with self.assertRaises(MODULE.SmokeFailure):
            MODULE.poll("x", lambda _: None, 60, fetch=lambda: None, check=stopped, clock=clock, sleep=clock.sleep)
        self.assertEqual(0.0, clock.now)


if __name__ == "__main__":
    unittest.main()
