# Recommended models (refreshed 2026-12-02)

The starter list on the Models screen and in onboarding lives in
`android/app/src/main/assets/recommended_models.json`. This page records how the current
list was chosen, so the next refresh can repeat it. Everything below was read from the
Hugging Face API and file pages on 2026-12-02; sizes are bytes of the exact file.

## How to refresh

1. Search Hugging Face for new small instruct models (sort by created/trending, filter
   `text-generation` / `image-text-to-text`) and pick candidates per tier.
2. Check the architecture is supported by the llama.cpp revision pinned in
   `android/llama/llama.cpp` (list below), and that a vision model's projector type exists in
   `tools/mtmd/clip-impl.h` at that revision.
3. Edit the JSON (one object per model; the order is the display order). Use the repo's
   latest commit as `revision` so the size and sha256 can never drift from what the app
   downloads.
4. Run `python3 -I scripts/verify-recommended-models.py` (checks each file, size and sha256 at
   the pinned revision), then `testDebugUnitTest` (the catalog test parses the file).

## llama.cpp support at the pinned revision

The submodule points at llama.cpp commit `cd959bae99ff` (2026-11-04, "bump version to 0.9.0").
Read from that revision on GitHub:

| Need | Where | Result |
|---|---|---|
| `qwen35` (Qwen3.5 text) | `src/llama-arch.cpp` | supported |
| `gemma4` (Gemma 4) | `src/llama-arch.cpp` | supported |
| `lfm3` (LFM3) | `src/llama-arch.cpp` | supported |
| Qwen3.5 vision projector | `conversion/qwen3vl.py` registers `Qwen3_5ForConditionalGeneration`; `qwen3vl_merger` in `tools/mtmd/clip-impl.h` | supported |
| Gemma 4 vision projector | `gemma4v` in `tools/mtmd/clip-impl.h`, `tools/mtmd/models/gemma4v.cpp` | supported |
| libmtmd in the app's build | `android/llama/src/main/cpp/CMakeLists.txt` links `mtmd` | yes |

No bump is needed for the chosen list.

## Chosen list (6 entries)

Quant rule kept from the previous list: Q4_0 for models of 3B and up (the ARM kernels repack
it), Q4_K_M below that; LFM3 uses its own quantization-aware Q4_0 build. All files are the
publisher's GGUF at a pinned commit; vision models download the projector next to the weights.
"Native context" is the training context from the GGUF header; the app opens chats at 4096.

| Tier | Model | Repo / file | Weights | Projector | Quant | Min RAM | License | Created | Native ctx | Vision |
|---|---|---|---|---|---|---|---|---|---|---|
| tiny | LFM3 1.7B | [LiquidAI/LFM3-1.7B-GGUF](https://huggingface.co/LiquidAI/LFM3-1.7B-GGUF) `LFM3-1.7B-QAD-Q4_0.gguf` | 1,049,615,680 | none | Q4_0 (QAD) | 3 GB | LFM Open License v1.0 | 2026-10-24 | 262,144 | no |
| tiny | Qwen3.5 2B | [unsloth/Qwen3.5-2B-GGUF](https://huggingface.co/unsloth/Qwen3.5-2B-GGUF) `Qwen3.5-2B-Q4_K_M.gguf` | 1,280,835,840 | `mmproj-F16.gguf` 668,227,264 | Q4_K_M | 4 GB | Apache-2.0 | 2026-02-28 | 262,144 | yes |
| small | Gemma 4 E2B | [ggml-org/gemma-4-E2B-it-GGUF](https://huggingface.co/ggml-org/gemma-4-E2B-it-GGUF) `gemma-4-E2B-it-Q4_0.gguf` | 2,841,481,184 | `mmproj-gemma-4-E2B-it-Q8_0.gguf` 557,368,096 | Q4_0 | 6 GB | Apache-2.0 | 2026-04-01 | 131,072 | yes |
| small | Qwen3.5 4B | [unsloth/Qwen3.5-4B-GGUF](https://huggingface.co/unsloth/Qwen3.5-4B-GGUF) `Qwen3.5-4B-Q4_0.gguf` | 2,583,221,408 | `mmproj-F16.gguf` 672,423,616 | Q4_0 | 6 GB | Apache-2.0 | 2026-03-02 | 262,144 | yes |
| medium | Gemma 4 E4B | [ggml-org/gemma-4-E4B-it-GGUF](https://huggingface.co/ggml-org/gemma-4-E4B-it-GGUF) `gemma-4-E4B-it-Q4_0.gguf` | 4,590,807,392 | `mmproj-gemma-4-E4B-it-Q8_0.gguf` 559,874,848 | Q4_0 | 8 GB | Apache-2.0 | 2026-04-01 | 131,072 | yes |
| medium | Qwen3.5 9B | [unsloth/Qwen3.5-9B-GGUF](https://huggingface.co/unsloth/Qwen3.5-9B-GGUF) `Qwen3.5-9B-Q4_0.gguf` | 5,379,417,312 | `mmproj-F16.gguf` 918,166,080 | Q4_0 | 12 GB | Apache-2.0 | 2026-02-28 | 262,144 | yes |

Notes:

- The "Created" column is the creation date of the GGUF repo. The upstream checkpoints are
  [Qwen/Qwen3.5-4B](https://huggingface.co/Qwen/Qwen3.5-4B) (2026-02-27),
  [google/gemma-4-E2B-it](https://huggingface.co/google/gemma-4-E2B-it) and
  [google/gemma-4-E4B-it](https://huggingface.co/google/gemma-4-E4B-it) (both 2026-03-02) and
  [LiquidAI/LFM3-1.7B](https://huggingface.co/LiquidAI/LFM3-1.7B) (2026-10-23).
- "Tier" follows the weights (tiny < 1.5 GB, small about 2-3 GB, medium 4-6 GB); the total
  download of a vision model also includes the projector, and that total is what the app shows.
- "Min RAM" is a hint for the UI, not a measurement: roughly file size plus a 4k-token KV cache
  plus Android's own footprint, rounded to a phone RAM size. The app still runs its own
  memory-fit check on the device.
- Gemma 4 E2B/E4B store roughly 5B/8B parameters with per-layer embeddings but compute with
  2.3B/4.5B "effective" parameters (model card), which is why a 2B-class model is a 2.8 GB file.
- LFM3 is the only entry that is not Apache-2.0: it uses Liquid AI's own LFM Open License
  (model card: `license: other`, `lfm1.0`). Lomio only links to it; the user downloads it.
- Every vision model here is natively multimodal; the app attaches the projector automatically.
  Gemma 4 E2B/E4B also accept audio upstream, which Lomio does not use.
- File sizes, sha256 and the pinned commits were re-checked with
  `scripts/verify-recommended-models.py`, and every file answers HTTP 200 at
  `resolve/<commit>/<file>` with the expected `Content-Length`.

## Considered and not chosen

| Model | Why not |
|---|---|
| Qwen3.5 0.8B ([unsloth](https://huggingface.co/unsloth/Qwen3.5-0.8B-GGUF), 532 MB) | Too weak to recommend as a chat model; LFM3 1.7B covers the low-RAM tier. Still easy to find through Hugging Face search. |
| Gemma 4 E2B/E4B QAT ([google/gemma-4-E4B-it-qat-q4_0-gguf](https://huggingface.co/google/gemma-4-E4B-it-qat-q4_0-gguf)) | Better quality-aware Q4_0, but 5.15 GB weights and a 0.99 GB BF16-only projector (E4B), 3.35 GB for E2B; the plain Q4_0 builds fit their tiers. A good swap when the target phones are bigger. |
| Gemma 4 12B QAT ([google/gemma-4-12B-it-qat-q4_0-gguf](https://huggingface.co/google/gemma-4-12B-it-qat-q4_0-gguf), 6.98 GB) | Beyond the 4-6 GB medium tier. |
| Granite 4.2 3B ([ibm-granite/granite-4.2-3b-GGUF](https://huggingface.co/ibm-granite/granite-4.2-3b-GGUF), 2.13 GB Q4_0, Apache-2.0, 2026-08-12) | Supported (`granite`), but text-only and not clearly ahead of the Qwen3.5 4B / Gemma 4 E2B pair. |
| MiniCPM5 2B ([openbmb/MiniCPM5-2B-GGUF](https://huggingface.co/openbmb/MiniCPM5-2B-GGUF), 1.56 GB Q4_K_M, Apache-2.0, 2026-09-05) | Text only; the list already has two models at this size. |
| LFM3-VL 2B ([LiquidAI/LFM3-VL-2B-GGUF](https://huggingface.co/LiquidAI/LFM3-VL-2B-GGUF)) | Supported (`lfm3vl`), but the same license caveat and Qwen3.5 2B already covers small vision. |
| Qwen3.6 / Qwen3.8 families | Only large models (27B and bigger, MoE) turned up on Hugging Face searches today; no phone-sized release found. |
| Previous list: Gemma 3 1B/4B, Qwen3 1.7B, Llama 3.2 3B | Superseded by Gemma 4 and Qwen3.5 (2024-2025 releases). Already-downloaded copies keep working; they are ordinary rows in the user's library. |

## Deferred

- **Microsoft Aion-1.0-Instruct 2.3B** ([model](https://huggingface.co/microsoft/Aion-1.0-Instruct-2.3B),
  MIT, 2026-11-18): newest small instruct model found, but the architecture (`aion_instruct`)
  does not exist in `src/llama-arch.cpp` at the pinned llama.cpp revision and there is no
  publisher GGUF yet (only community conversions). Revisit after a llama.cpp bump.
- Remote catalog refresh (fetching this list from a server) was out of scope for this change;
  the JSON asset is the single place to edit.

## Sources

- Hugging Face model, tree and file pages linked above (read via the public API on 2026-12-02).
- llama.cpp at the pinned commit: [`src/llama-arch.cpp`](https://github.com/ggml-org/llama.cpp/blob/cd959bae99ff4bed22bef2604f45241c09bbb8c8/src/llama-arch.cpp),
  [`tools/mtmd/clip-impl.h`](https://github.com/ggml-org/llama.cpp/blob/cd959bae99ff4bed22bef2604f45241c09bbb8c8/tools/mtmd/clip-impl.h),
  [`conversion/qwen3vl.py`](https://github.com/ggml-org/llama.cpp/blob/cd959bae99ff4bed22bef2604f45241c09bbb8c8/conversion/qwen3vl.py).
- Web search for "best small on-device LLM" in late 2026 surfaced Gemma 4 E2B/E4B and
  Qwen3.5 4B and smaller as the usual picks, e.g.
  [pinggy.io](https://pinggy.io/blog/small_llms_that_fit_in_8gb_memory/),
  [vdf.ai](https://vdf.ai/blog/local-llm-android-iphone/) and
  [localaimaster.com](https://localaimaster.com/blog/small-language-models-guide-2026).
  These are blog posts, used only as a directional cross-check, not for any number above.
