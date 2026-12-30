# Licence audit — MIT migration (M3)

> **Status 2026-12-30 (0.10.1):** the MIT relicense was withdrawn before release; Hermes Vox remains **GPL-3.0** (0.10.0 and prior releases). Piper was temporarily removed in 0.10.0 when sherpa-onnx 2.0.4 dropped espeak-ng; 0.10.1 restores it by building the GPL-3.0 espeak-ng fork into a side-by-side `libpiper_phonemize.so` beside the Apache-2.0 sherpa-onnx 2.0.4 runtime. The M3 findings below remain as the historical MIT audit record; the 0.10.1 tree and APK intentionally contain GPL-3.0 espeak-ng code, and the DCO remains.

**Date:** 2026-12-18
**Commit audited:** `86093b3d76892195d16b3641cae26fb29e170bb2` (`feat-mit-m3`, off `origin/testing`)
**Scope:** the source tree at that commit, its Gradle dependency graph, the pinned sherpa-onnx
2.0.4 runtime AAR, and the native libraries it contains. `NOTICE` was rewritten in this lane;
`LICENSE`, the CLA, code, site and fastlane metadata remain untouched until M4/M5.

## Commands run

From the worktree root unless noted:

```sh
# Authors (all refs)
git log --all --format='%an <%ae>' | sort | uniq -c | sort -nr

# External-contributor ancestry / surviving lines
git merge-base --is-ancestor f2e17027 HEAD   # PierreCsn commits: none is an ancestor
git log --all --format='%h %ad %an <%ae> %s' --date=short --author='Juan Mackie'
git blame --line-porcelain -- <path> | grep -c '^author Juan\|^author PierreCsn'
git grep -n -I -E 'GPL|AGPL|LGPL' HEAD -- . ':!BRIEF.md'

# Gradle dependency graphs (JDK 17 + Android SDK were available on the audit host)
JAVA_HOME="$HOME/jdk-17" ANDROID_HOME="$HOME/Android/Sdk" \
  android/gradlew --no-daemon -q :app:dependencies \
  --configuration releaseRuntimeClasspath
# also: debugUnitTestRuntimeClasspath, debugAndroidTestRuntimeClasspath

# Pinned runtime AAR + native-library scan
sha256sum android/app/libs/sherpa-onnx-2.0.4.aar
# -> 1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc (matches scripts/fetch-runtime.sh)
unzip -oq android/app/libs/sherpa-onnx-2.0.4.aar -d /tmp/sherpa-2.0.4
for so in /tmp/sherpa-2.0.4/jni/*/*.so; do
  strings "$so" | grep -E 'GPL|AGPL|LGPL'
  strings "$so" | grep -E 'espeak|Espeak|ESPEAK'
  strings "$so" | grep -E 'espeak_Initialize|espeak_Synth|espeak-ng-data|libespeak|espeak_SetVoice|espeak_Cancel|phonemize_espeak'
done

# Exact scan to run on a built APK (no APK was present in this worktree)
apk=android/app/build/outputs/apk/debug/hermes-vox-0.10.0.apk
unzip -Z1 "$apk" | grep -E '^lib/.*\.so$|espeak|piper'
for so in $(unzip -Z1 "$apk" | grep '^lib/.*\.so$'); do
  unzip -p "$apk" "$so" | strings | grep -E 'GPL|AGPL|LGPL|espeak_Initialize|espeak_Synth|espeak-ng-data|libespeak'
done
```

The three Gradle dependency reports ran green. The sha256-pinned sherpa-onnx 2.0.4 AAR scan above is
the primary reproducible native-library evidence. As a cross-check only, an existing 0.10.0 debug
APK from the sibling `r1` worktree
(`/home/c/big/git/hermes-vox-wt/r1/android/app/build/outputs/apk/debug/hermes-vox-0.10.0.apk`) was
scanned with the APK command above (18 native libraries including `liblitertlm_jni.so`); it gave no
additional findings.

## Author audit

Command: `git log --all --format='%an <%ae>' | sort | uniq -c | sort -nr`

These counts are a pre-commit `--all` snapshot taken before this audit commit was made; the audit
commit itself adds one House (`Forge`) commit, so a later `--all` count shows one more Forge commit
than the table below. Subtract it to reproduce these numbers.

| Author | Commits (all refs) | Identity |
|---|---:|---|
| `Christopher Goulet <chris@coveredbridgecookies.com>` | 751 | House — owner |
| `robot-chezgoulet <robot-chezgoulet@users.noreply.github.com>` | 247 | House — owner automation |
| `robot-chezgoulet <me+robot@christophergoulet.com>` | 243 | House — owner automation |
| `big-cookie <157059126+big-cookie@users.noreply.github.com>` | 155 | House — owner/automation account |
| `Hermes Vox <chris@coveredbridgecookies.com>` | 140 | House — Hermes Vox agent |
| `Torc (Hermes Vox) <chris@coveredbridgecookies.com>` | 46 | House — Torc agent |
| `Torc <torc@chezgoulet.org>` | 35 | House — Torc agent |
| `Phonon <phonon@phononai.org>` | 26 | House — Phonon agent |
| `the-automatic-boss <311073630+the-automatic-boss@users.noreply.github.com>` | 22 | House — House agent |
| `docs <docs@local>` | 19 | House — local docs identity |
| `Forge <283459046+dev-chezgoulet@users.noreply.github.com>` | 9 | House — Forge agent (M2 clean-room author) |
| `PierreCsn <cosson.pierre@gmail.com>` | 4 | **External** — pre-CLA contributor |
| `Hermes Vox <vox@chezgoulet.org>` | 3 | House — Hermes Vox agent |
| `Juan Mackie <juanmackie@users.noreply.github.com>` | 2 | **External** — pre-CLA community contributor |
| `c <c@chezgoulet.org>` | 1 | House — owner / Chez Goulet |

External-contributor check:

- **PierreCsn** — none of his four commits is an ancestor of `HEAD`; all paths he touched are
  either House-authored in the current branch (0 blame lines) or gone. Only historical
  attribution/credit prose remains in `docs/COMMUNITY.md`, release notes, review notes and
  `TRACKER-STATE.md`; the stale Piper attribution in `NOTICE` was removed in this lane.
- **Juan Mackie** — his two commits are ancestors of the branch, but the M2 clean-room commit
  `611ef684` rewrote `network_security_config.xml` from a behaviour specification and regenerated
  the Gradle wrapper from the official Gradle 8.12.1 distribution; the README recipe he added is
  gone. Residual `git blame` matches are only mandatory XML tag lines
  (`<domain-config>`, `<domain>`) and standard Gradle-generated wrapper boilerplate
  (Apache-2.0) that is byte-identical across regenerations — no original contribution text remains.

Scaffold seed: commit `a8a5858c` seeded the repository from `cjtrowbridge/ebe-boilerplate` (MIT).
Files still derived from that seed are covered by the MIT notice kept in `NOTICE`.

No non-House-authored code or asset lines remain in the current tree.

## Components, dependencies and licences

| Component | Version / source | Licence | MIT-compatible? |
|---|---|---|---|
| sherpa-onnx (k2-fsa) | 2.0.4 pinned AAR (`1a0408dd…5efc`); from-source submodule `4d40f91e` | Apache-2.0 | Yes |
| ONNX Runtime (Microsoft) | 1.27.0 (`com.microsoft.onnxruntime:onnxruntime-android`, also embedded in the AAR) | MIT | Yes |
| LiteRT-LM (Google) | `com.google.ai.edge.litertlm:litertlm-android:0.16.1` (Google Maven; AAR `LICENSE` is Apache-2.0) | Apache-2.0 | Yes |
| Apache Commons Compress | 1.26.2, with commons-codec 1.17.0, commons-io 2.16.1, commons-lang3 3.14.0 | Apache-2.0 | Yes |
| AndroidX | appcompat 1.7.0, core-ktx 1.13.1 and transitives | Apache-2.0 | Yes |
| Kotlin | kotlin-stdlib 2.2.21, kotlinx-coroutines-android/core 1.9.0, jetbrains annotations 23.0.0 | Apache-2.0 | Yes |
| Gson / Error Prone / ListenableFuture | Gson 2.13.2, error_prone_annotations 2.41.0, listenablefuture 1.0 (transitive via LiteRT-LM) | Apache-2.0 | Yes |
| Material Icons command-key path | Google (historical `⌘` glyph notice; current `CommandGlyph` is original path data and no fixed resource ships) | Apache-2.0 | Yes |
| Ebitengine boilerplate scaffold | `cjtrowbridge/ebe-boilerplate` (seed `a8a5858c`) | MIT | Yes |
| Hermes Agent protocol/documentation | Nous Research (notice retained; no code shipped) | upstream notice | Yes |
| JUnit 4.13.2 / Hamcrest Core 1.3 | test only (`debugUnitTestRuntimeClasspath`) | EPL-1.0 / BSD-3-Clause | Test-only, not in APK |
| AndroidX Test runner 1.5.2 / ext-junit 1.1.5 | instrumented-test only (`debugAndroidTestRuntimeClasspath`) | Apache-2.0 | Test-only, not in APK |

### Model weights (data, downloaded separately — not in the APK)

| Model | Provider | Terms |
|---|---|---|
| Supertonic 3 TTS | Supertone Inc. | OpenRAIL-M |
| Whisper (tiny/base/small, `.en` + multilingual) | OpenAI | MIT weights, packaged by sherpa-onnx |
| Parakeet-TDT 0.6B v2 | NVIDIA | CC-BY-4.0 |
| Nemotron Speech Streaming 0.6B | NVIDIA | NVIDIA Open Model License Agreement (gated acceptance in app) |
| Gemma 4 E2B | Google | Gemma Terms of Use |
| Silero VAD | Silero | MIT |

Piper voices (including the French entries and their AGPLv3/CC-BY-SA notices) were removed from
the app in M1; their stale entries were removed from `NOTICE` in this lane.

## Native-library scan result

Pinned `sherpa-onnx-2.0.4.aar` contains 16 `.so` files (4 ABIs × ONNX Runtime, sherpa-onnx C API,
C++ API, JNI):

- `strings | grep -E 'GPL|AGPL|LGPL'`: **no GPL-family licence text or symbols**. One incidental
  4-byte binary fragment `GPL)` appears in `x86_64/libonnxruntime.so`; no AGPL/LGPL strings
  anywhere. Case-insensitive raw grep only matches substrings such as `Sampling`/`gPl`.
- `espeak`: **no espeak-ng library, API symbol or data** (`espeak_Initialize`, `espeak_Synth`,
  `espeak-ng-data`, `libespeak`, `phonemize_espeak` all 0). The only `espeak`-named strings are
  the configuration-field names `has_espeak`/`use_espeak`, the upstream deprecation warning
  `espeak-ng is no longer used`, and unrelated `wespeaker` model strings.
- The cross-checked 0.10.0 APK gave the same result across its 18 native libraries (including
  `liblitertlm_jni.so`): zero GPL-family licence notices, zero espeak-ng API symbols or data.

## Tree scan result

- **Source headers/imports** — Kotlin/Android sources under `android/app/src/main` contain no
  GPL-family imports or headers. Beyond the tabled components and platform/bundled APIs
  (`androidx.*`, `com.k2fsa.sherpa.onnx.*`, `com.google.ai.edge.litertlm.*`, `android.*`/`org.json`),
  the only non-platform third-party source import is `org.apache.commons.compress` (Apache-2.0).
  `SherpaTts.kt` mentions GPL only in a comment
  recording that the 2.x runtime is GPL-free and dropped espeak-ng. The Gradle wrapper scripts
  carry the generated Apache-2.0 header.
- **Assets** — `android/app/src/main/assets/clips/` holds 13 House-generated PCM clips
  (commit `0a595226`); no model weights, Piper data or espeak-ng data ship in the APK/assets.
- **`LICENSE`** — still GPL-3.0 text, deliberately not flipped in M3 (M5 owns the flip).
- **`NOTICE`** — rewritten for MIT in this lane: copyright updated to
  `Chez Goulet LLC (chezgoulet.org)`, GPL rationale, espeak-ng and stale Piper/French-voice
  entries removed, scaffold MIT notice added, component notices and model terms kept. No
  GPL/AGPL/LGPL string remains in `NOTICE`.
- **Legacy encrypted blob** — `libs/sherpa-onnx-1.13.6.aar.age` (47 MB, tracked at `HEAD`, added
  in `9d5da06a` for the pre-2.0 AAR whose espeak-ng linkage was the old `NOTICE`'s GPL rationale) is
  an opaque age-encrypted historical artifact. It is not referenced by Gradle (`android/app/build.gradle`
  uses `android/app/libs` + the pinned 2.0.4 AAR) and is deleted by the F-Droid recipe's `prebuild`,
  so it is not part of the built app; however, it remains in the repository tree and a source
  clone. As an opaque encrypted artifact its contents are unreadable, so under the tree-scan
  requirement it is at best **unknown**, not clean. It is outside this lane's allowed files and
  must be removed before the tree can be called MIT-clean.
- **GPL-family prose outside `LICENSE`/`NOTICE`** — living status/governance docs still name
  GPL-3.0 as the current licence (`README.md`, `CLA.md`, `CONTRIBUTING.md`, `docs/DECISIONS.md`
  D11/D55, `docs/FDROID.md`, `docs/GOVERNANCE.md`, `docs/fdroiddata/com.hermesvox.yml`,
  `skills/hermes-vox-app/SKILL.md`, `tools/sttbench/corpus/README.md`, and
  `docs/WAKE-WORD-RESEARCH.md:349` "in a GPL-3.0, F-Droid app") and archive docs record
  its history (`docs/archive/`). These are documentation references, not licence grants or
  linked code; M4/M5 owns flipping them.

## Open items

- **Mandatory blocker for the M4/M5 flip:** delete the tracked legacy blob
  `libs/sherpa-onnx-1.13.6.aar.age` before the tree can be called MIT-clean. It is unreadable
  (opaque encrypted), remains in clones, and is outside M3's allowed files; removal is left for
  M5. (The M4 contributor-terms change and M5 licence/document flip are separate lanes and
  deliberately untouched here.)

## Verdict

**Zero GPL-family hits in the built app and its dependencies** — no GPL/AGPL/LGPL code,
dependency, linked native library, shipped asset, or model term is in the APK/build; `LICENSE`
and current-status prose remain GPL only until the M4/M5 flip. **The tree is not yet MIT-clean**
while the tracked legacy `libs/sherpa-onnx-1.13.6.aar.age` blob remains (unknown contents);
removing it is a mandatory M5 blocker.

## M5-closed addendum (2026-12-19)

Recorded after the M4/M5 flip landed; the M3 findings above are kept intact as the record at
`86093b3d`.

- `libs/sherpa-onnx-1.13.6.aar.age` is removed from the tree (commit `c189f999`).
- `LICENSE` is flipped to MIT (commit `eb7f4ccb`), matching `NOTICE`.
- `.github/workflows/dco.yml` replaces the CLA check with a DCO 1.1 sign-off check.
- The living GPL-only prose and metadata named above are flipped to MIT (D57).
- Open items for M4/M5: none.


## 0.10.1 addendum (2026-12-30) — Piper restored under GPL-3.0

0.10.0 shipped without Piper because sherpa-onnx 2.0.4 removed espeak-ng; D61 kept the app
GPL-3.0 and recorded Piper restoration as a separate lane (issue #653). 0.10.1 restores Piper
without reverting the 2.0.4 runtime or Supertonic 3:

- **Runtime finding.** The pinned `sherpa-onnx-2.0.4.aar` still has the VITS/Piper model path
  (`OfflineTtsVitsModelConfig`, `RunVitsPiperOrCoqui`) but no espeak-ng frontend: its warning
  says to pass pre-phonemized Unicode codepoints through `GenerationConfig.phonemeCodepoints`
  with an external phonemizer such as `piper_phonemize`. The AAR native libraries contain no
  espeak-ng symbols or data (the M3 scan above).
- **Implementation.** `scripts/build-piper-phonemize.sh` builds the pinned
  `csukuangfj/espeak-ng` fork (`ed530aa…`) statically with the pinned `piper-phonemize`
  wrapper (`f3ff95…`) and `android/app/src/main/cpp/piper_phonemizer.cpp` into
  `libpiper_phonemize.so` for each ABI. `SherpaTts` loads Piper's VITS model on the 2.0.4
  runtime and feeds `PiperPhonemizer` codepoints to `generationConfig.phonemeCodepoints`.
  The model archive supplies `espeak-ng-data`.
- **Licence.** espeak-ng is GPL-3.0 and the app is GPL-3.0, so the combined work is
  distributed under GPL-3.0. `NOTICE` lists espeak-ng, piper-phonemize (MIT wrapper logic) and
  the restored Piper models, including the French voices' CC BY 4.0 / AGPLv3 / CC BY-SA 4.0
  attribution. This tree/APK is intentionally not MIT-clean; the M3/M5 MIT migration did not
  ship.
- **What did not change.** Supertonic 3 remains the on-device default while experimental when
  installed, the system voice remains the fallback, and 0.10.0's alpha/Phone-tools/Supertonic 3
  work is untouched. The 0.11 Phone-tools removal and chunker changes are not in this patch.
