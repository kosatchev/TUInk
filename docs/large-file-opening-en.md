# Opening large files and choosing a resource mode

[Русский](large-file-opening.md)

TUInk first previews the beginning and end of a file. More lines become
available as it builds the index. You can edit once TUInk has verified the
encoding, made an independent snapshot and finished indexing. The early
view uses separate immutable ranges. The editor receives a complete document.

You can open up to 10 GiB for editing. Encoding, line length, memory and
space for the temporary copy can lower that limit. To read a larger local
log, set **Settings → Log mode options → Auto above** below the file size
before opening it. In [Log mode](log-mode-en.md), `Ctrl+L` jumps to a byte
or percentage and `Ctrl+T` searches forward without a complete copy.

| Opening mode | Beginning | End | Initial view |
| --- | ---: | ---: | --- |
| Ordinary large file | Up to 2,000 lines | Up to 200 lines | Beginning |
| Log | Up to 200 lines | Up to 2,000 lines, live tail | End |

Each initial fragment also has limits of 2 MiB of input and 1,048,576 UTF-16
code units. The view marks any long line cut short by those limits. Overlapping
ranges in small files merge without duplicate lines. A `?` beside the encoding
means the choice is provisional until the whole file has been checked.
Changing the encoding cancels the previous search and transfer of its match
to the new view. TUInk keeps differently decoded ranges separate. In Log,
it reconciles the confirmed history encoding with the live tail before
joining them. A paused view keeps its original text and encoding until
`Ctrl+Home` or `Ctrl+End`. Preparation continues in the background.

## Navigate and cancel

- Page Down walks through the available lines at the start, then the tail.
  Holding the key follows the same order. Page Up reverses it.
- `Ctrl+Home` and `Ctrl+End` clear the selection and move to the beginning
  or end. The next Shift selection starts there.
- The scrollbar shows the prepared beginning, an unavailable middle marked
  `▒` and an accessible end. You cannot scroll into the middle yet. It
  shrinks as indexing progresses. The thumb follows the lines and normal
  scrolling resumes when the gap closes.
- The prepared prefix has positive line numbers. The separate tail uses
  `−N` through `−1` until the ranges meet and absolute numbers are known.
  TUInk keeps visible text anchored. It defers geometry changes during a
  drag and waits to replace a tail while you select text in it.
- `Ctrl+C` reads a selection in the background. Pasting in another tab
  waits for that read. A new copy or cut cancels the pending copy and
  takes precedence on the clipboard.
- Editing, saving and whole-document operations wait for preparation to
  finish. Other tabs remain usable.
- Click `[Cancel]` on the progress line to stop opening immediately. This
  works before the preview appears, when opening from a Log tab and while
  preparing history after automatic Log activation. TUInk discards late
  results. In the active tab, Esc first closes a search or jump field or
  cancels an active log read. If only a previous search message remains,
  the first Esc cancels the open.

If TUInk cannot read a separate preview, the main open continues and reports
its own errors. Early access still requires time for full preparation, OS
file cache and disk space for the independent snapshot.

## Long lines and caching

As indexing progresses, new prefix lines come from the disk snapshot
through a bounded cache. Adding them to the view avoids copying the entire
text. Only complete logical lines appear, except at the known end of the
snapshot. The initial limits never truncate the finished document.

In early and Log views, background reads can fetch a bounded prefix of
a long disk-backed line for display. Scrolling far to the right without
a search prepares a window around the target column. TUInk scans earlier
text without keeping the whole line. A window boundary leaves the line
open. Moving the view, including pressing Home, asks obsolete reads to stop.

With no query, End streams the entire logical line in a worker and keeps
a final fragment and the last unfinished grapheme. CPU and I/O costs are
`O(line length)`. UTF-16 positions, Unicode grapheme boundaries and original
tab stops remain exact.

The last grapheme can take up to 65,536 UTF-16 code units and the final
fragment up to 262,144. If either overflows or the source cannot stream
fragments, TUInk reads the complete line. A distant numeric offset or an
active search, even one started at the final fragment, can also require the
full line. Memory use for a finished line can therefore exceed the preview
budget. Read speed, decoding and line structure determine how soon lines
appear.

Each tab owns its early-view cache. On a snapshot change it drops stale
sources and retains the current beginning, tail and visible lines. Late
reads cannot restore discarded sources. Other tabs keep their own documents
and caches.

These savings apply to the read-only view. The editor works with complete
pages. `Visible lines exceed the page-cache limit` means the visible working
set cannot fit in the cache. With wrapping off, a worker prepares the layout
of long visible lines in bounded batches for the UI thread. Wrapped layout
works line by line. Selections and copying use the full document coordinates
and content.

## Search while a file opens

The `Ctrl+F` field accepts up to 4,096 UTF-16 code units after replacing
selected text. An overlong or truncated paste leaves the query and selection
intact.

Search covers the available beginning and end and the prepared prefix.
It excludes gaps. Counting and navigation run in the background with a
separate per-frame budget for highlighting. A short display read leaves
the full search scope intact.

When both fragments overlap or touch inside one physical line, TUInk joins
them lazily into a logical line. A crossing match counts once. Regex and
whole-word searches share context across the join. The source distinguishes
a cut inside a line from one after a terminator. LF, CRLF and CR remain
line boundaries even at the fragment limit. Unknown boundaries and gaps
prevent a join. Joining avoids provider reads on the UI thread and preserves
the memory bounds of sequential readers, prefix reads and streaming End.

TUInk highlights visible matches, marks the current one separately and
avoids storing an object for every match. `подсветка ограничена` means
the highlighting budget ran out.

Literal text, masks without `*` and regexes with provably finite context
such as `a.a` or `[a-z]{1,3}` can use a sufficient prefix for highlighting.
Masks with `*`, end anchors and other unsupported regex constructs can
require a full line. A fallback or skipped highlight leaves counts and
navigation unchanged. Arbitrary regexes can require additional memory.

Each query captures a fixed scope by default. Newly prepared lines do
not trigger automatic recounts. This makes CPU use more predictable,
although the first pass still scans the captured ranges in full.

| Key in early or Log search | Action |
| --- | --- |
| Enter / Next / Previous | Move between matches within the same scope |
| F5 | Refresh the scope and keep the query |
| F6 | Toggle fixed and expanding scope |
| F7 | Toggle case sensitivity |
| F8 | Cycle through literal, wildcard and regex search |
| F9 | Toggle whole words |
| Esc | Close search and cancel its background work |

Changing the query or options captures the current ranges. Expanding
search follows subsequent growth and reuses valid results from the prefix.
Counting starts after a short typing pause. Obsolete jobs stop. Invalid
patterns, read failures and budget overruns produce explicit search errors.

In `Найдено: N+ · частично · фикс.`, `+` means counting is in progress,
`частично` means partial coverage and `фикс.` or `расшир.` indicates fixed
or expanding scope. A fixed early search stays partial even after the
file is ready. Press F5 or change the query to refresh it.

Once the status starts with `Файл готов · только чтение · …`, the open
has finished. The search keeps its own read-only view and scope. Partial
coverage now refers to the search. Close search to edit the prepared file.

## Resource settings

Choose **Settings → Resource mode** to control how much text TUInk keeps.

| Mode | Target decoded page cache | Ordinary text kept in full |
| --- | ---: | ---: |
| Save memory | 32 MiB | Up to 4 MiB |
| Auto (default) | 64 MiB | Up to 8 MiB |
| Save time | 128 MiB | Up to 8 MiB |

These figures cover retained data. The cache also has a heap-based limit
of 1/16, 1/8 or 1/4 respectively. The longest lines determine the minimum
working set. TUInk rejects excessive demands during its budget check.
A full search can stream with bounded buffers without filling the page
cache. Other background reads use a separate two-page cache.

Rebuildable cache data is excluded from the immutable content charged
against the external-change history limit. A version entering that history
releases its cache. Undo and Redo keep the text and rebuild pages on demand.

Save time retains decoded pages longer, reducing repeated reads and decoding
on return. The setting also affects sequential buffer sizes. Any speedup
depends on the working set, particularly on the first scan. Files with
a very long first line can still qualify for full storage under a separate
rule outside the normal thresholds.

[Performance measurements](../verification/performance/README.md) cover
worker and buffer limits, background search, external SHA checks and
single-CPU comparisons. Limits apply per operation and source. They set
no process-wide ceiling on MiB/s, IOPS or RSS.

The setting affects future opens and explicit reopens with an encoding.
Existing tabs stay open and independent. TUInk keeps them active. In
settings format 2, `ui.resourceMode` accepts `auto`, `memory` or `time`.
Omitting it selects `auto`. The strict reader rejects unknown values.

See the [loading plan](file-loading-and-resource-optimization-plan.md)
for early editing and CPU work, the [Log and search plan](log-and-search-improvement-plan.md)
for progressive loading and scope comparisons, and the
[measurement guide](../verification/performance/README.md) for memory,
disk and CPU costs during opening, long-line navigation, cancellation and
recovery after Undo or exit.

For growing files, [Log mode](log-mode-en.md) refreshes a bounded live
tail while preparing history in parallel. The tab stays read-only until
you turn Log off.
