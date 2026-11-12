# Render benchmarks

This directory contains the native PTY render benchmark and optional PGO
training harness. For individual frame logs and metric definitions, see
[render-loop profiling](../../docs/profiling.md).

## Current benchmark

Run from the repository root:

```bash
./gradlew :app:perfHarnessTest
./gradlew :app:perfSmoke
./gradlew :app:perfCheck -PperfLabel=render-check
```

The harness requires Python 3.10+ as `python3` on a POSIX system.
`perfHarnessTest` checks the fixture, profile parser, statistics, and PTY child
shutdown using temporary test programs without a native SDK or editor binary.
It runs explicitly in CI, separately from the JVM
`check` task. `perfSmoke` and `perfCheck` depend on that self-test and build the
selected native variant: ordinary glibc by default, `-Pmusl` for musl and
`-Ppgo` for PGO. Combine the flags for musl PGO, or use `-Ptarget=all` to measure
both libc targets. PGO requires a matching existing profile. The tasks also
require the [native toolchain](../../docs/building.md#native-toolchain) and a
pseudo-terminal.
Native compiler tasks write a binary-adjacent `<binary>.build.json` receipt
after a successful build. This adds no Python prerequisite to native compilation.

| Task | Events per scenario | Repeats | Scenarios |
|---|---:|---:|---|
| `perfSmoke` | 120 | 1 | `down`, `shift-down`, `mouse-drag` |
| `perfCheck` | 600 | 3 | `down`, `shift-down`, `mouse-drag` |

`:app:release` smoke-tests every native variant it ships, including ordinary
and PGO variants when `-Ppgo` is enabled. Override the full-run defaults with
`-PperfFrames=<positive-multiple-of-30>`, `-PperfRepeats=<n>` and
`-PperfLabel=<label>`. `perfFrames` sets the number of injected input events.
Gradle grows the fixture when needed, so a larger event count does not reach
the end of the generated document.

### Method

The default workload uses deterministic ASCII Java source with at least 1,800
generated lines, a `42x140` pseudo-terminal, a two-second startup delay and one
input event every 2 ms. After injection, the harness waits for terminal output to remain
quiet for 500 ms. The built-in profiler logs one checkpoint every 30 frames;
the harness checks the expected checkpoint count before accepting a run. The
editor must also exit normally with code zero within three seconds of Ctrl+Q.
A crash, signal exit, or shutdown timeout fails the run even with a complete
profile. Failed children are cleaned up with SIGTERM and then SIGKILL if needed,
with bounded waits; forced termination never counts as successful shutdown.

Each child receives a temporary `user.home` containing the same generated
`tuink.properties`. The settings fixture enables the tab bar, mouse mode and
syntax features, uses four-column tabs and the cyan theme, and disables line
wrapping and reading mode. Keyboard-only scenarios additionally use
`--no-mouse`. Saved user preferences therefore cannot change the workload.

### Focused scenarios

These scenarios are opt-in and do not change the default `perfCheck` mix:

| Scenario | Workload |
|---|---|
| `save-as-left` | Opens Save As through Ctrl+K, pastes a long Unicode value, verifies prompt/payload tokens, then sends Left events. |
| `search-replace-left` | Opens Search through Ctrl+F, enters an absent query, traverses the focus ring to Replace, pastes a long Unicode replacement, verifies both rows and values, then sends Left events. |
| `tabbar-wheel` | Creates an overflowing tab strip, verifies that its viewport moves, then alternates wheel directions on terminal row 2. |
| `open-file-tree` | Creates 360 deterministic long Unicode filenames with fixed timestamps, opens their directory through Ctrl+O, waits for metadata output to settle, verifies dialog/row tokens, then sends Down events and checks a later row. |

Build once, then select one scenario or a comma-separated subset. For example,
this runs all four with 300 events and three repeats each:

```bash
./gradlew --console=plain :app:nativeCompile
python3 verification/performance/render_benchmark.py \
  --binary apps/tuink/launcher/build/native/nativeCompile/tuink \
  --label=widget-input \
  --frames=300 --repeats=3 \
  --scenarios=save-as-left,search-replace-left,tabbar-wheel,open-file-tree
```

The script also accepts `--rows`, `--cols`, `--fixture-lines`, `--startup-delay`,
`--event-delay`, `--quiet-period`, `--completion-timeout` and `--output-root`.
Keep these equal across comparisons. `--frames` must be a positive multiple
of 30, and `--fixture-lines` must exceed events plus terminal rows. When invoking
the Python script directly, increase its default 1,800 lines for longer runs.
Functional tests cover exact input routing; retained ANSI output alone does not establish
those semantics.

### Outputs and interpretation

Gradle writes results below
`build/performance/render/<variant>/<smoke-or-check>/<timestamp>-<label>/`.
The label also includes the variant, so glibc, musl and PGO results remain
distinct. Direct Python runs use `build/performance/render/<timestamp>-<label>/`
unless `--output-root` is supplied. Each run contains:

```text
fixture.java
tuink.properties
<scenario>-<repeat>.log
summary.json
summary.md
open-file-tree-fixture/   # only when selected
```

The JSON summary records host/runtime metadata, run parameters and SHA-256
values for the binary, benchmark harness, text fixture and complete settings
fixture. Parameters include startup and event delays, the quiet period,
completion and shutdown timeouts, terminal dimensions, event/repeat counts and
scenario order. The file-tree scenario also records a directory-manifest hash.
Retain raw logs, summaries and build details locally when comparing changes;
build output is ignored by Git.

Summary schema 2 separates `run_checkout` (the checkout running the harness)
from `build_provenance` (the measured executable). A hash-matched build receipt
records the binary's build commit, dirty status, content digest of tracked and
non-ignored untracked files, SDK release and native-image hashes, configured
compiler/JVM arguments and flags, and compiled classpath hashes. The receipt is
written by the native compiler task, checked against its inputs before/after
compilation, and preserved when the task is up to date. Its source digest also
distinguishes subsequent edits to an already dirty tree. These local receipts
are build records, not signed attestations.
For published comparisons, build from a clean tagged checkout and retain the
tag and receipt. A dirty-tree digest distinguishes local inputs but cannot let
readers reconstruct uncommitted or untracked source contents.

The harness checks the receipt's binary hash and embeds the receipt in the
summary. `source_matches_run_checkout` reports whether the build source matches
the checkout at run start; a historical binary retains its recorded origin.
Without a matching complete receipt, the benchmark still runs but explicitly
reports the binary's build origin as unknown. It never labels an arbitrary
`--binary` with the current checkout's HEAD. Rebuild older binaries to generate
a receipt, and keep that sidecar when copying a binary for comparison. Builds
from source archives without Git record unknown commit/source provenance.

`summary.md` reports build, raster, diff and total `mean/p50/p95/p99` in
milliseconds, aggregated over profiler checkpoints from all repeats.
`summary.json` also includes search timing, maxima, checkpoint counts and the
elapsed-time distribution across repeats. Extended profiles add composition,
input, output and decoded-event response timing plus emitted UTF-16 characters,
input association, used heap and surface readiness. Optional phases remain
absent when an older binary does not measure them; per-metric sample counts
make partial coverage explicit. Input/response statistics exclude idle frames
with no associated event. Used heap includes garbage and is not retained memory;
emitted characters are not PTY bytes. `search` is nested in composition.

These are sampled frame diagnostics, not input-to-paint latency or percentiles
of all frames. The reported `Queue` time (`input_elapsed_s` in JSON) includes
input injection, render backlog and the configured quiet window (500 ms by
default). Compare it
between paired runs; its absolute value is not a per-event latency.

Compare before/after runs on the same host with the same SDK, compiler options,
fixture, settings and harness parameters. Repeat pairs in opposite orders and
avoid overlapping probes or heavy background load. Investigate a repeated
10–15% regression or increasing queue-drain time; small differences on an
arbitrary machine are not a hard failure. A lower sampled mean alone does not
establish an overall speedup.

### Paired Markdown matrix

`markdown_benchmark.py` is a separate opt-in entry point using the same PTY
lifecycle, settings, parser/statistics and binary receipt validation. It does
not expand the canonical `perfSmoke`/`perfCheck` scenario set.

```bash
python3 -B verification/performance/markdown_benchmark.py \
  --binary apps/tuink/launcher/build/native/nativeCompile/tuink \
  --label=markdown-before --frames=60 --repeats=1 \
  --fixtures=paragraphs,code --sizes=24x80 --scenarios=down,shift-down
```

Use the same command and a new label after the change. To exercise the larger
matrix, select `--fixtures=paragraphs,code,table,embedded`,
`--sizes=24x80,50x180` and
`--scenarios=down,shift-down,wheel,hscroll,mouse-drag`. Defaults are 120 events,
one repeat, 600 fixture lines, both sizes/surfaces and down/shift-down/wheel.
`--surfaces=source,preview` can select one surface while diagnosing a case;
keep both for the paired comparison. Horizontal cases apply only to wide
code/table fixtures. The deterministic code fixture includes tabs, Cyrillic,
CJK and supplementary characters; embedded content contains TeX and Mermaid.

The matrix waits for actual Source startup and an accepted Preview layout,
then injects `--warmup-events=30`. A visible File-menu open/close fence proves
the preceding input queue was processed, including unchanged frames with no
output; only then does it wait for quiet output. Horizontal pan uses common
SGR wheel events with mouse tracking enabled. Startup and
initial Preview readiness are recorded separately from measured interaction
profiles. Screen parsing is disabled during the measured loop; only a bounded
output tail and a cumulative PTY byte count remain. Warmup does not imply that
every subsequently revealed row was previously indexed; the accepted layout
and current surface are ready before the measured sequence begins.

Each run under `build/performance/markdown/` contains fixtures, settings,
per-case logs and `summary.json`/`summary.md`. Metadata retains terminal sizes,
fixtures/surfaces/scenarios, every delay/timeout, warmup count, hashes of the
matrix harness/shared harness/screen oracle, and the binary's own provenance.
Records written before each measured stream are excluded from that case's
sampled timing statistics. Actual received PTY byte distributions are separate
from the profiler's UTF-16 character counter. Fixture bytes are preserved and
must remain identical across paired runs. This is a diagnostic matrix, not a
hard wall-clock performance gate.

## Large-file memory and acknowledged input

`memory_benchmark.py` is an opt-in Linux resource probe for native TUInk. It
uses fresh settings and an interactive 24x80 PTY, pins each editor to one CPU,
and prewarms the input file cache. The default matrix repeats 4 KiB, 1 MiB,
10 MiB and 50 MiB files three times. Corpora contain short ASCII rows,
multilingual UTF-8 with emoji and combining marks, or 16 KiB lines. The
long-line matrix starts at 1 MiB so every fixture supports the navigation test.

```bash
python3 -B -m unittest discover -s verification/performance -p test_memory_benchmark.py
python3 -B verification/performance/memory_benchmark.py \
  --binary apps/tuink/launcher/build/native/nativeCompile/tuink --label=after
```

Preserve a before executable and its adjacent `.build.json` receipt before
rebuilding. Run both versions with the same harness and arguments, sequentially,
without concurrent compilation or other benchmarks. `--sizes` accepts exact
byte sizes, `--kinds` selects `ascii,unicode,long-lines`, and `--heap` optionally
sets an explicit runtime heap limit. Refused files are recorded separately;
runtime admission limits are not bypassed. `--edits=12` repeats the insert/Undo
pair within a process to expose GC tails separately from one cold edit; sample
arrays and p95 values are retained in the JSON.

Each successful session verifies the first and final content, acknowledges
30 individual Down keys by their exact cursor line, then inserts and undoes
one character. JSON records first visible document time, open RSS, load and
whole-session high-water RSS, idle CPU, navigation p50/p95, edit/Undo round
trips, normal exit status, binary provenance and the harness hash. Linux
`/proc` sampling begins only after exec, excluding inherited Python high-water
memory. It does not count filesystem page cache as editor RSS. A 2 GiB RSS
guard bounds accidental oversized probes.

Acknowledgments include PTY transport and Python screen parsing, with roughly
1 ms polling resolution. They are not physical key-to-display latency. Keep
the canonical render profiler's phase and response distributions alongside
this probe when assessing UI regressions. GC timing can change RSS and peaks;
compare repeated distributions rather than treating one run as retained heap.

## Optional PGO training

PGO is experimental and specifically requires **Oracle GraalVM 25.0.4+7.1
Native Image**: Oracle JDK alone is insufficient, and GraalVM Community does
not support PGO. It uses the same pinned SDK and `verifyNativeToolchain`
preflight as ordinary native builds. Run the harness
self-test without a native SDK or editor binary:

```bash
./gradlew :app:pgoHarnessTest
```

It requires POSIX Python 3.10+ as `python3`, is available without `-Ppgo`,
and runs explicitly in CI. Train and optimize the default glibc target:

```bash
./gradlew :app:nativeProfileTrain -Ppgo
./gradlew :app:nativeDist -Ppgo
```

`nativeProfileTrain` first builds the instrumented binary.
`nativeProfileOptimize -Ppgo` performs fresh training and the optimized
build together. Training runs five checked PTY sessions: Java, Python, YAML and
Rust editing, plus mouse drag. Editing sessions verify saved bytes; every
session must exit normally with code zero and produce a fresh nonempty profile
before the profiles are merged.

The default profile is `.local/pgo/<target>/profile.iprof`, with an adjacent
`profile.iprof.json` receipt binding it to the SDK, classpath, compiler arguments,
CPU/libc target and harness. Retrain when these inputs change. Use
`-PpgoProfile=<path>` for a custom ignored location outside build directories
when selecting one libc.
Pass `-Pmusl` to every command for a separate musl profile and binary;
`-Ptarget=all` processes both libc targets with separate profiles. With `all`,
use `-PpgoGlibcProfile=<path>` and `-PpgoMuslProfile=<path>` for custom paths;
the shared `-PpgoProfile` is rejected. Explicit `nativeProfileGlibc*` and
`nativeProfileMusl*` tasks select their named libc; do not add a contradictory
libc selector. All profile path properties require PGO to be enabled; shared
and per-target paths must agree when both are supplied for the same target.
Profiles survive `clean` and remain local build inputs.

`nativeDist -Ppgo` exposes the selected bare executable as
`build/native-dist/glibc-pgo/tuink`, or `build/native-dist/musl-pgo/tuink` with
`-Pmusl`. The compiler's intermediate optimized binaries remain separate outputs:

```text
apps/tuink/launcher/build/native/nativePgoOptimizedCompile/tuink-pgo
apps/tuink/launcher/build/native/nativeMuslPgoOptimizedCompile/tuink-musl-pgo
```

`nativeDistTarGz` uses an ordinary Oracle O3 binary by default; `-Ppgo`
selects the optimized archive, and `-Pmusl` selects its libc. `nativeDeb -Ppgo`
uses optimized glibc, with the same package name and version as the ordinary
package. `distributionArchives -Ptarget=all -Ppgo` produces
all five application archives. `release` adds the selected PGO archives only
with `-Ppgo` or the legacy `-PenablePgo`. Explicit per-variant archive tasks and
the legacy `-Ptarget=glibc|musl|all` selector remain supported.
Packaging requires matching existing profiles and does not train automatically.
Profiles, receipts, training measurements and instrumented binaries are excluded. See
[PGO build instructions](../../docs/building.md#pgo) for target prerequisites and
profile validation.

Training is not a timing comparison: instrumentation adds overhead. Evaluate
optimized binaries on separate representative corpora against the ordinary
Oracle O3 binary from the same SDK, using paired runs. Measure CPU, wall time,
RSS and sampled render diagnostics separately. PGO does not establish a general
speedup, and checkpoint statistics do not establish all-frame latency
percentiles.
