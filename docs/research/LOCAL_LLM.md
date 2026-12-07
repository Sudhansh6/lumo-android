# LocalLlm: S9 notification-understanding gate

**Layer 1: bundled encoder + calibrated classifier. Layer 2: not implemented.** The 3-second LLM run below is historical; the revised extraction budget is 20 seconds while charging and idle, one item at a time and below Android MODERATE. The LLM results below do not qualify an extractor or a download.

## Layer 1: fast classifier

The bundled 5.8 MiB Universal Sentence Encoder uses the existing MediaPipe runtime and yields 100 L2-normalized values; no new encoder or model download is needed. Asset SHA-256 `89ad3c74175dd8caa398cc22b657296d94302d20c525c12b58b29420f7249749`. The 12,679-byte model head is class-balanced L2 multinomial logistic regression. A separate calibration split fits a global softmax temperature of `0.41209752`; package/category are source vetoes, not predictive features. Head SHA-256 `aea378f6f1df6c4efa1a8afc2047eae4c4d4eba4c51f3cca20c64c45bc374d47`.

There are **1,079 unique invented notifications**: 695 fit (including the original 230), 148 temperature calibration, and 236 final held-out. Wording families do not cross splits; substitutions within a family are correlated, so support counts are not independent trials. No real user data was captured. The held-out set is English and class-balanced by family; neither precision nor calibration generalizes to an unknown deployment mix. Ten-bin top-label ECE on the 236 held-out fixtures was 0.078. There were 45 rows below 0.70 and 3 confident OTHER predictions. Recall counts abstentions as misses; OTHER below includes the plain-row fallback.

| Head kind | Held-out support | Accepted (true / predicted) | Precision | Recall |
|---|---:|---:|---:|---:|
| Other / plain | 17 | 15 / 48 | 31.3% | 88.2% |
| Transaction | 24 | 16 / 24 | 66.7% | 66.7% |
| Shipment | 17 | 17 / 18 | 94.4% | 100% |
| Travel | 24 | 23 / 24 | 95.8% | 95.8% |
| Bill | 24 | 16 / 16 | 100% | 66.7% |
| Ride | 24 | 22 / 22 | 100% | 91.7% |
| Food | 24 | 19 / 20 | 95.0% | 79.2% |
| Person | 24 | 16 / 16 | 100% | 66.7% |
| OTP | 24 | 24 / 24 | 100% | 100% |
| Newsletter | 10 | 8 / 8 | 100% | 80.0% |
| Promo | 24 | 16 / 16 | 100% | 66.7% |

All eight accepted transaction errors were bills. Inbox presents both as **Billing or payment** (combined precision 40/40, recall 40/48 on these fixtures), never as an assertion that money moved or is due. Other visible labels are Shipment, Travel, Ride, and Food order. There is no inferred person count, OTP display, package/flight progress, or cross-app action. Below 0.70, absent, or ineligible stays plain. The Inbox’s AppCue can open only the notification’s own installed app, on tap; Home triage is unchanged. Raw feed consumers and the privacy guard do not read this result.

**S9 timing:** on SM-G960U with the existing encoder and exported Kotlin head, a background-priority standalone `app_process` scored 640 synthetic rows before stopping at MODERATE. Warm p50 **54.2 ms**, p95 **111.8 ms**, max 139.3 ms; first inference 96.1 ms plus 94.7 ms to initialize the encoder. The <50 ms target was **not met**. Standalone timings exclude feed, UI and storage; the app never waits on the classifier to render. A separate first pass recorded all 1,079 synthetic S9 embeddings below the thermal stop. The exact same exported Kotlin head replayed those vectors to compute the full held-out table. All 640 overlapping phone classifications and threshold decisions matched; confidence differed by at most 0.0000017. No APK installation, on-device app UI timing, or battery run was performed.

Reproduce: `python3 fit_fast.py fixtures fast_templates.txt fixtures.tsv`; use `FastClassifierProbe.kt` with the app’s `Embedder.kt` and `NotificationClassifierHead.kt`, MediaPipe AAR classes/JNI, and a read-only asset archive in a standalone Android harness (do not install it). Run without a head to collect vectors, then `python3 fit_fast.py fit vectors.tsv notification-classifier.tsv` (NumPy). Run with the head for direct timings, or use `FastClassifierReplay.kt` with the exact head and complete saved vectors; `python3 fit_fast.py score predictions.tsv` reports per-kind metrics at 0.70. Keep only invented fixtures in the harness and do not force a sustained run past MODERATE.

## Layer 2 baseline: engine and fixtures

CPU-only llama.cpp [`v1.0.0`, commit `b1b770d90d94cad9e9ea5b993bdbc383a522fb28`](https://github.com/ggml-org/llama.cpp/tree/b1b770d90d94cad9e9ea5b993bdbc383a522fb28), MIT; codeload archive SHA-256 `ae8556670b17c25931cd39eb7c95617650eaf6091bbcff206750583ddde1acb4`. Same NDK r27d as whisper.cpp, Android API 29 arm64, CPU/NEON, no OpenMP, GPU, or networking. Linked into a standalone executable only; no APK installed or modified and no user content read.

`app/src/test/resources/local_llm/notifications.tsv` expands to 230 unique invented notifications: 30 each across newsletters, receipts, shipping, OTP, people, travel and promos, plus 20 plain cases. The plain cases intentionally quote events that didn't happen. Fixtures are sampled deterministically with seed 14207. The benchmark sends exactly one fixture per prompt; greedy GBNF permits only `{"k":0}` through `{"k":7}`. A warmed run can reuse the fixed trusted instruction prefix only, never tokens from another item. It measures prefill, generation, end-to-end wall time, process-cold load, and peak RSS. Completed outputs over the deadline and incomplete outputs are abstentions; undefined precision is not zero or 100%. Category-only JSON does not test production evidence, confidence or arbitrary schemas.

## Candidate provenance

| Candidate (Q4_K_M) | Pinned source | File bytes | Model terms |
|---|---|---:|---|
| Gemma 3 1B IT | [`ggml-org/f9c28bc`](https://huggingface.co/ggml-org/gemma-3-1b-it-GGUF/tree/f9c28bcd85737ffc5aef028638d3341d49869c27) | 806,058,240 | Google Gemma terms |
| Llama 3.2 1B Instruct | [`bartowski/067b946`](https://huggingface.co/bartowski/Llama-3.2-1B-Instruct-GGUF/tree/067b946cf014b7c697f3654f621d577a3e3afd1c) | 807,694,464 | Llama 3.2 Community License |
| Qwen 2.5 1.5B Instruct | [`Qwen/91cad51`](https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/tree/91cad51170dc346986eccefdc2dd33a9da36ead9) | 1,117,320,736 | Apache-2.0 |
| SmolLM2 1.7B Instruct | [`bartowski/1f03464`](https://huggingface.co/bartowski/SmolLM2-1.7B-Instruct-GGUF/tree/1f03464768bfcc0319fc50da8ff5fb20b6417ba2) | 1,055,609,824 | Apache-2.0 |

Published LFS SHA-256 respectively: `8ccc5cd1f1b3602548715ae25a66ed73fd5dc68a210412eea643eb20eb75a135`, `6f85a640a97cf2bf5b8e764087b1e83da0fdb51d7c9fab7d0fece9385611df83`, `6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e`, `77665ea4815999596525c636fbeb56ba8b080b46ae85efef4f0d986a139834d7`. Verified the two artifacts used below against those digests before passing them to the runner. No model assets are bundled.

## Measured on Galaxy S9 SM-G960U

Four background-priority CPU threads, 512-token context, 3,000 ms per item, battery at full and USB attached. Process-cold load is model open and context creation; OS page cache was not dropped. Measured wall time includes the native abort path and excludes Binder, WorkManager, model download, and UI. The coarse backend callback sometimes returned after the deadline; no late result was accepted. During Gemma testing the system reached thermal status `MODERATE`, which ends the device run sequence.

| Candidate | Samples / valid in 3 s | Native p50 / p95 | Cold load | Peak RSS | Prefill / decode speed |
|---|---:|---:|---:|---:|---|
| Llama 3.2 1B | 12 / 0 | 3.058 / 3.168 s | 2.289 s | 837.5 MiB | No completed prefill or output in cutoff window |
| Gemma 3 1B, prewarmed | 12 / 0 | 3.022 / 3.079 s | 2.636 s | 861.1 MiB | First item: 14.8 uncached prompt tokens/s; 3 partial generated tokens, about 5.2 tokens/s over the interrupted generation window |
| Qwen 2.5 1.5B | Not run | — | — | — | Thermal hold |
| SmolLM2 1.7B | Not run | — | — | — | Thermal hold |

Gemma spent 6.493 s warming 72 trusted prompt tokens, then took 2.438 s to prefill the first item's 36 uncached tokens. It still timed out, and the next item could not reuse the aborted context. These are not throughput estimates for the full suite. For each typed category the two watchdog runs had no predictions, so per-class precision is undefined, not a passed acceptance gate. Neither the complete quality run nor energy per 100 notifications was measured. USB charging masks battery energy; a valid battery result needs matched idle/load windows on battery, or an external power meter, and the run must stop when thermal status reaches `MODERATE`. Do not interpret charge counter drift while plugged in as model consumption.

## Reproduction and next gate

Use the pinned checkout and `app/src/test/resources/local_llm/CMakeLists.txt` with `-DLLAMA_SOURCE=<checkout> -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-29 -DANDROID_STL=c++_static -DCMAKE_TOOLCHAIN_FILE=<r27d>/build/cmake/android.toolchain.cmake -DCMAKE_BUILD_TYPE=Release`. Compile only `lumo-llm-benchmark`. With a SHA-verified model and device below moderate thermal status, run `bash run_phone.sh <stripped-executable> <verified-gguf> <notifications.tsv> <report.tsv> 4 12 3000 [prewarm]`; this uses scratch files only and deletes them after the run. `python3 score.py <report.tsv>` scores the TSV without printing fixture text. Do not use real notifications even in local smoke tests.

Next: prioritize Gemma 3 1B against the revised 20-second extraction budget with an entity grammar, exact source evidence, and only accepted transaction/shipment/travel/bill/ride cases. Include absent-field and conflicting-evidence negatives; the earlier digit-only grammar cannot qualify an extractor. Validate charging/idle, MODERATE stop and one-worker concurrency, the explicit Wi-Fi/SHA-256 download, and end-to-end consumption before reporting Layer 2 landed. Retest alternatives only if Gemma fails.
