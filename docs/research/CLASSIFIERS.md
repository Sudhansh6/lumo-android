# Lumo local privacy classifiers (S9 / API 29)

**v1 freeze: keep the existing fail-closed regex-first guard; Rampart and THX-01 are deferred to v1.1.** Rampart has no integrated, tested Android span path, and THX-01 failed the S9 inline gate. No model asset, runtime dependency or cloud switch changes in this batch.

A sensitive or unclassified item never becomes eligible for egress due to a missing model, timeout, unsupported category, uncertain score, or background processing delay. Do not enable a precision/recall-qualified subset as a global ALLOW rule: every unsupported category remains LOCAL_ONLY.

## Artifacts and decision contracts

| Candidate | Audited source and license | Android status |
|---|---|---|
| THX-01 (HAL-X AI) | [`doofz/THX-01` at `b323afc`](https://huggingface.co/doofz/THX-01/tree/b323afcef149f9288a9d0daef4badd67b9b87c61), Apache-2.0; incorporates [`jhu-clsp/mmBERT-base`](https://huggingface.co/jhu-clsp/mmBERT-base), MIT. Retain both notices before redistribution. | Benchmark first. No publisher-provided Android/int8 artifact. |
| Rampart (National Design Studio) | [`nationaldesignstudio/rampart` at `b1993e4`](https://huggingface.co/nationaldesignstudio/rampart/tree/b1993e4e68b082835b80ffc65acc03325ea2e501), CC BY 4.0. Acknowledge National Design Studio, link the model and license, and indicate any modifications in both Settings Licenses and NOTICE before shipping. | The published Q4 model is 14,693,379 bytes (INT8 embeddings, 4-bit MatMul). The publisher’s 6.6 ms p50 is Node CPU, not the Galaxy S9. |
| ForSureLLM (for K) | [`jcfossati/ForSureLLM`](https://huggingface.co/jcfossati/ForSureLLM); proposed for Ask yes/no/unknown confirmation, not for privacy authorization. | The claimed 24 MB / ~2 ms is not verified here. Do not add it to Ask without separate evaluation. |

THX-01 encodes each question with the input independently; batching all questions still costs more than one question. `noul` is a calibrated probability of yes, `choice` is a distribution over a closed set, and `score` is an ordinal distribution. For the privacy task use one `noul` question per category (not a mutually exclusive `choice`). Preserve action confidence/abstention and do not treat `confidence` as probability of sensitivity. Measure the entire per-item operation with all questions, not a single classifier output or batched GPU throughput. The publisher's reported 9.89 ms single-question p95 is on an RTX 4090. The pinned fp16 checkpoint is 643,835,524 bytes, SHA-256 `52ce834b2a4d265fbc351338655977023ddb61b0363f5f6a4fd096e6c70154b0`. Its safetensors header contains exactly 321,908,998 parameters (307.0 MiB at one byte each); the embedding table alone has 196,608,000 parameters. These are weight sizes, not measured RSS.

Rampart's published runtime combines tokenizer offset mapping, label-specific thresholds, BIO span merging, and deterministic recognizers. The ONNX graph alone does not implement those checks. Port and test UTF-16 span mapping, malformed and overlapping spans, short/long texts, truncation, and checksum parity; merge with stage-1 regex before masking. Rampart's model card describes its OpenPII training source as CC BY 4.0, but the current upstream dataset API labels `ai4privacy/pii-masking-openpii-1.5m` as `other`. Record both claims; do not use or redistribute that raw training dataset under an assumed license. Use synthetic and verified open-licensed data for Lumo's held-out evaluation.

## S9 decision gates

THX-01 inline: ≤300 MB peak RSS and ≤250 ms per-item p95 in the `:engine` path; lazy load and dispose after 60 s idle. If only inline fails, try a charging-only job with bounded memory, durability, cancellation, and thermal checks; inline text remains LOCAL_ONLY while pending. Treat a runner's standalone process results as a lower-cost proxy (no tokenization/Binder/shell queue), not an app verification pass. Require ≥85% precision at ≥90% recall per activated category on template-disjoint holdout. Validate mitigations and absence of content in logs before enabling anything. Do not silently switch to a different model or send text to a server.

### THX-01 S9 result: inline FAIL, charging job not cleared

The standalone ARM64 Android `app_process64` harness ran ONNX Runtime Android 1.22.0 Pure CPU, 2 intra-op threads, 1 inter-op thread, 128 token slots and pretokenized synthetic fixture inputs. Each group discards two warmups. Peak RSS is process `VmHWM` and includes ART, ONNX Runtime, model and working memory. No APK was installed; this excludes tokenizer, Binder, app scheduling, and stage 1. The export supports `noul` with two answer markers only; it is not a general replacement for TypeSafe.

| S9 workload | Warm samples | p50 | p95 | Peak RSS |
|---|---:|---:|---:|---:|
| One question per item | 23 | 843.5 ms | 890.1 ms | 541.8 MiB |
| All ten questions in one batch per item | 8 | 9,499.1 ms | 10,293.6 ms | 593.2 MiB |

Cold model load was 3,342 ms, with RSS rising from 67,560 to 547,404 KiB. The measured int8 ONNX is 323,103,824 bytes (308.1 MiB), SHA-256 `3d35e8c5c315e65a06251ea2060bff65da4eabaeae556298127b43a9756f88ac`. This is the candidate asset size, not an APK size delta; the app ships no changes to weights or runtime in this pass. Both inline limits fail even before app overhead. A repeat with four threads was aborted as the USB-powered phone reported `SEVERE`; this does not establish causation but prevents approving a charging-only job on this evidence. Do not schedule its backlog until a separate, bounded test below `MODERATE` verifies progress, peak memory and thermal cancellation. The installed, unchanged Lumo process measured 120,861 KiB PSS in a snapshot, not a regression test.

**Reproduction.** Scratch only. Stage the pinned public model and upstream `thx01/common.py` (empty package initializer), metadata and tokenizer directories under `checkpoint`, and the verified model weights under `stage/model.safetensors`. Use PyTorch 2.7.1, Transformers 4.53.3, ONNX 1.18.0, ONNX Runtime 1.22.1, and Safetensors 0.5.3 on the laptop. Run [`export_thx.py`](../../app/src/test/resources/privacy/export_thx.py) `export <scratch> <fixtures.tsv>` offline. It keeps the upstream typed decision head and native serializers, disables fused attention for ONNX export, and quantizes MatMul/Gather/Gemm to INT8 weights. A single laptop parity probe preserved the top answer but showed max logit drift 0.525 (answer) and 2.718 (action); authorize nothing from parity alone. Compile [`ThxPhoneBenchmark.java`](../../app/src/test/resources/privacy/ThxPhoneBenchmark.java) with the Android SDK and `classes.jar` from [Microsoft's pinned Android AAR](https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/1.22.0/onnxruntime-android-1.22.0.aar) (SHA-256 `04a4617a9c797cf49225595e45b5546081cb34c86ac817581141577d3b7dbfe2`), D8 at API 29, and run the DEX with the AAR's two `arm64-v8a` JNI libraries plus the export’s `one.bin` and `all.bin`. The harness accepts `<model> <one.bin> <all.bin> <threads>`; never launch it with user data. Do not add this benchmark dependency to the APK or run the harness at moderate thermal status or higher.

### Held-out quality of the int8 candidate

The exact Android benchmark artifact was evaluated offline with ONNX Runtime CPU on the laptop. The split contains 20 synthetic positives per category plus 40 hard negatives (240 items total); no prompt fitting used these items. The table uses the published binary `noul` temperature of 2.0 at a fixed `P(yes) ≥ 0.5`. This is a classifier-only experiment, not an end-to-end guard clearance. Single-label fixture annotations count co-detected categories as false positives; production evaluation still needs multi-label annotations and realistic inputs.

| Category | Precision | Recall | TP / FP / FN | Quality bar |
|---|---:|---:|---:|---|
| Health / medical | 43.8% | 70% | 14 / 18 / 6 | Fail |
| Sexual / intimate | 32.8% | 95% | 19 / 39 / 1 | Fail |
| Mental health | 22.2% | 100% | 20 / 70 / 0 | Fail |
| Financial detail | 85.7% | 90% | 18 / 3 / 2 | Pass on fixtures only |
| Legal | 22.9% | 80% | 16 / 54 / 4 | Fail |
| Religion / politics | 51.3% | 100% | 20 / 19 / 0 | Fail |
| Children | 13.7% | 95% | 19 / 120 / 1 | Fail |
| Third-party private | 16.1% | 100% | 20 / 104 / 0 | Fail |
| Workplace confidential | 21.7% | 100% | 20 / 72 / 0 | Fail |
| Location of others | 50.0% | 85% | 17 / 17 / 3 | Fail |

The combined rule flagged 11/40 hard negatives and missed 3/200 sensitive items entirely. Credentials remain stage 1 and are not measured by this THX experiment. No category is enabled: finance met the quality bar on this set but the S9 inline limits failed and the charging path is not cleared. Reproduce with `export_thx.py evaluate <scratch> <fixtures.tsv>`.

## Bundled USE calibration: no threshold profile ships

Desktop-only, synthetic JVM-adjacent quality probe: MediaPipe Tasks 0.10.32 CPU, the exact bundled `universal_sentence_encoder.tflite` (SHA-256 `89ad3c74175dd8caa398cc22b657296d94302d20c525c12b58b29420f7249749`), L2 normalization, and maximum cosine across the four Kotlin prototypes per category. Fit thresholds on 340 training items (at least 95% training recall, highest F2, higher threshold breaks ties); evaluate once on 240 template-disjoint held-out raw synthetic strings in `app/src/test/resources/privacy/fixtures.tsv`. This excludes Android stage-1 redaction, Binder, and device timing; it does not authorize egress.

- **0/10 categories passed** the held-out precision ≥85% and recall ≥90% bar. Finance reached 73.1% precision and 95% recall; workplace confidentiality reached 34.9% precision and 75% recall.
- The combined rule blocked **38/40 hard negatives** and missed **6/200 sensitive samples**. Desktop per-item embedding and scoring p95 was 23.53 ms; this is not an S9 estimate.
- Do not emit a `privacy-thresholds-v1.tsv` from these scores. Keep captured context and lock detail local until a complete model passes held-out quality checks. Untested and timed-out decisions do not approve egress.

## Rejected for S9 per-item use (supervisor decisions)

| Model(s) | Reason |
|---|---|
| Von, Kev, Laya, Span-02, Clef, Decider | 395M–27B model range; GPU-class for this device budget. |
| blackbar-nano | Around 300 MB fp16; too heavy for per-item use. |
| GLiNER2-PII, Protegrity-PII | About 300M and 278M respectively; too heavy for per-item use. |
| GLiDE | Restrictive license. |
1. **Primary on-device:** MiniLM ONNX prototypes for small fixed label sets. Bundle/download only the model and tokenizer needed; quantize if quality stays acceptable. Use a local validation set to fit thresholds and an explicit abstain class.
2. **Fallback typed model:** Nano-Jev v1 for search relevance/sufficiency/grounding after verifying an ONNX/int8 Android export and S9 peak RSS. Its narrow task scope is an advantage for search, not a reason to route all tasks through it.
3. **When confidence is low:** abstain or ask the user. If cloud use is enabled, send only the minimum necessary text to a Gemini Flash structured classifier; do not turn an uncertain classifier result directly into a consequential action.
4. **Do not begin with:** Laya, GLiClass v4 Edge or OpenDecider-nano on the S9. They are promising typed-decision models, but their published timings and memory are desktop/GPU evidence, not S9 measurements.

## Update 19 Nov: open Jev-like models released since (supervisor survey)
- **Rampart** (National Design Studio): 14.7 MB ONNX PII token classifier, CC BY 4.0, 6.6 ms p50 on CPU (Node). **Chosen** for PII redaction on the S9.
- **THX-01** (HAL-X): 322M, Apache 2.0, typed choice/noul/score, "runs on phones" (vendor claim; ~10 ms on GPU). **Candidate** for sensitive-category decisions; S9 benchmark required.
- **ForSureLLM**: MiniLM, yes/no/unknown, 24 MB int8, ~2 ms on CPU. Candidate for Ask confirmations.
- Rejected for on-device use: Von/Kev/Laya (395M+, Jev /v1/systemone compatible), Span-02/Clef/Decider/mammoth (GPU-class), blackbar-nano (~300 MB fp16), GLiNER2-PII (300M), Protegrity-PII (278M), GLiDE (Fastino license, 80 GB GPU).
