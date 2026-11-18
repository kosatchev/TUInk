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
It also depends on `logSearchHarnessTest`, which checks Log/search corpora,
screen oracles, resource phases, and cgroup membership proofs with pure tests.
It runs explicitly in CI, separately from the JVM
`check` task. `perfSmoke` and `perfCheck` depend on that self-test and build the
selected native variant: ordinary glibc by default, `-Pmusl` for musl and
`-Ppgo` for PGO. Combine the flags for musl PGO, or use `-Ptarget=all` to measure
both libc targets. PGO requires a matching existing profile. The tasks also
require the [native toolchain](../../docs/building.md#native-toolchain) and a
pseudo-terminal.
Native compiler tasks write a binary-adjacent `<binary>.build.json` receipt
after a successful build. This adds no Python prerequisite to native compilation.

The separate [Log follow experiment](../../docs/log-mode.md#воспроизводимый-эксперимент)
measures append-to-visible latency during full-file preparation, RSS, pinned
history, and the transition back to editing on 100–10000 MiB inputs. Its pure
self-tests run with `python3 -B -m unittest discover -s verification/performance
-p test_log_follow_benchmark.py -v` or as part of `perfHarnessTest`.
See the [2026-11-12 Log results](log-mode-results-20261112.md) for the measured
100/1000 MiB runs, reproduction commands, and limits of those measurements.

The [2026-11-13 Log/search report](log-search-results-20261113.md) records native
search baselines, per-phase RAM/CPU and input-to-screen timings, partial scope
comparison commands, giant bounded observations, and cgroup membership proof.
It records the completed R5 search/resource matrix, native paste gates, and
1000/10000 MiB Log follow scenarios with full SHA and normal-exit proofs,
plus three independent 1000 MiB tabs and a native All tabs count of 2736783111.
Intermediate reader regressions are kept separate from final measurements.
Search and scope pure tests
also run through `perfHarnessTest`:
`python3 -B -m unittest discover -s verification/performance
-p test_search_resource_benchmark.py -v` and the corresponding
`test_resource_scope_probe.py` invocation.
The same report documents the separate JVM
[SearchAllocationProbe.java](SearchAllocationProbe.java): current-thread
allocation counters for streamed counts and bounded viewports, with cold
compilation measured separately. Its virtual-source results are not native
editor RSS or UI latency measurements.

The subsequent [RAM/CPU cycle](memory-cpu-results-20261113.md) uses R5 as its
baseline and profiles the real file provider with JFR and thread allocation
counters. It covers bounded count-to-navigation hints, borrowed sequential
line cursors, reusable matcher scratch, and worker-prepared prefixes of long
lines. JVM allocations and forced-GC heap are reported separately from native
RSS and input-to-screen latency. Six matched native pairs cover 1/100/1000 MiB,
long lines and Unicode; they show faster full counts and repeated navigation,
lower long-line peaks, unchanged short-line peaks, and higher residual RSS in
several scenes. Additional after-only controls are listed separately. Final R2
reruns cover 1000 MiB, long lines, the corrected live Log history, and a 384 MiB
cgroup; the failed R1 follow and the scope of each binary remain explicit.

The [RAM/long-line follow-up](memory-followup-results-20261113.md) uses that
R2 as its baseline and preserves intermediate F1 separately from final F2.
All twelve native F2 cases passed on one executable, including the complete
10000 MiB count, Unicode, three independent 1000 MiB tabs, both 1 MiB pastes,
live Log and a 384 MiB cgroup. The report separates JVM render-plan allocation
reductions from native RSS and acknowledged input. Ordinary long-line scroll
and several peaks improved; residual RSS, first Log End/Home and pattern-field
timings remain mixed. Source archives, binary receipts and failed diagnostic
attempts remain explicit.

The [full-open CPU and recovery cycle](loading-cpu-and-recovery-results-20261113.md)
profiles copying, SHA-256, strict decoding and indexing, then compares the real
storage open with frozen before/after jars. [LoadingCpuProbe.java](LoadingCpuProbe.java)
keeps isolated diagnostic passes separate from the integrated path and verifies
every loaded cursor against an independent full-content digest.
[RecoveryCpuProbe.java](RecoveryCpuProbe.java) measures cancelled checkpoints and
finalization separately from their initial capture. These are JVM diagnostics.

[loading_recovery_benchmark.py](loading_recovery_benchmark.py) checks native full
readiness, Undo during a live recovery capture, confirmed discard and normal
exit. Its separate crash case kills only its own process after a committed
checkpoint, then verifies Restore through Save As with exact bytes/SHA. Use
the same `--fixture` for both versions and preserve the private homes, source
proofs and exit receipts. Pure protocol tests run through `logSearchHarnessTest`.

[long_line_operations_probe.py](long_line_operations_probe.py) checks exact
caret/body positions, current-height PageDown after edit/Undo, the true line
tail after End, Home and all visible finite regex/glob highlights. Its read-only
Log mode checks unique source head/tail markers without inventing a numeric
caret status or a complete search count. Run it serially with a fresh output
directory; the follow-up report includes commands and resource guards.

The [long-line viewport and memory cycle](longline-memory-results-20261113.md)
profiles the delayed Home after End on 8 MiB lines. Its real-provider
[PreviewHomeProbe.java](PreviewHomeProbe.java) separates worker CPU/allocation,
retained viewport units and diagnostic post-GC JVM heap from native RSS.
The native probe accepts an immutable `--fixture` for matched before/after
runs and records per-phase logical process I/O separately from storage-accounted
bytes. Optional `--native-stderr-log` keeps GC diagnostics outside the PTY;
diagnostic runs remain separate from ordinary timing pairs.

The [editor stabilization cycle](editor-stabilization-results-20261113.md)
separates completed opening from retained partial-search ownership and profiles
duplicate external SHA passes and navigation reads.
[StabilizationIoProbe.java](StabilizationIoProbe.java) runs identical bytecode
against frozen before/after jars with a real file-backed session. Warm navigation
is separate from deliberate provider-cache eviction. Shared resource phases
also record `sampled_process_io_before/after/delta`; unavailable/reset counters
remain null and explicit operation probes retain their finer phase counters.
The report includes matched native runs, separate immediate and settled ordinary
navigation, and actual editor membership in 384 MiB scopes. Main runner scopes
alone did not cap editor memory; CPU/I/O savings do not imply lower RSS or
uniformly faster startup commands. Existing resource budgets are retained.

[native_paste_probe.py](native_paste_probe.py) inserts a file-backed tmux buffer
into its own scratch document, checks UTF-16 cursor acknowledgment, saves and
verifies exact content SHA/size, and requires normal exit. It measures 100 KiB
and 1 MiB ASCII/Unicode bulk input separately from search. Its pure corpus,
status, and refusal checks also run through `logSearchHarnessTest`.

[multi_tab_search_probe.py](multi_tab_search_probe.py) opens separate disk files
in independent tabs, checks active-only and complete All tabs counts and all
visible highlights, scrolls during counting, and cancels a new running query.
It requires exact source proofs and normal exit. Its cancellation report keeps
UI acknowledgment, the optional worker receipt, and post-close CPU/RSS separate.
Run it serially with a new output directory; the Log/search report includes
the 3×1000 MiB command and a smaller 2×100 MiB protocol smoke.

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

The opt-in disk-backed matrix permits files through 10 GiB. Keep its output on
a filesystem with room for the corpus and private snapshots; `/tmp` can be a
small RAM filesystem. For example:

```bash
python3 -B verification/performance/memory_benchmark.py \
  --binary apps/tuink/launcher/build/native/nativeCompile/tuink \
  --output-root build/performance/large-files --label=paged --large-files \
  --sizes=104857600,524288000,1048576000,5242880000,10485760000 \
  --kinds=ascii --repeats=1 --edits=12 --heap=256m --timeout=300 \
  --shutdown-timeout=300 --remove-fixtures
```

This additionally records first terminal paint and jumps to both document ends.
The child uses its case directory for `XDG_CACHE_HOME`, keeping private disk
snapshots separate from the real user's cache. `--remove-fixtures` removes each
corpus after its cases; result JSON, settings, and screen receipts remain.
It does not remove failed cases automatically.
Normal shutdown time is recorded separately; a first recovery base export can
still be draining after a quick edit/Undo pair. Increase `--shutdown-timeout`
explicitly for huge-file durability tests; forced termination remains a failure.

The filesystem host pages files beyond the resident decoder's admission
(at most 64 MiB, reduced by available heap). Previously admitted files retain
their existing resident path and command behavior. Large-document scrollbars use bounded
observations: visible text/geometry is exact, while unvisited line widths and
wrapped row totals are estimates. This avoids full-document layout arrays and
owner-thread scans. Optional syntax/bracket context stops at cold offscreen
pages rather than loading them during a frame. Small resident documents retain
their existing exact layout path.

`large_file_pty.py` additionally checks a cold scrollbar jump followed by queued
typing/tab actions, exact streaming Save, cancellation and crash recovery through
the real native UI. It uses a disk output root, private profile/cache, explicit
heap/RSS guards, normal-exit assertions and binary provenance. Run separately
from compilation and other benchmarks:

```bash
python3 -B verification/performance/large_file_pty.py \
  --binary apps/tuink/launcher/build/native/nativeCompile/tuink \
  --output-root build/performance/large-file-pty --size 100MiB \
  --heap 128m --timeout 120 --large-files
```

`LargeFileProbe.java` is an additional JVM-only diagnostic. Compile it with
`javac -cp <built-editor-runtime-classpath> -d <probe-classes>` and run
`java -Xmx128m -XX:+UseSerialGC -cp <probe-classes>:<runtime-classpath>
LargeFileProbe <corpus> <new-output>`. Use the same `MEMORY_BEGIN`/`MEMORY_END`
LF fixtures as the PTY harness and an isolated on-disk `XDG_CACHE_HOME`.
It verifies immutable snapshots, EOF editing and Undo, viewport cache isolation,
and byte-for-byte SHA-256 equality after streaming Save As. Its JSON contains
open/save times, edit/Undo distributions, source memory estimates, and Linux
RSS/HWM. Its direct engine timings do not measure UI response; retain PTY
results alongside them. Heap limits describe Java heap, not total process RSS.

## Сравнение TUInk, Vim, Nano и mcedit

`editor_comparison.py` — отдельное воспроизводимое сравнение памяти, открытия
и подтверждённого ввода в установленных редакторах. Нужны Linux с `/proc`,
Python 3.10+, `tmux`, `vim`, `nano`, `mcedit` в `PATH` и готовый native-бинарник
TUInk. Сборку выполняют заранее; матрицу запускают последовательно, без
параллельных сборок и других бенчмарков. Для новой матрицы нужен новый
`--output-root` на дисковом файловом разделе со свободным местом для корпусов,
Vim swap и приватных файлов редакторов. Размер корпуса не равен максимальному
расходу диска; RAM-backed `/tmp` для больших файлов не подходит.
Скрипт отказывается работать на tmpfs/ramfs и проверяет свободное место:
перед стартом требуется сумма размеров всех корпусов выбранных видов плюс
три максимальных файла и запас 2 GiB. Перед каждым отдельным опытом требуется
не менее `2 × размер текущего файла + 2 GiB` свободного места. Эти проверки
не ограничивают фактический расход диска во время опыта; при расширении
матрицы учитывайте сохраняемые recovery.

Новая загрузка с предпросмотром и режимами ресурсов проверяется отдельно:
[результаты и команды повторения](loading-resource-results-20261112.md).

Запуск из корня репозитория:

```bash
python3 -B verification/performance/editor_comparison.py \
  --tuink apps/tuink/launcher/build/native/nativeCompile/tuink \
  --output-root build/performance/editor-comparison/ascii-01 \
  --sizes 4096,1048576,10485760,52428800,104857600,1048576000,10485760000 \
  --kinds ascii \
  --editors tuink,tuink128,vim,vim128,nano,mcedit \
  --repeats 3 --large-repeats 1 --edits 12 \
  --rss-limit-mib 1536 --open-timeout 300 --shutdown-timeout 300
```

Размеры задаются в байтах: значения по умолчанию соответствуют 4 KiB,
1, 10, 50, 100, 1000 и 10000 MiB. Это двоичные MiB, поэтому последний файл
не обозначается как 10 GB. До 100 MiB включительно выполняются три повтора,
выше — один; параметры `--repeats` и `--large-repeats` меняют это правило.
Основная матрица использует ASCII; `--kinds ascii,unicode,long-lines` добавляет
многоязычный UTF-8 с emoji и combining marks, а также строки длиной около
16 KiB. Для такой матрицы нужен отдельный выходной каталог и больший запас
диска. Корпуса детерминированы, содержат начальный и конечный маркеры; их
размеры и SHA-256 сохраняются и проверяются после измерений.

Прерванную матрицу можно продолжить, повторив ту же команду с тем же
`--output-root` и добавив `--resume`. Проверяются совпадение бинарников
и версий редакторов, параметров матрицы и SHA-256 уже созданных корпусов.
Завершённые случаи с исходом `ok`, `refused` или RSS `resource_guard`
используются повторно. Guard по нехватке памяти всего хоста повторяется
автоматически: он не считается результатом редактора. Остальные случаи
и незавершённые попытки архивируются в каталоги
с суффиксом `-excluded` и запускаются заново. Исходный `metadata.json`
сохраняется; новые metadata и calibration получают суффикс `-resume-…`,
а прежний `results.json` копируется в `results-before-resume-….json`.
Сводные результаты обновляются по действующим случаям, архивные попытки
в них не подмешиваются.

### Профили и сопоставимость

Каждый процесс открывает один файл в pane `24×80` с `TERM=tmux-256color`,
локалью `C.UTF-8` и одинаковой привязкой к одному CPU. Используются отдельные
`HOME`, каталоги XDG и `TMPDIR`, поэтому пользовательские настройки и плагины
не меняют опыт. Порядок редакторов сдвигается между повторами. Undo остаётся
включённым; вкладки и дополнительные окна не закрываются ради экономии памяти.
Эта матрица измеряет один открытый документ и не характеризует стоимость
нескольких вкладок.

`--resource-mode auto|memory|time` выбирает политику хранения TUInk; по умолчанию
`auto`. Это отдельная переменная от `tuink128`. Изменив режим, используйте новый
выходной каталог. Текущий протокол имеет `measurement_schema=2`; серии схемы 1
нельзя продолжать через `--resume` со схемой 2.

| Профиль | Отличия |
|---|---|
| `tuink` | Native TUInk без явного ограничения heap. Профиль plain: без переноса строк, мыши, подсветки синтаксиса, rainbow brackets, подсветки совпадающего выделения, diff gutter и видимых пробелов; автоматические отступы, пары и списки отключены. Панель вкладок и Undo сохранены. |
| `tuink128` | Тот же профиль с `-Xmx128m`: ограничен Java heap native runtime, общий RSS может быть выше. |
| `vim` | `-N -u NONE -i NONE --noplugin`, без пользовательских конфигураций, плагинов, синтаксиса, modeline, spell и переноса строк. Служебный statusline показывает позицию. Swap включён и направлен в каталог опыта; `-n` не используется. |
| `vim128` | Тот же Vim с `maxmem=131072 maxmemtot=131072`, установленными через `--cmd` до загрузки файла. Это порог кеша текста в KiB с выгрузкой в swap, а не предел heap или RSS процесса. Undo, регистры и другие структуры расходуют дополнительную память. |
| `nano` | `-I -c -w`: конфигурации не читаются, позиция курсора видна, автоматический жёсткий перенос выключен. Undo сохранён. |
| `mcedit` | Свежий `mc/ini`, без подсветки синтаксиса, typewriter wrap, автоформатирования абзацев, автоотступов, видимых пробелов/табов и полного сбора слов для completion. Подробная позиция, tab spacing 4; subshell выключен. Предупреждение о большом файле подтверждается и сохраняется в результате. |

Это сравнение заданных профилей plain, а не заводских настроек. В частности,
`tuink128` и `vim128` нельзя называть одинаковым ограничением памяти:
первый ограничивает heap, второй — кеш текста. Vim swap не отключён ни в одном
профиле. Предупреждение mcedit о размере само по себе не считается отказом
открыть файл. Точные аргументы и созданные настройки сохраняются вместе с
результатами и имеют приоритет над кратким описанием профиля.

### Что измеряется

Перед каждым опытом весь корпус последовательно читается для прогрева
файлового кеша. Linux page cache не сбрасывается; полная резидентность файла
в RAM, особенно для 10000 MiB, не гарантируется. Это опыт после
предварительного чтения, а не проверка cold-disk startup. Политику кеша нужно
сохранять одинаковой в повторных сравнениях.

tmux служит общим эмулятором терминала и источником снимков экрана.
`first_paint_ms` означает первый непустой экран, включая предупреждение.
`first_head_ms` и `first_tail_ms` отмечают первые видимые маркеры начала и конца;
сразу после начала посылается первый переход в конец. Ранний предпросмотр
допустим для этих двух метрик. `full_ready_ms` требует обычного статуса позиции
с полным ожидаемым числом строк; `open_ms` является его псевдонимом.
Статус предпросмотра не принимается за готовую модель. До готовности TUInk
также получает до трёх пар переходов начало/конец; подтверждённые в предпросмотре
образцы образуют отдельное распределение отклика. Затем проверяются обычные
переходы; поздний `jump_to_end_ms` уже является повторным посещением хвоста.
Для Nano таймер готовности включает Ctrl+C для отображения позиции.
После
паузы 0,5 с измеряются RSS открытого документа, CPU за следующую секунду, навигация,
повторные вставка символа и Undo с подтверждением видимого результата.
Для Vim вставка включает вход в Insert mode и выход из него; это часть
его последовательности действий. Время нормального завершения записывается
отдельно. Аварийный выход и принудительная очистка не считаются успешным
завершением.
Ранняя секундная выборка CPU может включать фоновую работу после открытия;
она не характеризует установившийся простой редактора.

Задержки включают отправку команд tmux, работу эмулятора, получение снимка
и проверку Python. Это время до подтверждённого экранного результата,
а не чистая стоимость команды редактора или физическое key-to-display время.
`calibration.json` фиксирует задержку общего транспорта. Значения около этого
уровня нельзя уверенно ранжировать как различие движков.

RSS и high-water RSS читаются из `/proc` для самого редактора после проверки
exec; процессы Python и tmux не прибавляются к RSS редактора. Эти величины
не равны полному расходу RAM системы: файловый page cache, swap и дисковые
снимки нужно рассматривать отдельно. JSON сохраняет также наблюдавшийся swap
процесса и ресурсные samples. Опция `--rss-limit-mib 1536` задаёт защиту стенда,
а не заявленный предел размера файла. Срабатывание guard, явный отказ
редактора, timeout и abnormal exit различаются; по остановке guard нельзя
делать вывод «редактор не поддерживает этот файл».

Сравнивайте распределение полной пары edit+Undo с учётом GC и выделений
памяти. При трёх повторах и `--edits 12` получается 36 пар на сочетание
редактора, размера и вида корпуса; один повтор большого файла даёт только
12 пар. Исходные edit, Undo и парные samples сохраняются. p95 малой выборки
чувствителен к единичной задержке; отдельные edit/Undo без контекста пары
и GC не доказывают устойчивого выигрыша.

В выходном каталоге сохраняются `metadata.json` с версиями, хешами бинарников
и скриптов, аргументами и данными окружения; `fixtures.json`, `results.json`
и `calibration.json`. `summary.json` группирует случаи по редактору, виду
и размеру корпуса и режиму ресурсов: показывает число запусков и все исходы, медианы RSS
и времени открытия, максимумы пиков RSS. p50/p95 навигации, edit, Undo
и полной пары рассчитываются по объединённым исходным samples успешных
запусков, а не усреднением их перцентилей. В численные метрики сводки входят
только случаи с `outcome=ok`; отказ, guard и другие неуспешные исходы
сохраняются в счётчиках отдельно. Для каждого опыта остаются `result.json`,
`samples.json`, снимки экрана, настройки, manifest с argv/env и receipt
завершения дочернего процесса. Сохраняйте эти исходные данные вместе
с итоговыми таблицами: результаты разных профилей, размеров, видов корпуса
и политик кеша нельзя объединять в одно число.

### Контрольный замер 12.11.2026

Ниже — завершённая ASCII-матрица до 10000 MiB из
`build/performance/editor-comparison/ascii-20261112/summary.json` и
`results.json`. Стенд: Intel Core i5-11300H, 4 ядра / 8 потоков, 16 GB RAM
(`MemTotal` около 15,3 GiB), Linux; каждый редактор закреплён за CPU 0.
Файл предварительно прочитан, pane `24×80`, профили plain из таблицы выше.
Версии: Vim 9.1, Nano 7.2, mcedit 4.8.30, tmux 3.4. До 100 MiB — три
запуска и 36 пар edit+Undo, выше — один запуск и 12 пар при успешном открытии.
Всего 102 случая: 98 успешных и 4 остановленных RSS guard.
Эта историческая серия использует схему 1: раннего предпросмотра в измеренном
TUInk ещё нет, `open_ms` соответствует показу начала готового документа.
Её таблицы сохраняют прежние значения и порядок действий; новые результаты
с разделением начала, хвоста и полной готовности приведены в отдельном отчёте.

Измерен TUInk 0.20.0 native glibc, Oracle GraalVM 25.0.4+7.1,
O3 / Serial GC. Бинарник собран 12.11.2026 в 10:40:33 UTC из dirty workspace
на базе `444917533` с runtime-изменениями, позднее зафиксированными
в `2ebcd21c7`; checkout при измерении — `079f37f4e`.
Это не clean build последнего коммита. SHA-256 бинарника:
`08cc8eded18b6cb3c1ece90a313d9392d7509ece526655649217e67971296820`;
полный build receipt сохранён в metadata.

В каждой ячейке ниже: **медиана RSS после открытия / максимальный пик RSS
всего сеанса**, в MiB. Пик включает навигацию, edit+Undo и завершение;
он не обозначает память, постоянно удерживаемую открытым файлом.
Для 1000 и 10000 MiB показания относятся к единственному запуску.

| Файл | TUInk | Vim | Nano | mcedit |
|---|---:|---:|---:|---:|
| 4 KiB | 36,5 / 47,8 | 9,6 / 9,7 | 3,2 / 3,2 | 10,6 / 10,7 |
| 1 MiB | 54,2 / 95,9 | 10,8 / 10,9 | 5,0 / 5,0 | 11,4 / 11,5 |
| 10 MiB | 106,0 / 171,3 | 21,0 / 21,0 | 20,8 / 20,8 | 20,5 / 20,5 |
| 50 MiB | 280,7 / 425,5 | 65,9 / 65,9 | 91,2 / 91,2 | 60,5 / 60,6 |
| 100 MiB | 40,3 / 67,3 | 122,0 / 122,4 | 179,2 / 179,2 | 110,6 / 110,6 |
| 1000 MiB | 54,8 / 82,1 | 1133,4 / 1133,5 | RSS guard | 1010,9 / 1011,1 |
| 10000 MiB | 79,6 / 88,8 | RSS guard | RSS guard | RSS guard |

Nano на 1000 MiB остановлен защитой при RSS 1536,8 MiB; успешное открытие
и задержки для этого случая не заявляются. Это результат заданного guard,
а не доказательство ограничения формата или максимального файла Nano.
На 10000 MiB обычные Vim, Nano и mcedit также превысили guard 1536 MiB;
их успешное открытие в этой матрице не проверено.
Снижение RSS TUInk между 50 и 100 MiB связано с переходом от resident-загрузки
к постраничному источнику; расход памяти здесь не растёт монотонно с файлом.

**Время отображения начала файла и память: секунды / RSS после открытия,
MiB.** В каждой ячейке — `open_ms_median / 1000` и
`open_rss_mib_median`. До 100 MiB включительно это отдельные медианы трёх
запусков; для 1000 и 10000 MiB — единственный запуск. RSS измерен после
проверки Down/Up и паузы 0,5 + 1 с; это не пик загрузки и не память
в точный момент остановки таймера открытия. Максимумы RSS всего сеанса
приведены в таблице выше. Все размеры здесь — ASCII с короткими строками.
Профили `128m` и «кэш 128» описаны выше и задают разные ограничения памяти.

| Файл | TUInk | TUInk `128m` | Vim | Vim, кэш 128 MiB | Nano | mcedit |
|---|---:|---:|---:|---:|---:|---:|
| 4 KiB | 0,143 / 36,5 | 0,153 / 36,6 | 0,008 / 9,6 | 0,008 / 9,6 | 0,007 / 3,2 | 0,015 / 10,6 |
| 1 MiB | 0,193 / 54,2 | 0,188 / 54,3 | 0,008 / 10,8 | 0,010 / 10,8 | 0,012 / 5,0 | 0,015 / 11,4 |
| 10 MiB | 0,534 / 106,0 | 0,254 / 38,7 | 0,043 / 21,0 | 0,041 / 20,8 | 0,084 / 20,8 | 0,032 / 20,5 |
| 50 MiB | 2,455 / 280,7 | 0,874 / 39,3 | 0,120 / 65,9 | 0,116 / 65,9 | 0,273 / 91,2 | 0,068 / 60,5 |
| 100 MiB | 1,938 / 40,3 | 1,706 / 40,2 | 0,238 / 122,0 | 0,244 / 122,1 | 0,513 / 179,2 | 0,139 / 110,6 |
| 1000 MiB | 15,252 / 54,8 | 15,601 / 55,1 | 2,727 / 1133,4 | 2,787 / 151,5 | RSS guard | 1,123 / 1010,9 |
| 10000 MiB | 166,172 / 79,6 | 149,939 / 64,7 | RSS guard | 30,088 / 266,5 | RSS guard | RSS guard |

Метрика включает запуск runtime/редактора, первичную подготовку документа,
отрисовку и подтверждение начального маркера с позицией на строке 1 через
tmux. У Nano включён Ctrl+C для показа позиции, у mcedit — автоматическое
подтверждение предупреждения о большом файле. Настройка терминала и
предварительное чтение корпуса выполняются до запуска таймера.
Это не чистое время чтения с диска: проверка перехода в конец и полного
числа строк выполняется после фиксации `open_ms`. Доступность всех позиций
и завершение фоновой работы к этому моменту не утверждаются.
`first_paint_ms`, который может означать только экран загрузки или диалог,
в эту таблицу не входит. `RSS guard` означает остановку при 1536 MiB RSS
без подтверждённого открытия; время такой попытки не подставляется вместо
успешного результата. Во всех случаях действует описанное выше
предварительное чтение корпуса и привязка редактора к одному CPU.

В отдельных профилях ограничения памяти получены следующие результаты:

| Профиль и файл | RSS открытия / пик, MiB | Открытие, с | Пара edit+Undo p50 / p95, мс |
|---|---:|---:|---:|
| `tuink128`, 50 MiB | 39,3 / 66,3 | 0,874 | 15,7 / 22,0 |
| `vim128`, 1000 MiB | 151,5 / 151,7 | 2,787 | 31,3 / 33,1 |
| `tuink128`, 10000 MiB | 64,7 / 69,7 | 149,939 | 18,7 / 25,7 |
| `vim128`, 10000 MiB | 266,5 / 266,6 | 30,088 | 31,7 / 32,5 |

Для сравнения, обычный TUInk на 50 MiB открывался за 2,455 с, а пара
edit+Undo занимала p50 108,0 / p95 259,4 мс. Профиль с heap 128 MiB раньше
переключается на постраничную загрузку и на этом корпусе снижает и память,
и задержки. На тех же 50 MiB обычный Vim показал 31,3 / 33,9 мс на пару,
Nano — 6,0 / 7,9 мс, mcedit — 6,5 / 9,4 мс. Эти измерения Vim включают
`iZ<Esc>` и `u`, поэтому различия не следует приписывать только стоимости
вставки символа в движке.

Быстрое открытие mcedit не означает столь же быстрый переход к концу:
на 1000 MiB он занял 11,037 с, обратный переход — 10,990 с;
у TUInk переход к концу занял 3,9 мс, у Vim — 1,8 мс.

На 10000 MiB обычный TUInk открыл документ за 166,172 с;
пара edit+Undo показала p50 22,0 / p95 34,6 мс. Нормальный выход после
сценария занял 71,333 с. У `tuink128` нормальный выход занял 72,627 с,
у `vim128` — 0,419 с. Низкий RSS TUInk на огромном файле сопровождается
длительным открытием и завершением; эти времена входят в результаты.

Каталоги `*-excluded` сохраняют прежнюю попытку mcedit с необработанным
предупреждением о размере и попытку TUInk, остановленную guard по памяти
хоста. После повторов в `results.json` и `summary.json` находятся действующие
случаи; архивные попытки в приведённые метрики не входят. Исходные metadata,
resume receipts и прежние results сохранены рядом для проверки происхождения
данных.

Все задержки включают общий транспорт tmux и относятся к данному корпусу
и стенду; малые задержки сопоставляются с calibration, а не трактуются
как чистое время движка.

Дополнительно выполнено 12 запусков с файлами 100 MiB другого состава
(`shapes-20261112`): UTF-8 с кириллицей, CJK, emoji и combining marks;
ASCII со строками по 16 KiB. Все завершились успешно, исходные SHA-256
сохранены. Для каждого сочетания здесь один запуск и 12 пар edit+Undo.

| Состав 100 MiB | TUInk: RSS / пара p95 | Vim: RSS / пара p95 | Nano: RSS / пара p95 | mcedit: RSS / пара p95 |
|---|---:|---:|---:|---:|
| ASCII, короткие строки | 40,3 / 23,4 | 122,0 / 34,0 | 179,2 / 10,6 | 110,6 / 7,6 |
| UTF-8 | 40,9 / 17,6 | 127,9 / 33,1 | 308,0 / 6,5 | 110,5 / 7,4 |
| Строки 16 KiB | 41,3 / 46,8 | 141,2 / 33,6 | 103,7 / 6,8 | 110,4 / 6,4 |

В этой таблице RSS выражен в MiB, p95 полной пары — в миллисекундах.
Строка ASCII объединяет три запуска основной матрицы; остальные — по одному,
поэтому небольшие различия задержек не следует трактовать как устойчивый
эффект кодировки. Само содержимое заметно влияет на память и стоимость
отрисовки: одного размера файла недостаточно для характеристики редактора.

Время отображения начала файлов 100 MiB другого состава и память:
секунды / RSS после открытия, MiB.

| Состав 100 MiB | TUInk | TUInk `128m` | Vim | Vim, кэш 128 MiB | Nano | mcedit |
|---|---:|---:|---:|---:|---:|---:|
| ASCII, короткие строки | 1,938 / 40,3 | 1,706 / 40,2 | 0,238 / 122,0 | 0,244 / 122,1 | 0,513 / 179,2 | 0,139 / 110,6 |
| UTF-8 | 1,295 / 40,9 | 1,297 / 40,9 | 0,340 / 127,9 | 0,335 / 127,9 | 0,531 / 308,0 | 0,115 / 110,5 |
| Строки 16 KiB | 1,603 / 41,3 | 1,610 / 41,4 | 0,192 / 141,2 | 0,175 / 141,1 | 0,336 / 103,7 | 0,104 / 110,4 |

Здесь используются те же метрики `open_ms` и `open_rss_mib`; для UTF-8
и длинных строк показан один запуск каждого профиля, для ASCII — отдельные
медианы трёх. RSS не включает системный page cache и дисковое хранилище
снимков документа.

```bash
python3 -B verification/performance/editor_comparison.py \
  --tuink apps/tuink/launcher/build/native/nativeCompile/tuink \
  --output-root build/performance/editor-comparison/shapes-01 \
  --sizes 104857600 --kinds unicode,long-lines \
  --repeats 1 --large-repeats 1 --edits 12
```

Итог опыта: постраничный режим TUInk ограничивает память огромных документов,
но resident-режим средних файлов остаётся заметно тяжелее конкурентов.
Обычный TUInk на 50 MiB показал p95 вставки 128,6 мс и Undo 143,9 мс,
что заслуживает отдельной оптимизации. Снижение heap раньше включает
постраничный источник и на этом корпусе улучшает оба показателя.
Это основание проверить политику выбора источника; сам опыт её не меняет.
На огромных файлах основными издержками TUInk остаются полное открытие
и подготовка recovery при завершении. Vim с ограниченным текстовым кэшем
показывает полезный баланс: выше RSS, существенно быстрее открытие и выход.
У mcedit быстрый локальный ввод сочетается с дорогими дальними переходами.
Ни эти задержки, ни срабатывания RSS guard нельзя переносить на поиск,
массовые операции, Save As или много открытых вкладок: они здесь не измерялись.

Полный локальный набор включает 114 канонических случаев: 110 успешных,
4 RSS guard. Сводные артефакты:
`build/performance/editor-comparison/report-20261112.json` и
`comparison-20261112.csv` в том же каталоге. Они объединяют ASCII и shape
матрицы, сохраняя разделение профилей и составов файлов.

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
