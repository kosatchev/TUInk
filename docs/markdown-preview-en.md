# Markdown Preview

[Русский](markdown-preview.md)

TUInk renders formatted text, tables, Mermaid diagrams and two-dimensional
TeX formulas with terminal characters. Use a font that covers the Unicode
symbols you need. Rendering requires no images, browser, Kitty or SIXEL.

Press `Ctrl+P` or choose **View → Markdown → Preview**. The reverse action
is **View → Markdown → Source**. Each `Ctrl+P` maps the caret between views.
An exact mapping takes you to the matching character. Other elements lead
to the start of their source fragment. An empty or unfinished preview
leaves the Source caret where it was. A standalone snapshot with no live
editor reads its source file from disk.

Preview is available from Source for `.md`, `.markdown`, `.mdown`, `.mkd`
and `.mkdn` files, regardless of case. The filename determines availability.
Save a new draft with a Markdown extension first.

Try the [demo document](../apps/tuink/samples/demo_markdown_preview.md).
The [complex Mermaid examples](../apps/tuink/samples/demo_mermaid_complex.md)
cover branches, crossings, orientations and sequence diagrams. The first
18 use supported syntax. The last two show how TUInk handles a cycle and
a subgraph it cannot draw. From the repository root, run

```bash
tuink apps/tuink/samples/demo_markdown_preview.md
```

Extracted archives include these documents in `samples/`.

## Choose the opening view

Two options under **Settings → Markdown** apply to future opens, including
files supplied on the command line.

| Open both tabs | Open in Preview | Result |
| --- | --- | --- |
| Off | Off | Source only |
| On | Off | Adjacent tabs with Source selected |
| Off | On | Preview alone. Ctrl+P reads the file and opens Source on the left |
| On | On | Adjacent tabs with Preview selected |

Both options default to off and leave open documents and recovered edits
intact. In a pair Source is on the left, Preview immediately on its right.
The selected tab fills the document area. Normally `Ctrl+P` creates or
selects the other tab. **Replace tab on Ctrl+P** switches the current tab
in place and keeps edits, Undo and each view's position. [Notes](notes-en.md)
has independent options under **Notes → Markdown opening**.

In Markdown Source, `Ctrl+P: Preview` follows the tab count even for
`Tab 1/1`. Both views put the position, tabs and switch hint on the left
of the bottom status line, with mode and metadata on the right. Preview
also shows live or snapshot state, update progress, encoding, BOM and
search results. `Preview (live/snapshot)` already indicates read-only
content. Narrow layouts shorten or hide fields, giving the tab count,
Ctrl+P and mode priority over position and search.

There is no permanent header. Ctrl+F opens a Find panel below the document
and Esc gives that space back. The panel and status fit the Preview width.
Find shares Source's styling, case, whole word, Strict/Wildcard/Regex,
Next and Prev controls. It omits replacement, editing and All tabs.

## Linked tabs and snapshots

A document has one linked Source/Preview pair. Opening other documents
preserves the pair's order and adjacency. Normal tab navigation reaches
both tabs. Repeated Ctrl+P selects the existing counterpart.

Live Preview follows the current buffer, including unsaved edits. Each view
has its own selection, search and screen position. Typing, pasting, cutting,
replacing or using Undo/Redo in live Preview leaves Source unchanged.
Choose Source to edit.

`Ctrl+W` closes the selected view. While another remains open, the live
document keeps its edits and undo history. After closing Source, press
Ctrl+P in the remaining live Preview to edit again. The Save / Discard /
Cancel question appears when closing the last view with unsaved edits.

A standalone Preview without an editor retains raw Markdown and file format.
Undoing an accepted external update can leave this frozen snapshot modified.
The change indicator, close prompt and recovery include that text. Recovery
retains the text, format and accepted disk baseline. Layout and session
history are lost.

By default **Settings → Documents → Auto reload unmodified files** updates
an active clean Source or frozen Preview after an external change.
With local edits, a yellow notice points to **File → Update from disk**
(F1 then U) or **File → Save** (Ctrl+S). Overwriting the external version
requires confirmation. Cancelling leaves the notice until a successful
save or reload. Update accepts text and format as one undoable change.
Live Preview shares the Source decision. A frozen snapshot keeps its own
history without a hidden editor. Undo preserves the accepted disk baseline.
Disable auto reload for manual updates.

Save and Save As from live Preview write the shared buffer even with
Source closed or the layout still updating. A standalone snapshot saves
raw Markdown, including TeX, Mermaid, code fences, tabs, trailing spaces,
encoding, BOM, individual line endings and the final newline state.
Normal version checks and overwrite confirmation apply. Only a successful
Save As changes the name and path. Closing and quitting wait for a write
in progress. An uncertain outcome keeps the snapshot open for inspection.

For [Log mode](log-mode-en.md), open Preview first. It shows the last
fully prepared version. Ctrl+P switches between the existing tabs, keeping
their positions. Closing Source or saving from Preview checks the latest
text in the background. Pressing a key during verification cancels the
action. The Log guide covers incomplete files and recovery.

If Save As changes the extension to another file type, an existing Preview
stays available through tab navigation. Ctrl+P from Preview still returns
to Source. Save with a Markdown extension to use Preview from Source again.

If the original resource is unavailable, Save reports an error and keeps
the snapshot accessible. Save As allows a new destination. Cancelling
keeps the snapshot and original resource. Ctrl+P from a standalone snapshot
rereads the file without restoring a retired editor or its history.
A frozen Preview with unsaved text or external Undo/Redo history stays in
a separate tab. A new Source leaves that snapshot and its history intact.
Repeating the command selects an existing Source with its current buffer.
A read failure leaves Preview open.

Parsing and layout run in the background. The status shows `updating…`
while work is pending. Copy and navigation use the current accepted result.
A hidden Preview cancels its request and releases the heavy layout, keeping
source and navigation state. Returning restores the position in the new
layout and the selection for a compatible source version. Parse, open and
save results must match the tab, link generation and source. A late task
cannot change another tab or reopen a closed editor.

## Controls

Arrows move the visible caret through layout rows, including rows inside
formulas and diagrams. The status shows its position. Wheel and keyboard
scrolling keep the caret and viewport together, so arrows continue from
the visible area. Semantic selection still copies each diagram or formula
as one unit.

| Action | Key or mouse |
| --- | --- |
| Switch view and map the caret | `Ctrl+P` or **View → Markdown → Preview / Source** |
| Navigate | Arrows, Page Up / Down, Home / End, document start / end |
| Select | Shift+arrows, click, Shift+click or drag |
| Select all | `Ctrl+A` |
| Copy | `Ctrl+C` |
| Scroll | Wheel over Preview, horizontal wheel for wide content |
| Scrollbars | Click the track or drag either thumb as in Source |
| Keyboard scrolling | Alt+arrows, PgUp / PgDn with one line of overlap |
| Find in Preview | `Ctrl+F` with normal field editing, selection and clipboard |
| Next match | Enter while searching |
| Previous match | `Ctrl+G` while searching |
| Leave Find or cancel a dialog | Esc keeps Preview selected |
| Next / previous tab, including both views | `Ctrl+Tab` / `Ctrl+Shift+Tab` or `Ctrl+PgDn` / `Ctrl+PgUp` |
| Close the selected view | `Ctrl+W` |
| Save raw Markdown / Save As | `Ctrl+S` / `Ctrl+Shift+S` (also `Ctrl+K`) |

Modified shortcuts depend on distinct sequences from the terminal.
The menu commands remain available.

### Copy and navigate

By default, copy takes the content without table frames or decorations.
With no selection, Ctrl+C copies the entire preview. Formulas and diagrams
use editable TeX and Mermaid source.

**Settings → Markdown → Copy as displayed** keeps visible symbols in formulas,
diagrams, tables and quotes. This preference defaults to off and persists.
It applies to Ctrl+C and optional right-click copy. Off-screen selections
are included. Hard breaks, code and alignment spaces survive, while soft
paragraph wraps disappear. Control characters and unsupported graphemes
use their screen replacements. The clipboard excludes terminal commands
and UI elements.

**Edit → Copy special** offers two fixed formats.

- **Block source** copies the current block. For code, TeX and Mermaid
  it copies the body without fences or math delimiters.
- **Table as TSV** copies the current table with tabs between cells and
  no drawn borders.

Under **View → Markdown**, **Follow internal link** jumps to the heading
targeted by the current fragment. **Next heading** and **Previous heading**
move between headings. Enter advances active Find and otherwise stays in
Preview. Switching to Source takes a separate command.

### Find in Preview

Search uses the shared engine on semantic text, with formulas and diagrams
represented by source. Matching ignores case by default. A new pair inherits
Source's case and matching mode. Each tab then keeps independent settings
and queries. Preview search is local and never inherits All tabs.

Enter or another Ctrl+F moves forward from the field or content. Ctrl+G
moves back. With an empty query, Ctrl+F from content focuses the field.
Tab, Shift+Tab or a mouse click selects the input target for copy, selection
and paste. The visible portion of a long query survives focus changes.

A query accepts 4,096 UTF-16 code units and up to 10,000 nonoverlapping
matches. Wildcards stay within logical lines. Nonlinear work shares the
interactive budget. On failure, the document and query stay intact.
The notice and status explain the failure. Use Source for replacement.

## Navigate to search results

Files and Notes use the same opening mechanism with independent initial
view and tab preferences. Unsaved live text takes precedence. Preview-only
opening of a closed file needs no hidden editor. An unrelated frozen
snapshot cannot replace the verified result version.

Once the correct version and layout are available, the Markdown source map
translates the raw match. Exact ranges use the shared `SEARCH_*` highlights.
Zero-width hits get a marker. Hidden syntax or an approximate map gets a
related position and a message pointing to the exact match in Source.
TUInk avoids selecting similar-looking text. A note's TITLE hit appears in
the results and opens the start of the body with an explanation. The YAML
title or filename may be absent from the rendered body.

This target stays separate from a manual selection and local Ctrl+F.
Ctrl+P keeps it across views until navigation, Find or an edit replaces it.
Resizing or reflow reuses the semantic range of the same version without
another search or disk read. Late open or layout results cannot reclaim
focus or move the range after a different user action, binding or revision.

## Text and tables

Preview supports headings, paragraphs, emphasis, nested lists, read-only
checkboxes, quotes, separators, styled links, inline code and code blocks.
Images show their caption and address. Raw HTML stays visible as text.

GFM tables have frames, aligned columns and wrapping inside cells.
Widths use Unicode terminal cells. If the narrowest table exceeds the
window width, scroll horizontally to see its structure. Inline formulas
can increase cell height.

Code blocks and preformatted ASCII or Unicode diagrams keep whitespace
and line breaks. They scroll horizontally without wrapping. A dark gray
background spans the full text width of code blocks, including short and
empty lines. There is no extra padding. Spaces and tabs retain their
positions. Plain code uses a light base color. Tokens keep their colors.
Monochrome output uses normal terminal styling.

Quotes have a colored vertical bar on the left, with one bar per nested
level. Text keeps normal brightness and Markdown styling. Default semantic
copy omits the decorative bars.

Code blocks use the Source palette and highlighters, including `java`,
`python`, `js`, `bash` and supported aliases. Strings and comments can
continue across lines within a block. Each new block starts fresh.
Unknown and missing language tags use the same general rules as Source.
Gaps between tokens, unstyled lines and text beyond the highlighting
budget keep the light base color. Inline code stays orange.

**Settings → Markdown → Code syntax highlighting** controls language
highlighting inside Markdown **Source** code blocks. It defaults to off,
leaving them uniformly orange. Headings, lists and other syntax keep their
normal styling. The global syntax switch still applies to Source. This
setting persists between sessions. Preview uses its own prepared colors.

A worker prepares highlights with layout and reuses them while scrolling.
Time and colored spans are bounded. When the budget runs out the rest
keeps ordinary styling. Search, selection and copy still use semantic text.

## Mermaid

A fenced block tagged `mermaid` renders as a character diagram.

```mermaid
flowchart LR
    A["Open Markdown"] --> B{"Mode"}
    B -->|"Source"| C["Editor"]
    B -->|"Preview"| D["Renderer"]
    C --> E["Save"]
    D --> E
```

The supported flowchart subset includes the following elements.

- `flowchart` or `graph` with directions `LR`, `RL`, `TD`, `TB` and `BT`.
- Acyclic links, chains, branches and joins.
- Nodes `A["text"]`, `A("text")` and `A{"decision"}`. Decisions use a diamond.
- Directed `-->` and dotted `-.->` edges with `|text|` or `-- text -->` labels.
- Identifiers made from letters, digits and `_`, Unicode labels, separate
  node declarations and `%%` comments.

Each edge has its own port and arrowhead. Labels sit beside the lines.
At `╪` two independent edges cross and continue straight through.

Sequence diagrams support `sequenceDiagram`, `participant` and `actor`,
aliases with `as`, messages `->>` / `->`, dashed replies `-->>` / `-->`,
labels and self-messages.

```mermaid
sequenceDiagram
    participant U as User
    participant E as Editor
    U->>E: Open document
    E-->>U: Show preview
```

Participants have lifelines. Messages retain order and direction. Headers
of different heights align with their lifelines. Wide diagrams keep all
connections when you scroll horizontally.

Cycles in flowcharts, subgraphs, classes, styles, interactive directives,
other Mermaid types and arbitrary HTML in labels are outside this subset.
Labels accept `<br>` and `<br/>`. For unsupported syntax TUInk shows
`[Mermaid: …]` beside the source, up to 65,536 UTF-16 code units and
1,024 lines followed by `…` if truncated.

## Math

Use `$...$` for inline math, `$$...$$` for display math or a fenced block
tagged `math`.

```math
\int_0^{\infty} e^{-x^2}\,dx = \frac{\sqrt{\pi}}{2}
```

Layout uses baselines. Numerators sit over denominators, scripts stay
near their bases, and limits attach to operators. Nested structures retain
their form. Rendering leaves expressions unevaluated.

Supported notation includes the following.

- Groups `{...}`, powers `^` and subscripts `_`, including `2^{3^2}` and `x_i^{a+b}`.
- `\frac`, `\dfrac`, `\tfrac`, `\cfrac`, nested and continued fractions.
- `\sqrt` and indexed roots such as `\sqrt[n]{...}`.
- `\int`, `\iint`, `\iiint`, `\oint`, `\sum`, `\prod`, `\bigcup`, `\bigcap`
  and limits `\lim`, `\limsup`, `\liminf` with `_` / `^`.
- Greek letters, `\partial`, `\nabla`, `\infty`, relations, arrows and common symbols.
- Function names such as `\sin`, `\cos`, `\log`, `\ln` and `\exp`.
- Paired delimiters, `\left...\right`, `\text` / `\operatorname` and spacing
  with `\,`, `\quad` and `\qquad`.
- `matrix`, `bmatrix`, `pmatrix`, `Bmatrix`, `vmatrix` and `Vmatrix` environments.
  Separate columns with `&` and rows with `\\`.

`\mathrm`, `\mathbf`, `\mathit` and `\mathsf` retain their contents without
distinguishing typefaces. Full TeX, custom macros and arbitrary environments
are unsupported. Unknown commands and errors leave the source available.

Ordinary inline code and code fences stay literal. The escaped `\$`
represents a dollar sign. `Price $5 and $10` stays text, while `$5+2$`
is a formula.

## Limits

Besides the individual limits below, the window has a shared budget for
snapshots, models and results. Shared immutable text blocks can be counted
without copying them. An editable document may exceed the Preview budget.
Preview explains the failure and keeps Source and previously accepted
snapshots available.

| Area | Default limit |
| --- | --- |
| Markdown input | 2,097,152 UTF-16 code units |
| Markdown model | 100,000 nodes, depth 96, 20,000 table cells |
| Overall layout | 20,000 rows, 4,096 terminal cells per row |
| Table | 64 columns |
| One formula | 32,768 UTF-16 code units, depth 48, 8,192 nodes |
| Matrix | 32 rows and 32 columns |
| Formula layout | 4,096 × 512 cells, 2,000,000 cells across generated boxes |
| One Mermaid block | 65,536 UTF-16 code units, 128 nodes or participants, 256 edges or messages |
| Mermaid label | 1,024 UTF-16 code units |
| Mermaid layout | 1,024 × 8,192 cells and 1,048,576 cells in total |
| Mermaid routing | 8,388,608 routing steps |

Each stage has its own bounds. Some combinations may still exceed remaining
memory. Wide blocks scroll within budget. A renderer failure keeps its
source accessible. Exceeding the total budget can cancel the entire preview.

## Modules and future platforms

Portable models and parsers are separate from terminal geometry. See the
[architecture](00-architecture.md), [Markdown Preview decision](adr/0006-markdown-preview.md)
and [paired tabs decision](adr/0007-paired-markdown-presentations.md) for
ownership of pairs and frozen snapshots. GUI and Android require dedicated
frontends and platform tests.
