# Log mode

[Русский](log-mode.md)

Choose **View → Log mode** to follow a growing local file in the current tab.
The view starts at the end. New lines arrive independently of history
preparation. You can read and search more of the history as it becomes
available. Small and large logs share the same controls. Each tab keeps its
own state and a Log tab stays read-only until you explicitly turn Log off.

To read a file over 10 GiB, set **Settings → Log mode options → Auto above**
before opening it. Try `Ctrl+L`, `50%`, Enter to jump halfway through it.
Use `Ctrl+T` to search forward or `Ctrl+End` to follow the tail again.

## Open files and manage paths

Open another file with Ctrl+O or Files. Its preview and history belong to a
separate tab. The original log keeps its window, search and follow state
even above the editing limit.

Opening the same file again returns to the existing tab at the current
position. After rotation the tab keeps following the original path.
Save As in another tab cannot take it over. If that path now points to a file
being edited in another tab, close the other tab before disabling Log.
This also applies to hard links even when rotation leaves the text unchanged.

Rename or move the file in TUInk's explorer and following resumes at the
end of the new path. This includes moving its directory, Undo and Redo.
Before deleting or trashing files TUInk reads a complete version of every
affected open log. On success it stops following and retains a draft for
Save As. The draft excludes later appends. If the read fails, deletion
stops before any file is removed. To delete a log without a draft, close
its tab first.

See [Opening large files](large-file-opening-en.md) for shared behavior,
the [Log and search plan](log-and-search-improvement-plan.md) for scope
comparisons and the [measurement guide](../verification/performance/README.md)
for memory, CPU and disk checks, including navigation on 8 MiB lines.

## Enable and configure Log

To switch an open file, save or undo changes first, then choose
**View → Log mode**. TUInk keeps unsaved changes safe and requires a named
local file. The switch affects this tab alone and leaves automatic opening
preferences unchanged.

**Settings → Log mode options** offers two controls.

| Setting | Values | Default |
| --- | --- | --- |
| Auto above | Disabled, 100, 250, 500, 1000 MiB | Disabled |
| Refresh | 100, 250, 500, 1000, 2000 ms | 250 ms |

Automatic mode applies to future opens **strictly above** the threshold.
Exactly 100 MiB does not exceed 100 MiB. Changing this setting leaves
open tabs intact. Refresh controls how often TUInk checks the tail. A
slow disk or busy CPU can delay the visible update.

In settings format `2` these properties are optional.

```properties
ui.logAutoThresholdMiB=0
ui.logRefreshIntervalMs=250
```

`0` disables automatic activation. Omitted properties use the defaults
above. Unknown properties, unsupported values and noncanonical numbers
prompt you to correct the settings explicitly. TUInk preserves the original
file until you do.

## Follow, pause and read history

Initially you can read up to 200 lines at the start and a live tail of
up to 2,000 lines. Each fragment is also limited to 2 MiB of input and
1,048,576 UTF-16 code units. Overlapping ranges in small files merge
without duplicate lines. Ordinary opening reverses the counts and starts
at the beginning.

`Лог · слежение` means the view follows new data. Prepared history uses
positive line numbers. A separate tail uses negative numbers relative to
the end of the available window while the full index is unavailable.

Ctrl+Home shows the available beginning before the entire history is ready.
Page Down moves through the beginning, then the end. Page Up reverses that
order. The scrollbar shows both ranges and a gap marked `▒`. Clicking or
dragging in the gap cannot enter unread data. The gap shrinks as indexing
progresses and the thumb follows the lines.

Scrolling, moving the cursor or selecting pauses the display. The displayed
fragment and selection stay put across appends, rotation and encoding
changes. With complete history, Ctrl+A and Ctrl+C copy the whole paused
snapshot within clipboard limits. During partial loading Log continues
to fill gaps within that snapshot.

- Ctrl+Home clears selection and moves to the start even in an unchanged
  file. Shift+Right then selects the first character.
- If the cursor is off screen after scrolling, a new Shift selection starts
  at the beginning of the first visible text line. Existing selections keep
  their anchor.
- Repeated Shift+Up and Shift+Down remember the visual column. The cursor
  stops at the end of a shorter line and returns to the original column
  on the next line long enough.
- Resuming follow or jumping to a result in a different version clears
  the selection.
- If Shift+End leaves no selection, Ctrl+C keeps the old clipboard. A
  selected newline copies even between two empty lines.

While a long line's end loads, TUInk processes Shift movements in order.
Ctrl+C includes earlier movements and ignores later extensions. The worker
reads the snapshot you saw when you pressed Copy. Scrolling, going to the
start, resuming follow with Ctrl+End or leaving a match window lets the
copy finish.

You can switch tabs and press Ctrl+V immediately. Paste waits for the read.
If it fails, TUInk cancels the paste and keeps the previous clipboard.
Another copy or cut takes priority over an unfinished copy.

**Ctrl+Home** pauses at the start of the current history. Press it again
to refresh the snapshot. Log keeps only the latest tail update in the
background and may show `новые данные` (new data). Press **Ctrl+End** to
resume at the latest tail.

History preparation captures a fixed end offset. A yellow notice shows
progress, explains the editing restriction and offers `[Disable log]`.
TUInk copies the original snapshot to disk, then publishes an increasing
prefix as it decodes and indexes it. The first fragments can appear well
before the prefix grows.

Once ready, history catches up automatically. For a compatible file
generation and encoding, TUInk appends new bytes and reindexes the last
old page and the extension. A trailing CR initially counts as a line break
and stays on the last page. If the next append starts with LF, the new
version treats both as one CRLF. Existing snapshots retain their contents
for selection and search.

Each catch-up pass captures an end offset and publishes the next complete
version. Its duration depends on how much has been appended. Tail updates
continue in parallel. When writes outpace preparation, a visible gap remains
between history and the live window. Lines that leave the bounded tail
become accessible through catch-up. Pausing the display lets both jobs run.

## Jump by byte and search the stream

Close ordinary Find with Esc first. These commands work beyond indexed
history, including files over the 10 GiB editing limit.

| Keys | Action |
| --- | --- |
| Ctrl+L, Enter | Jump to a zero-based byte offset or a whole percentage such as `50%` |
| Ctrl+T, Enter | Find the next exact, case-sensitive text |
| Ctrl+T, Enter with the same query | Continue just past the start of the last match |
| Esc | Close the field or cancel the read |
| Up, Down, Page Up, Page Down | Scroll the window and load adjacent text at an edge |
| Ctrl+Home | Go to the beginning |
| Ctrl+End | Close the window and follow the current tail |

Ctrl+L and Ctrl+T pause following only after a successful jump. While you
type or wait, new lines keep arriving. Cancelling or finding no match
preserves following. If already paused, cancellation keeps your position.

After Ctrl+L, a Shift selection starts at the character at the requested
byte even if earlier lines are visible. After Ctrl+T, Ctrl+C copies the
match. Shift+End extends from its start to the end of the line. Adjusting
with Shift or the mouse highlights just the selection. Shrinking it to
zero clears the highlight and Ctrl+C leaves the clipboard intact. Ctrl+T
and Enter still find the next occurrence.

Ctrl+T starts at the beginning, or at the requested byte after Ctrl+L.
Earlier lines visible near EOF are excluded. When scrolling changes the
first visible line, searching starts there. Horizontal scrolling or moving
against a file boundary retains the requested byte and last match position.
Text starts after any BOM. The status shows zero-based file byte offsets
including the BOM. Press Ctrl+Home to restart at the beginning.

Ctrl+T and Ctrl+L accept one line of up to 4,096 UTF-16 code units. Ctrl+V
and terminal paste keep tabs in Ctrl+T and Ctrl+F queries. Pasting a line
break or too much text into Ctrl+T or Ctrl+L raises a warning, preserving
the field and selection. Enter cannot submit the old value while the
warning is visible. Edit the field or paste a shorter value.

Search scans sequentially to the first match or the last complete character
when the scan started. This can take time. Run another search for later
appends.

Ctrl+F keeps its regular options and searches inside the displayed window.
Selection and copying have the same bounds. **All tabs** in another tab
uses the same scope. `partial · window` identifies a limited window. The
label disappears when the window covers all text, including files with a
BOM. After rotation, truncation or a refresh of changed data, a paused
older version shows `partial · old window` even if it once covered the
whole file. Ordinary appends preserve the position in the current version.

The view reads about 64 KiB around a position. Boundaries respect multibyte
characters and CRLF. A long line may appear in part. The gutter shows
absolute line numbers when known. After a jump across unread data, `+1`
means the first line of the window. Reading forward from a known position
adds sparse index entries. Each tab keeps up to 4,096 markers and six
64 KiB blocks in addition to the current window and tail.

Jumps and searches run in a worker on a separate file channel. Rotation or
truncation cancels the old operation. A displayed window remains paused with
its original size and a file-change indicator. The next explicit jump
reads the current generation. Log assumes appends. An in-place change
that leaves the size unchanged can go unnoticed until the next open.

## Find and highlighting

Find covers the available history and tail, excluding the gap. A worker
counts and navigates over the whole captured range even when the display
reads only a prefix. A 64-bit counter tracks matches without keeping a list
of them all in memory. Highlighting has a per-frame budget. The status shows
when it runs out, and the current match has a distinct highlight.

A new query captures a fixed scope by default. As long as the file generation
and decoding stay the same, growing history and tail leave that query's
scope and count intact. This makes CPU use more predictable. Compare costs
over equal ranges. The initial scan still reads the entire captured scope.

| Key in Find | Action |
| --- | --- |
| Enter / Next / Previous | Move between matches within the captured scope |
| F5 | Refresh the scope and keep the query |
| F6 | Toggle fixed and expanding scope |
| F7 | Toggle case sensitivity |
| F8 | Cycle through literal, wildcard and regex search |
| F9 | Toggle whole words |
| Esc | Close search and cancel its jobs |

Changing the text, case, mode or word setting captures a new scope. Counting
waits for a short typing pause. Obsolete jobs stop. Expanding search follows
growth and reuses valid prefix counts. A result stays anchored as its line
moves from the tail into prepared history. If the last line changes under
a match, you can still see the captured snapshot. TUInk avoids highlighting
different text at that position. A new generation or encoding cancels the
old search and discards its targets.

In `Найдено: N+ · частично · фикс.`, `+` indicates counting in progress,
`частично` means partial coverage, and `фикс.` or `расшир.` identifies
fixed or expanding scope. An early fixed query can stay partial after
history finishes or new data arrives. Use F5 or change the query to refresh.
A search failure displays an error separately from a zero count.

Opening Ctrl+F immediately pauses following. The query accepts 4,096 UTF-16
code units after replacing any selection. An overlong or truncated paste
preserves the field and selection. Loading and tail updates continue.
Press Esc, then Ctrl+End to resume following.

After a read failure, a search from another tab removes the log's marker
and excludes stale text from counts and navigation. In **All tabs**,
`partial · log unavailable` means the count covers accessible tabs only.
Search refreshes after a successful read. An explicit Ctrl+L or Ctrl+T window
keeps its searchable text marked `old window`.

A local search in another tab shows `#` on a Log tab only for a match in
a small log already available in full in memory. The marker also works
during a background count in a large document. Updating it when the log
changes avoids disk reads and restarting the count. Select **All tabs** to
check all available ranges.

## Leave Log safely

Choose **View → Log mode** again or click `[Disable log]` in the warning.
TUInk reuses compatible history and extends it as needed, saving another
copy and index of the old prefix. Before enabling editing, TUInk always
checks the full SHA-256 of the physical file up to the captured boundary.
This takes a linear read and CPU time, so leaving a large log can take a
while. Changed history requires a fresh capture and preparation. A failed
check leaves the tab in Log with an error.

Following continues after a failed full check. Markdown Preview, cross-tab
search and draft recovery stop using rejected history. Appends cannot
confirm the middle of the file. Once the file is corrected, press F5
outside Find to reread and verify it in Log, or try disabling Log again.
Rotation starts preparation of the new file automatically.

An explicit Ctrl+L or Ctrl+T window retains its position and searchable
snapshot even after a successful F5. Repeat the jump or search to read
the corrected text. Ctrl+End returns to the current tail.

If capture ends partway through a multibyte character, the view ends at
the last complete character. TUInk cancels requests to leave Log, save
from Preview or close Source with Preview open. When the writer finishes
the character the warning clears and you can retry. A final newline is
optional.

After successfully leaving Log the editor contains text up to the last
capture boundary. Later appends count as ordinary external changes. The
editable document no longer follows the writer.

### Linked Markdown Preview

If a linked Preview was already open when you enabled Log, Ctrl+P and
**View → Markdown** switch between the two tabs, each at its own position.
Replace-in-place preferences have no effect here. Disable Log to create
a new Preview.

The Log tab disables typing, replacement, saving and formatting. Save
and Save As from its linked Preview first stop following and perform
the same text verification. Failure cancels the write. Switching tabs
during verification cannot redirect the save to another tab.

Closing Source while Preview remains open also verifies current text in
the background. If the file disappears, Preview retains a complete snapshot
of the last version read as an unsaved draft detached from the path.
If TUInk detected new data it could not prepare, Source stays open, even
if the file then disappears after a read error. Draft recovery resumes
once the current version has been read and prepared. To close both tabs
without saving the log, close Preview first.

Viewing and copying leave the original file alone. The regular external
change watcher avoids a full reload on every tail poll. Closing a tab
cancels its own background operations and ignores late results.

### Rotation, read failures and retries

Replacement, truncation or changes in sampled parts of history start a
new file generation. Log clears the saved tail and byte navigation cache
before publishing the first new history lines. A paused fragment stays
visible until you navigate or resume following.

Read errors appear in the status. The last good fragment remains distinct
from new data. A failed full preparation leaves history incomplete and
Log active. If the path disappears temporarily, the first successful poll clears
the missing-file warning even when no new lines have arrived. A working tail can show new lines while a failed full check or
conflict with another tab still needs attention.

After a decoding failure, the next poll rereads unconfirmed bytes from
disk. Repeated read errors double the delay up to two seconds. A successful
read or missing path restores the configured Refresh interval. Outside
Find, F5 retries the failed step immediately. The status tells you which
step will run, whether tail reading, history preparation or full verification.
Inside Find, F5 only refreshes the query scope.

Above the 10 GiB editing limit Log continues following. Ctrl+F can search
the initial fragment, prepared portion and live tail. Use Ctrl+L and Ctrl+T
for the rest. The status shows follow or pause and the history limit.
Retries of full preparation and editing are blocked. Replacement or
truncation automatically starts a new attempt for the new generation.
Late results from older attempts are ignored.

## Limits

The default tail holds up to 2,000 lines, 2 MiB of input and 1,048,576
UTF-16 code units. A long first line may lose its beginning in the window.
The status marks partial boundaries. An incomplete multibyte sequence at
the end waits for more bytes. The full document retains its text.

A prepared disk source reads a bounded line prefix and prepares visible
text in a worker. For distant horizontal scrolling without a query, it
scans to the target column in linear time and retains a window around it.
The temporary boundary leaves the line open. Moving the view, including
Home after End, asks obsolete reads to stop.

Literal highlighting reads enough context past the visible text. Masks
without `*` and regexes with provably finite context such as `a.a` or
`[a-z]{1,3}` can also use bounded reads. Masks with `*`, end anchors and
expressions without a proven bound use complete lines. Counting and
navigation keep the full scope even when highlighting reaches its limit.

Without a query, End streams an entire logical line in a worker, keeping
its final fragment and last unfinished grapheme. With a streaming source
memory for this path is bounded. CPU and I/O scale with line length.
Line ends, UTF-16 positions, Unicode graphemes and original tab stops
stay exact. The unfinished grapheme can occupy 65,536 UTF-16 code units
and the final fragment 262,144. Exceeding either limit requires a full
line read. Resizing reuses the saved fragment if it still covers the end.

Distant numeric offsets, active searches, starting a search after End
and sources without streaming support can require the complete line.
The working set then depends on line length and the normal budget check.
Arbitrary regexes can require additional memory. Selection and copying
address the whole captured source, beyond the display fragment. Full
history needs temporary disk space and an initial pass over the snapshot.

Each tab owns its cache. A new snapshot drops obsolete source references,
keeping the current beginning, tail and visible area. Late results cannot
restore discarded sources. Other tabs keep their documents and caches
and remain active.

After leaving Log, the ordinary editor prepares complete pages. Without
wrapping, a worker prepares the layout of long visible lines in bounded
batches. With wrapping it works line by line. The UI uses those metrics.
`Visible lines exceed the page-cache limit` means the visible pages keep
evicting one another. Read-only display savings cannot prevent this limit
in the editor.

Fast catch-up assumes **appends**. TUInk checks file identity and samples
of the previous prefix. A rewrite in the middle outside those samples may
go unnoticed while following. Full verification on exit requires a fresh
capture before editing mixed history. Saving later still checks the base
version.

Tail encoding detection uses a limited sample. Supported encodings are
UTF-8, UTF-16LE/BE with a BOM, and explicitly selected Windows-1251,
CP866 or KOI8-R. Detect can fall back to Windows-1251 for BOM-less UTF-8.
The sample cannot establish the encoding of the whole file. TUInk reconciles
the encoding confirmed by full preparation with the live tail before
joining them. Earlier fragments decoded differently remain separate.
A paused view keeps the earlier snapshot until Ctrl+Home or Ctrl+End.
Automatic Log rejects UTF-32. When in doubt, use **Open with encoding...**.
Full preparation still applies strict input checks.

The bounded tail reduces rereading of new data. Reusing history reduces
copying and indexing. Editing still requires an initial snapshot and
verification. Resource modes budget caches. Total RSS also depends on
each tab's sources and caches. On a small server consider free RAM, CPU
speed and temporary disk space.

## Reproduce the experiment

[log_follow_benchmark.py](../verification/performance/log_follow_benchmark.py)
tests a native binary in an isolated 80×24 terminal. It creates a fresh
ASCII file, appends unique markers and checks visible updates, pause and
resume, history and leaving Log. The default size of 100 MiB plus one byte
exceeds the 100 MiB threshold.

```bash
python3 verification/performance/log_follow_benchmark.py \
  --binary apps/tuink/launcher/build/native/nativeCompile/tuink \
  --output-root build/performance/log-follow/run-100MiB \
  --size-mib 100 --updates 8 --refresh-ms 250 --cpu 0 --timeout 300
```

For the larger case use `--size-mib 1000` and a fresh output directory.
Choose a CPU from the allowed affinity mask. Run experiments one at a time
on a filesystem with enough free space. Latency includes writing a marker,
waiting for the reader and confirming terminal output. The script reads
the whole input for a checksum before launch. The OS may evict it from
cache. Appending skips `fsync`, so the results tell you nothing about
write durability.

The script saves raw samples, process RSS and HWM, terminal snapshots and
SHA digests of the input and expected appended result. A sample counts as
a measurement during preparation only if the two visibly overlap.
