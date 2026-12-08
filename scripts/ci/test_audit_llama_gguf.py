"""Tests of audit-llama-gguf.py on a tiny made-up source tree: each way it must fail, and the pass.

usage: python3 -I scripts/ci/test_audit_llama_gguf.py
"""
import importlib.util
import tempfile
import unittest
from pathlib import Path

_spec = importlib.util.spec_from_file_location("audit", Path(__file__).with_name("audit-llama-gguf.py"))
audit = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(audit)

MACROS = """
#define KEY_NAME     "general.name"
#define KEY_N_EMBD   "clip.%s.embedding_length"
#define KEY_USE_GELU "clip.use_gelu"
"""

READER = """
void get_bool(const std::string & key, bool & output) { output = gguf_get_val_bool(ctx, i); }
void get_u32(const std::string & key, int & output) { output = gguf_get_val_u32(ctx, i); }
void get_string(const std::string & key, std::string & output) { output = gguf_get_val_str(ctx, i); }
static void load() {
    // get_u32("commented.out", x);
    LOG("url: http://example.invalid"); get_string(KEY_NAME, name);
    const char * prefix = is_vision ? "vision" : (is_audio ? "audio" : "gen.audio");
    get_u32(mtmd_format(KEY_N_EMBD, prefix), n);
    get_bool(KEY_USE_GELU, gelu, false);
}
"""

KOTLIN = """
object GgufHeader {
  private val PROJECTOR_KEY_TYPES: Map<String, Int> = buildMap {
    fun typed(type: Int, vararg keys: String) {
      for (key in keys) put(key, type)
    }
    typed(
      T_BOOL,
      "clip.use_gelu",
    )
    typed(T_STRING, "general.name")
    for (modality in listOf("vision", "audio", "gen.audio")) {
      for (name in listOf("embedding_length")) {
        put("clip.$modality.$name", T_UINT32)
      }
    }
  }

  private val BLOCK_SIZES =
    intArrayOf(
      1, 1, 32,
    )
  private val TYPE_SIZES =
    intArrayOf(
      4, 2, 18,
    )
}
"""

REVIEWED = {"tools/mtmd/mtmd-model.cpp": 3, "src/llama.cpp": 1}


class AuditTest(unittest.TestCase):
    def setUp(self):
        self._dir = tempfile.TemporaryDirectory()
        self.root = Path(self._dir.name)
        self.write(f"{audit.LLAMA}/{audit.PROJECTOR_READER}", READER)
        self.write(f"{audit.LLAMA}/{audit.PROJECTOR_MACROS}", MACROS)
        self.write(f"{audit.LLAMA}/{audit.GGML_HEADER}", "GGML_TYPE_COUNT = 3,\n")
        self.write(f"{audit.LLAMA}/src/llama.cpp", "auto v = gguf_get_val_u16(ctx, k); // gguf_get_val_u32\n")
        self.write(f"{audit.LLAMA}/common/common.cpp", "")
        self.write(f"{audit.LLAMA}/tools/mtmd/tests/test.cpp", "gguf_get_val_u32(ctx, k);\n")
        self.write(audit.GGUF_HEADER, KOTLIN)

    def tearDown(self):
        self._dir.cleanup()

    def write(self, relative, text):
        path = self.root / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8")

    def problems(self):
        return audit.audit(self.root, REVIEWED)

    def assertOneProblemMentions(self, *words):
        found = self.problems()
        self.assertTrue(any(all(w in p for w in words) for p in found), found)

    def reader(self, extra):
        self.write(f"{audit.LLAMA}/{audit.PROJECTOR_READER}", READER.replace("static void load() {", "static void load() {\n" + extra))

    def test_a_matching_tree_passes(self):
        self.assertEqual([], self.problems())

    def test_a_new_projector_key_fails(self):
        self.reader('    get_u32("clip.vision.new_thing", n);')
        self.assertOneProblemMentions("not checked", "clip.vision.new_thing", "UINT32")

    def test_a_removed_projector_key_fails(self):
        self.write(f"{audit.LLAMA}/{audit.PROJECTOR_READER}", READER.replace("get_bool(KEY_USE_GELU, gelu, false);", ""))
        self.assertOneProblemMentions("no longer read", "clip.use_gelu")

    def test_a_retyped_projector_key_fails(self):
        self.write(f"{audit.LLAMA}/{audit.PROJECTOR_READER}", READER.replace("get_bool(KEY_USE_GELU", "get_u32(KEY_USE_GELU"))
        self.assertOneProblemMentions("type differs", "clip.use_gelu")

    def test_a_key_built_at_run_time_fails(self):
        self.reader("    get_u32(some_key, n);")
        self.assertOneProblemMentions("can't tell which key")

    def test_a_format_argument_it_cannot_expand_fails(self):
        self.reader("    get_u32(mtmd_format(KEY_N_EMBD, other), n);")
        self.assertOneProblemMentions("can't expand")

    def prefix_line(self, replacement):
        line = 'const char * prefix = is_vision ? "vision" : (is_audio ? "audio" : "gen.audio");'
        self.assertIn(line, READER)
        self.write(f"{audit.LLAMA}/{audit.PROJECTOR_READER}", READER.replace(line, replacement))

    def test_a_new_modality_prefix_fails(self):
        self.prefix_line('const char * prefix = is_vision ? "vision" : (is_audio ? "audio" : (is_video ? "video" : "gen.audio"));')
        self.assertOneProblemMentions("`prefix`", "new: video", "gone: none")

    def test_a_removed_modality_prefix_fails(self):
        self.prefix_line('const char * prefix = is_vision ? "vision" : "audio";')
        self.assertOneProblemMentions("`prefix`", "new: none", "gone: gen.audio")

    def test_a_prefix_assignment_that_cannot_be_found_fails(self):
        self.prefix_line("const std::string prefix = modality_name(model);")
        self.assertOneProblemMentions("assignment of `prefix` not found")

    def test_a_prefix_assigned_only_in_another_block_fails(self):
        self.write(
            f"{audit.LLAMA}/{audit.PROJECTOR_READER}",
            READER + "static void more(const char * prefix) {\n    get_u32(mtmd_format(KEY_N_EMBD, prefix), n);\n}\n",
        )
        self.assertOneProblemMentions("assignment of `prefix` not found in the block")

    def test_a_prefix_branch_that_is_not_a_literal_fails(self):
        self.prefix_line('const char * prefix = is_video ? video_name : is_vision ? "vision" : is_audio ? "audio" : "gen.audio";')
        self.assertOneProblemMentions("`prefix`", "can't read", "video_name")

    def test_a_prefix_changed_after_its_assignment_fails(self):
        self.prefix_line(
            'const char * prefix = is_vision ? "vision" : (is_audio ? "audio" : "gen.audio");\n'
            '    if (is_video) { prefix = "video"; }'
        )
        self.assertOneProblemMentions("`prefix` is changed")

    def test_a_getter_passed_around_instead_of_called_fails(self):
        self.reader("    auto f = &loader::get_u32;")
        self.assertOneProblemMentions("not plain calls")

    def test_a_renamed_reader_fails(self):
        (self.root / audit.LLAMA / audit.PROJECTOR_READER).unlink()
        self.assertOneProblemMentions(audit.PROJECTOR_READER, "missing")

    def test_a_new_tensor_type_fails(self):
        self.write(f"{audit.LLAMA}/{audit.GGML_HEADER}", "GGML_TYPE_COUNT = 4,\n")
        self.assertOneProblemMentions("BLOCK_SIZES has 3", "4 tensor types")

    def test_a_new_raw_accessor_fails(self):
        self.write(f"{audit.LLAMA}/common/common.cpp", "gguf_get_val_str(ctx, k);\n")
        self.assertOneProblemMentions("common/common.cpp", "reviewed 0, now 1")

    def test_a_file_that_lost_its_accessors_fails(self):
        self.write(f"{audit.LLAMA}/src/llama.cpp", "")
        self.assertOneProblemMentions("src/llama.cpp", "reviewed 1, now 0")

    def test_a_missing_kotlin_table_fails(self):
        self.write(audit.GGUF_HEADER, KOTLIN.replace("PROJECTOR_KEY_TYPES", "OTHER"))
        self.assertOneProblemMentions("PROJECTOR_KEY_TYPES not found")


if __name__ == "__main__":
    unittest.main()
