# Recommended models (refreshed 2026-12-02, Domyn Edge added 2026-12-08)

The starter list on the Models screen and in onboarding lives in
`android/app/src/main/assets/recommended_models.json`. This page records how the current
list was chosen, so the next refresh can repeat it. Hub metadata and file sizes were checked
on 2026-12-02 UTC (Domyn Edge on 2026-12-08); release dates come from the publishers. Sizes are exact bytes.

## How to refresh

1. Search Hugging Face for new small instruct models (sort by created/trending, filter
   `text-generation` / `image-text-to-text`) and pick candidates per tier.
2. Check the architecture is supported by the llama.cpp revision pinned in
   `android/llama/llama.cpp` (list below), and that a vision model's projector type exists in
   `tools/mtmd/mtmd-impl.h` at that revision.
3. Edit the JSON in display order. Pin the verified Hub commit so sizes and SHA-256 values
   cannot drift. Catalog v1 requires a single GGUF for weights and, if used, a single GGUF for
   the projector. Do not put a numbered GGUF shard in either field.
4. Run `python3 -I scripts/verify-recommended-models.py` (checks each file, size and sha256 at
   the pinned revision), then `testDebugUnitTest` (the catalog test parses the file).
5. Decide whether first-run setup may pick the entry by itself. It preselects the largest model
   that fits, so a new entry can change the default on some phones. `"preselect": false` keeps an
   entry listed and downloadable but never picks it.

## llama.cpp support at the pinned revision

The submodule points at llama.cpp commit `309dc3403ad7` (tag `b13071`). The rows below were
re-read from that revision's source on 2026-12-08; the list itself was chosen on 2026-12-02:

| Need | Where | Result |
|---|---|---|
| `qwen35` (Qwen3.5 text) | `src/llama-arch.cpp` | supported |
| Bonsai 2 `Q2_0` and its Hadamard rotation | `src/models/qwen35.cpp`, `ggml/src/ggml-cpu/arch/arm/quants.c` | pin is 1,515 builds ahead of the publisher's minimum [b11556](https://github.com/ggml-org/llama.cpp/releases/tag/b11556); ARM `Q2_0` dot product is present |
| `gemma4` (Gemma 4) | `src/llama-arch.cpp` | supported |
| `lfm3` (LFM3) | `src/llama-arch.cpp` | supported |
| `domynedge` (Domyn Edge) and its `domyn-edge` pre-tokenizer | `src/llama-arch.cpp`, `src/models/domyn-edge.cpp`, `src/llama-vocab.cpp` | supported (added with `b13071`; no model of this family has been loaded in the app) |
| Qwen3.5 vision projector | `conversion/qwen3vl.py` registers `Qwen3_5ForConditionalGeneration`; `qwen3vl_merger` in `tools/mtmd/mtmd-impl.h` | supported |
| Gemma 4 vision projector | `gemma4v` in `tools/mtmd/mtmd-impl.h`, `tools/mtmd/models/gemma4v.cpp` | supported |
| libmtmd in the app's build | `android/llama/src/main/cpp/CMakeLists.txt` links `mtmd` | yes |

The pinned revision covers the chosen list.

## Optional coding list

The Models screen also offers a **For coding** filter. The three text-only
[Qwen2.5 Coder](https://github.com/QwenLM/Qwen2.5-Coder) Instruct entries in
`android/app/src/main/assets/coding_models.json` use the `qwen2` architecture,
supported by the pinned `src/llama-arch.cpp`. They never enter onboarding.
The catalog checker also verifies these single files against their Hub revisions.

| Publisher model | Quantization | Bytes | Suggested RAM | License |
|---|---|---:|---:|---|
| [0.5B](https://huggingface.co/Qwen/Qwen2.5-Coder-0.5B-Instruct-GGUF) | Q4_K_M | 491,400,064 | 3 GB | Apache-2.0 |
| [1.5B](https://huggingface.co/Qwen/Qwen2.5-Coder-1.5B-Instruct-GGUF) | Q4_K_M | 1,117,320,768 | 4 GB | Apache-2.0 |
| [7B](https://huggingface.co/Qwen/Qwen2.5-Coder-7B-Instruct-GGUF) | Q4_0 | 4,431,390,720 | 12 GB | Apache-2.0 |

## General list (8 entries)

Q4_0 is preferred for models of 3B and up because ARM kernels repack it. LFM3 uses a
quantization-aware Q4_0 build. Bonsai uses the upstream-compatible Q2_0 packing for its ternary
weights. Qwen3.5 2B keeps the less compressed Q4_K_M weights and F16 projector as an alternative.
Domyn Edge uses Q4_K_M because its converter publishes no Q4_0.
Each GGUF is pinned to a Hub commit. Vision models download the projector next to the weights.
"Native context" is the training context from the GGUF header; the app opens chats at 4096.

| Tier | Model | Repo / file | Weights | Projector | Quant | RAM target | License | Public release | Native ctx | Vision |
|---|---|---|---|---|---|---|---|---|---|---|
| tiny | Bonsai 2 2B | [prism-ml/Ternary-Bonsai-2-2B-gguf](https://huggingface.co/prism-ml/Ternary-Bonsai-2-2B-gguf) `Ternary-Bonsai-2-2B-Q2_0.gguf` | 546,689,504 | `Ternary-Bonsai-2-2B-mmproj-Q8_0.gguf` 364,664,352 | Q2_0 | 3 GB | Apache-2.0 | 2026-10-15 | 262,144 | yes |
| tiny | LFM3 1.7B | [LiquidAI/LFM3-1.7B-GGUF](https://huggingface.co/LiquidAI/LFM3-1.7B-GGUF) `LFM3-1.7B-QAD-Q4_0.gguf` | 1,049,615,680 | none | Q4_0 (QAD) | 3 GB | LFM Open License v1.0 | 2026-10-27 | 262,144 | no |
| tiny | Qwen3.5 2B | [unsloth/Qwen3.5-2B-GGUF](https://huggingface.co/unsloth/Qwen3.5-2B-GGUF) `Qwen3.5-2B-Q4_K_M.gguf` | 1,280,835,840 | `mmproj-F16.gguf` 668,227,264 | Q4_K_M | 6 GB | Apache-2.0 | 2026-03-02 | 262,144 | yes |
| small | Gemma 4 E2B | [ggml-org/gemma-4-E2B-it-GGUF](https://huggingface.co/ggml-org/gemma-4-E2B-it-GGUF) `gemma-4-E2B-it-Q4_0.gguf` | 2,841,481,184 | `mmproj-gemma-4-E2B-it-Q8_0.gguf` 557,368,096 | Q4_0 | 8 GB | Apache-2.0 | 2026-04-02 | 131,072 | yes |
| small | Qwen3.5 4B | [unsloth/Qwen3.5-4B-GGUF](https://huggingface.co/unsloth/Qwen3.5-4B-GGUF) `Qwen3.5-4B-Q4_0.gguf` | 2,583,221,408 | `mmproj-F16.gguf` 672,423,616 | Q4_0 | 8 GB | Apache-2.0 | 2026-03-02 | 262,144 | yes |
| small | Domyn Edge 4B | [prithivMLmods/Domyn-Edge-SFT-GGUF](https://huggingface.co/prithivMLmods/Domyn-Edge-SFT-GGUF) `Domyn-Edge-SFT.Q4_K_M.gguf` | 2,423,095,616 | none | Q4_K_M | 6 GB | Apache-2.0 | 2026-10-20 | 262,144 | no |
| medium | Gemma 4 E4B | [ggml-org/gemma-4-E4B-it-GGUF](https://huggingface.co/ggml-org/gemma-4-E4B-it-GGUF) `gemma-4-E4B-it-Q4_0.gguf` | 4,590,807,392 | `mmproj-gemma-4-E4B-it-Q8_0.gguf` 559,874,848 | Q4_0 | 12 GB | Apache-2.0 | 2026-04-02 | 131,072 | yes |
| medium | Qwen3.5 9B | [unsloth/Qwen3.5-9B-GGUF](https://huggingface.co/unsloth/Qwen3.5-9B-GGUF) `Qwen3.5-9B-Q4_0.gguf` | 5,379,417,312 | `mmproj-F16.gguf` 918,166,080 | Q4_0 | 16 GB | Apache-2.0 | 2026-03-02 | 262,144 | yes |

Notes:

- Release dates come from the [Qwen release history](https://github.com/QwenLM/Qwen3.8#news),
  [Gemma 4 launch](https://blog.google/innovation-and-ai/technology/developers-tools/gemma-4/),
  [LFM3 launch](https://www.liquid.ai/blog/lfm3) and
  [Bonsai 2 2B/4B/9B launch](https://prismml.com/news/bonsai-2-family). The Bonsai Hub repo was
  created in September, but its [first file commit](https://huggingface.co/prism-ml/Ternary-Bonsai-2-2B-gguf/commits/main)
  and public announcement are in October.
- "Tier" follows the weights (tiny < 1.5 GB, small about 2-3 GB, medium 4-6 GB); the total
  download of a vision model also includes the projector, and that total is what the app shows.
- The RAM target is a planning estimate, not a minimum requirement or a performance guarantee.
  It is the first nominal device class in 2/3/4/6/8/12/16 GiB that returns `FITS` in
  `MemoryFit` before reading the downloaded header. That estimate includes weights, the
  unknown-shape cache allowance, runtime buffers and the projector with its buffers. It assumes
  the app has the maximum permitted budget (70% of nominal RAM, with a further 15% margin
  for `FITS`). Actual reported and available RAM may be lower. For example, Gemma 4 E2B needs
  about 4.94 GB against the 4.51 GB budget on a full 6 GiB device. Qwen3.5 4B and Gemma 4 E4B
  likewise exceed their former 6 and 8 GB targets. The in-app fit status uses actual available
  RAM, and the test checks each nominal target with the same pre-download estimator.
- Gemma 4 E2B/E4B store roughly 5B/8B parameters with per-layer embeddings but compute with
  2.3B/4.5B "effective" parameters (model card), which is why a 2B-class model is a 2.8 GB file.
- LFM3 is the only entry that is not Apache-2.0: it uses Liquid AI's own LFM Open License
  (model card: `license: other`, `lfm1.0`). Lomio only links to it; the user downloads it.
- Every vision model here is natively multimodal; the app attaches the projector automatically.
  Gemma 4 E2B/E4B also accept audio upstream, which Lomio does not use.
- File sizes, SHA-256 and pinned commits were re-checked with
  `scripts/verify-recommended-models.py`, which compares them with the hashes Hugging Face lists
  for the pinned commit. The files themselves were not downloaded whole. Independently, the 13
  files of 2026-12-02 answered HTTP 200 at `resolve/<commit>/<file>` with the expected
  `Content-Length`.

### Domyn Edge 4B

- **Which checkpoint.** `Domyn-Edge-SFT`, the supervised fine-tune that
  [Domyn's card](https://huggingface.co/domyn/Domyn-Edge-SFT) describes as the first
  post-training stage. Domyn's own GGUF repository holds only the instruction-following teacher
  (Q8_0 4.18 GB and BF16), which its card calls
  [not a general-purpose assistant](https://huggingface.co/domyn/Domyn-Edge-Teacher-IF).
  So the entry uses a community conversion.
- **Publisher's caveats.** The card says safety work is incomplete and advises against a
  user-facing deployment without a safety layer of one's own. Lomio adds none. It also says
  coverage is strongest in English, Italian, Spanish, French and German, lower in eight other
  languages including Russian; Ukrainian is not listed. The in-app note says so briefly.
- **Never preselected** (`"preselect": false`). By size alone, first-run setup would have picked
  it instead of Qwen3.5 2B on an idle 6 GB phone.
- **RAM target.** 6 GB by the pre-download estimate. After the download, Lomio estimates from
  the header and charges every layer the full-attention cache, although two layers in three use a
  sliding window. That gives about 4.02 GB against a 4.51 GB budget on a full 6 GiB device, so
  the downloaded row reads `TIGHT` there.
- **Header.** The file's header passes `GgufHeader` for its exact size, declares `domynedge`
  with 36 blocks and 434 tensors, which is what the pinned loader expects.

## Recent alternatives and tradeoffs

- **Bonsai 2 2B vs. Qwen3.5 2B.** The catalog now puts Bonsai first for the lowest storage
  and RAM tier. Its Q2_0 weights and Q8_0 projector total 911,353,856 bytes, about 53% less
  than Qwen's 1,949,063,104 bytes. The same Lomio estimator needs 1.55 GB for Bonsai and
  3.00 GB for Qwen. PrismML reports better instruction following but lower knowledge,
  reasoning and OCR scores than full-precision Qwen3.5 2B. That is not a head-to-head test
  of these Android GGUFs. We keep Qwen's less compressed Q4_K_M weights and F16 projector
  for users who can spare the resources and prefer less compression. Both Bonsai files'
  headers match the pinned runtime (`qwen35` and `qwen3vl_merger`). Do not substitute
  Bonsai's smaller PQ2_0 or PTQ1_0 variants, which require its llama.cpp fork.
  [Publisher benchmarks](https://prismml.com/news/bonsai-2-family) · [GGUF model card](https://huggingface.co/prism-ml/Ternary-Bonsai-2-2B-gguf)
- **Ornith 1.5 9B vs. Qwen3.5 9B.** August's MIT-licensed Ornith uses the same `qwen35`
  architecture, a `qwen3vl_merger` projector and 262,144-token native context. The publisher
  reports 70.6 vs. 53.2 on SWE-bench Verified, but the setup uses an agent harness and a
  256K context, not short chat or image prompts on a phone. Its official
  `Ornith-1.5-9B-Q4_K_M.gguf` and `mmproj-Ornith-1.5-9B-BF16.gguf` total 6,701,795,488
  bytes versus Qwen's 6,297,583,392. Lomio estimates 9.45 GB vs. 8.91 GB. At 12 GiB
  nominal, that puts Ornith over budget and Qwen in `TIGHT`; both target 16 GB for
  `FITS`. Keep Qwen in the general-chat and vision slot for its smaller download and
  memory footprint. Revisit Ornith if a leaner build has evidence for those tasks.
  [Publisher launch](https://ornith.ai/ornith_1_5.html) · [GGUF files and benchmarks](https://huggingface.co/ornith-ai/Ornith-1.5-9B-GGUF)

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

- **Apertus v1.5 8B** ([model](https://huggingface.co/swiss-ai/Apertus-v1.5-8B)): decided on
  2026-12-08 not to add it. It waits for a GGUF that is distributed with the recipient's consent.
  The pinned llama.cpp has the `apertus` architecture; the obstacle is the terms. Besides
  Apache-2.0, the publisher's
  [Acceptable Use Policy](https://github.com/swiss-ai/apertus-legal/blob/main/apertus_1.5/USAGE_POLICY.pdf)
  (v1.5, 2026-07-14) asks the user to indemnify ETH Zurich and EPFL, and requires anyone who
  redistributes the model to hand over the policy and get the recipient's express assent. The
  publisher publishes no GGUF, and the community GGUF files checked on 2026-12-08 download without
  that step.
- **Microsoft Aion-1.0-Instruct 2.3B** ([model](https://huggingface.co/microsoft/Aion-1.0-Instruct-2.3B),
  MIT, 2026-11-18): newest small instruct model found on 2026-12-02, but the architecture
  (`aion_instruct`) does not exist in `src/llama-arch.cpp` at the pinned llama.cpp revision
  (checked again at `b13071`, 2026-12-08) and there is no publisher GGUF yet (only community
  conversions). Revisit after a later llama.cpp update.
- Remote catalog refresh (fetching this list from a server) was out of scope for this change;
  the JSON asset is the single place to edit.

## Sources

- Hugging Face model, tree and file pages linked above (read via the public API on 2026-12-02).
- llama.cpp at the pinned commit: [`src/llama-arch.cpp`](https://github.com/ggml-org/llama.cpp/blob/309dc3403ad7ce504ef0dec3d3cae079d08e0616/src/llama-arch.cpp),
  [`tools/mtmd/mtmd-impl.h`](https://github.com/ggml-org/llama.cpp/blob/309dc3403ad7ce504ef0dec3d3cae079d08e0616/tools/mtmd/mtmd-impl.h),
  [`conversion/qwen3vl.py`](https://github.com/ggml-org/llama.cpp/blob/309dc3403ad7ce504ef0dec3d3cae079d08e0616/conversion/qwen3vl.py).
