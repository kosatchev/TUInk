# Tool palettes

[Русский](tool-palettes-ru.md)

An explicitly opened working folder adds **Files** and **File Search** to the left dock.
Files is initially expanded and File Search collapsed. Ctrl+E expands Files
and focuses its tree; Ctrl+Shift+F expands File Search and focuses its query.
Ctrl+B hides or restores the whole dock. Esc returns focus to the document;
in an open palette menu the first Esc closes the menu.
Without a working folder, Files and File Search are absent. Ctrl+E or
Ctrl+Shift+F first opens the folder chooser, then focuses the requested palette.
An ordinary standalone file therefore has no empty dock.

A configured [Notes vault](notes-en.md) adds **Notes** and **Note Search**. A Git
repository adds **Git Changes** and **Git Branches & Tags**. **History** is
available when the active saved file has its own repository, or when optional
**Settings → Documents → Local history (session)** has snapshots for the active document.
The latter also applies to untitled documents and files outside Git; it does
not enable the Git menu. Local snapshots are session-only and off by default.
Their dotted stem represents save order; `↰ L…` marks known provenance from an
earlier checkpoint after Undo and a new edit. Missing predecessors are explicit
and cannot be opened as empty-file comparisons. Local and Git versions share
the same Compare modes, A/B selection and Diff viewer.
History's **View** dropdown selects Current branch (default), All local branches,
or Latest per branch. All and Latest use only local heads; remote-tracking refs
and tags are excluded. Latest labels shared commits with all relevant branches
and reports branches without file history. Its separate **Compare** dropdown
selects Diff to current or Diff to previous. The latter follows the real previous
version, including one omitted from Latest. Local snapshots remain visible in
every mode. Ref changes invalidate pending pages and comparisons until refresh.
Both controls use TUIFrame DropDown, including popup cancellation and Tab access.

Git Changes shows saved status groups; Files is the only filesystem browser, with
Git colors and badges. Git → Open repository in Files opens the repository root
there on explicit request. Branches/tags has its own commit tree. All applicable palettes coexist. Git and Notes use the opened
folder, including ancestor repositories and the nearest configured ancestor
vault. Without a working folder they use the active saved document's directory.
Switching to an external document keeps a working folder's Git and Notes;
History follows the active file independently, including another repository.
Background discovery changes availability without revealing a hidden dock or
stealing document focus. Ctrl+B remains effective across context changes;
closing a folder hides the dock. Explicit tool commands reveal their palette
without maximizing it. Git Changes is initially expanded; branches, History
and Note Search are initially collapsed. Notes overview uses the vault's
automatic preference until the user explicitly expands or collapses it.
Notes → Focus notes overview / Find in notes focuses Notes / Note Search.
Ctrl+N creates a note when a Notes palette or a note document has focus.

Each palette retains its own query, selection, scroll, expansion, height and
hints in the window. Dock width is shared. Order, heights, expansion, hints and
maximization are saved for all seven palettes, including temporarily unavailable
ones. An unavailable saved maximum does not hide applicable palettes.
Note Search and File Search share form rendering and input handling but keep
independent state.
Note Search uses title/body sources and multi-select Scope instead of file Filters.

## Layout modes

**View → Palette layout** offers three mutually exclusive choices, saved on exit:

- **Single** displays one expanded palette. Expanding a different header or
  using a tool command switches the body to that palette; other headers remain
  available. Collapsing the selected palette can leave every body closed.
- **Equal** divides the available body area equally among expanded palettes,
  with at most one row of rounding difference. Height dividers and Taller/Shorter
  are inactive in this mode.
- **Custom** retains the proportions chosen by dragging height dividers or
  using Taller/Shorter. It is the default.

Single and Equal retain the custom proportions. Single also retains the
multiple-palette expansion choices for returning to Equal or Custom. Queries,
results and selections survive switching modes. The last Single palette is
saved independently of keyboard focus; unavailable palettes use the usual
context fallback. Choosing a layout restores a maximized palette to the dock.
Dock width, palette order and hints remain independent of the layout mode.

Custom heights are relative weights, equivalent to percentages. A divider drag
updates the visible proportions while retaining other palettes' allocations;
after adjustment the stored weights sum to 10000. Resizing the terminal scales
those proportions. Collapsed or unavailable palettes retain their shares.
Equal needs enough room for every open palette's controls; on a short terminal
the active body receives the space and the other headers remain accessible.

Click the header title or its arrow once to collapse or expand the palette. A collapsed
palette occupies one header row. Collapsing retains its contents, selection,
scroll position and query. Each available search continues collecting bounded results;
its collapsed header shows progress, completion, stale, stopped, limited or error
state. Changing directory revokes obsolete work while retaining independent presentation
state. Stop in a search palette is its explicit cancellation action.

Drag the vertical boundary beside the editor to resize the dock. When both
palette bodies fit, drag their horizontal divider to resize their heights.
Minimum heights keep the controls usable. To move a palette above or below its
neighbour, press its title, hold the pointer in that exact terminal cell for
500 ms, then move. An insertion line appears; releasing commits the new order.
Moving before the 500 ms interval cancels reordering until release. Returning
to the press cell and waiting longer cannot re-arm that press; start a new one.
Holding without movement does not start a drag. Files/Search, Notes/Search and
tab titles use this same rule. Splitters and ordinary selection move immediately.
The TUIFrame components expose a per-instance `reorderable` property, enabled by
default. A component created with `false` rejects pointer and menu/keyboard
reordering while retaining its clicks, expansion, menus and resizing. There are
no global Reorder palettes or Reorder tabs settings in TUInk.
Release outside the dock to cancel a move. Hiding the dock, opening a modal or
resizing the terminal cancels a captured gesture.

Scrollbar thumb drags in every palette, including History and Git Branches &
Tags, keep receiving pointer movement and release outside the palette. Escape,
a new press, hiding/collapsing the palette and resizing end the captured gesture
before its controls are removed.

Files, Notes and their Search text, labels and counters share a fixed
light-gray-on-black body. Headers use the theme's accent, with a separate focused
style, as provided by TUIFrame. Search status and help rows use semantic notice
colors. Both palettes have contextual help, enabled by default. The selected
list row uses white on the Cyan/Blue accent while the list itself has focus, or
black on white in Monochrome and without color. Without list focus, it uses black
on light gray (`#BCBCBC`), including focus on a palette header or input field.
Disclosure arrows and labels share the row's colors. Lists hide the terminal
cursor so it cannot invert an individual arrow or filename cell. Gray on gray
is reserved for disabled rows. Selected folders and search groups use the row's
own emphasis; inactive black text stays non-bold so terminals do not brighten it
to gray. Without terminal color, the focused row is also underlined to distinguish
it from inactive selection. Input fields follow the [shared controls rule](controls.md).

Opening a menu or dialog removes palette focus while preserving the ordinary
colors of its contents and the search target to restore on return. The overlay
owns input; it does not make the whole Search palette visually disabled.

The **⋮** button, or a right click on a header, opens its operations menu from
the dots, preferably inside its palette body without covering the header. When
space is insufficient it may extend into the workspace, staying within the
terminal; short menus retain keyboard and wheel access to every operation.
The menu offers:
Collapse/Expand, Maximize/Restore size, Move up/down, Taller/Shorter,
Wider/Narrower and finally Hide hints/Show hints. End selects the hint toggle,
including in shortened menus. Maximizing gives one palette the whole dock; restoring recovers
the preceding order, expansion and relative heights. Ctrl+E or Ctrl+Shift+F can
reveal the other palette from this mode. Hints can be switched independently
for Files and Search; hiding them gives their row back to the tree or results.
On very short palettes, help is temporarily omitted to keep content usable.
Search progress, results summaries and errors remain visible with help hidden.

## Keyboard access

Tab and Shift+Tab move between headers and palette contents. From the tree,
Tab reaches the next header and Shift+Tab its own header. Shift+Tab from the
Search query reaches its header.

| Keys with a header focused | Action |
| --- | --- |
| Up / Down | Select the previous or next header |
| Enter | Expand or collapse |
| Left / Right | Collapse, expand or enter the body |
| Space | Open the operations menu. Use the arrows to choose, Enter to activate or Esc to close |
| Alt+Up / Down | Move the palette when reordering is enabled |
| Ctrl+Up / Down | Make the palette shorter or taller |
| Ctrl+Left / Right | Make the dock narrower or wider |

These keys are scoped to headers. The document, file tree and query retain their
ordinary editing and navigation keys when their contents have focus.

## Small terminals and persistence

When the dock's minimum width and the editor's 24-column minimum cannot fit,
the dock is temporarily hidden. When expanded palette bodies cannot fit in the
available height, the active palette receives the body area; other headers stay
available. A header marked **compact** indicates this temporary compression.
Very short allocations show the active header. Growing the terminal restores
the preferred layout without changing saved expansion and size preferences.

Normal application exit saves the layout through the existing guarded settings
writer. Folder roots, search queries and results remain session state. Palette
settings are optional fields of the current settings format:

| Property | Default | Accepted value |
|---|---|---|
| `palettes.width` | `30` | Canonical integer 16–10000 |
| `palettes.layout` | `custom` | `single`, `equal`, `custom` |
| `palettes.singlePalette` | `files` | One ID from `palettes.order`; the retained Single selection |
| `palettes.filesHeight` | `6` | Relative body height, canonical integer 1–10000 |
| `palettes.searchHeight` | `18` | Relative body height, canonical integer 1–10000 |
| `palettes.filesExpanded` | `true` | `true` or `false` |
| `palettes.searchExpanded` | `false` | `true` or `false` |
| `palettes.searchFirst` | `false` | `true` or `false` |
| `palettes.order` | See below | Every palette ID exactly once, comma-separated |
| `palettes.maximized` | `none` | `none`, `files`, `search`, `notes`, `note_search`, `git`, `git_branches`, `history`; temporarily overrides saved expansion |
| `palettes.filesHints` | `true` | `true` or `false`; contextual Files help |
| `palettes.searchHints` | `true` | `true` or `false`; contextual Search help |
| `palettes.visible` | `false` | `true` or `false`; explicitly opening a folder reveals the dock |

The default order is `files,file_search,notes,note_search,git,git_branches,history`.
If order is absent, `searchFirst=true` swaps its first two entries. When both
fields are present their Files/File Search order must agree.

Contextual palettes have optional `Height`, `Expanded` and `Hints` fields after
their `palettes.` prefix:

| Prefix | Height | Expanded | Hints |
|---|---|---|---|
| `notes` | `6` | Vault automatic preference until explicitly set | `true` |
| `noteSearch` | `18` | `false` | `true` |
| `gitChanges` | `14` | `true` | `true` |
| `gitBranches` | `14` | `false` | `true` |
| `history` | `14` | `false` | `true` |

For example, `palettes.gitBranchesHeight=14`. Heights use canonical integers
1–10000; expansions and hints use `true` or `false`. The writer omits
`palettes.notesExpanded` until the user chooses its expansion explicitly.

Missing optional fields use their defaults. Invalid values and unknown keys
follow the ordinary unsupported-settings flow, preserving the original file.
Settings conflicts and temporary-preference sessions retain the existing rules.

## Shared controls

`ToolPalette` and `PaletteDock` live in TUIFrame's widget module. The former
owns header/menu interaction and typed reorder gestures; the latter calculates
geometry from application-owned preferences. Neither has filesystem or editor
dependencies. TUInk owns Files/Search state, focus, settings and worker lifetimes.
The operations menu uses the containing palette's popup roles; dropdowns invert
their immediate container. See [shared controls](controls.md).

Git tree sorting uses the shared dropdown (`Topological` or `Chronological`).
Tab moves through its order control, filter and tree; Shift+Tab reverses the
order. Enter or Down opens the dropdown, arrows choose, Enter applies and
Escape closes it. Popups stay within the dock, including a small palette body.
[Log](log-mode-en.md) and [early file views](large-file-opening-en.md)
use the shared scrollbar behavior.
Thumb presses preserve the grab position, track presses page without capture,
and dragging continues outside the viewport until release or cancellation.
Preview retains its shaded unavailable range, which does not seek into missing
text. The application supplies that range geometry to the shared scrollbar.

Git Branches & Tags uses standard tree disclosure and arrow navigation. Right
expands a source or enters its first selectable child; Left selects the parent
or collapses an expanded node. Commit metadata belongs to its commit for mouse
selection and is skipped by the keyboard. Separator and status rows do not
activate anything. The graph keeps its left-growing alignment independently of
hierarchy depth; each source still owns its own history bookmark.

Scrolling History with its thumb or mouse wheel preserves the selected commit
without pulling it back into view. Keyboard selection navigation makes the new
selection visible again, matching the shared list and tree controls.
