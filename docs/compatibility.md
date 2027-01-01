# TUInk Compatibility Policy

TUInk supports the current release and installation layout. Recovery writers use
formats 8 and 9 for resident and provider-backed text respectively. The bounded
reading exception for older recovery schemas is described below. Other obsolete
contracts are not supported.

This policy governs application storage and installation contracts. It does not
define compatibility for future published Java toolkit APIs, plugin APIs, or an
out-of-process protocol; those receive independent versions and policies before
public alpha.

## API compatibility

All current toolkit, `editor-contract`, and `editor-session` APIs are internal
and incubating. Repository releases do not yet promise source or binary
compatibility for them.

`editor-contract`, `unicode-text`, `core`, `editor-session` and `highlight-regex`
use the Java 17 API and bytecode baseline. Their production runtime dependency
graph excludes terminal libraries, JGit and the Java 25 Linux FFM provider.
The portable `language-structure` adapter supplies bounded semantic validation
using CommonMark 0.24.0 and SnakeYAML Engine 2.10. These are implementation
dependencies in the engine runtime graph; parser AST types stay outside editor
contracts. Semantic admission is scoped to the captured immutable source and
precedes applying a candidate.
The packaged terminal application still requires Java 25. This separation does
not promise Android support: the [external engine probe](../verification/compatibility/android/README.md)
checks JVM execution and D8/R8 processing; ART, Android storage and lifecycle
remain separate gates.

`markdown-preview`, `markdown-commonmark`, `markdown-math` and
`markdown-mermaid` also use Java 17 API/bytecode. Their neutral document,
source-map and provider contracts do not depend on terminal widgets, mutable
editor state, filesystem adapters or an external parser AST. CommonMark 0.24.0
and its three pinned extensions remain implementation dependencies of the
CommonMark adapter. The built-in Math and Mermaid providers have no external
runtime dependencies. `check` compiles and runs an external Markdown consumer
on Java 17; the Android probe's `--markdown` mode supplies the entire portable
runtime graph to D8 and R8. Future Android and desktop frontends can reuse this
semantic layer and provide their own layout and input handling. The terminal
layout remains in `render`, outside the portable Markdown modules.

Markdown preview is transient view state. It renders the current document
snapshot, including unsaved text, and stores no generated glyphs in the source,
history, settings or recovery files. Its accepted syntax and limits are described
in [Markdown preview](markdown-preview.md).

The shared engine has no filesystem dependency. Neutral storage contracts live
in `editor-contract`; public session I/O separates owner capture/approval and
completion from worker reads, inspection and writes. `editor-storage-jvm` owns
paths, byte baselines, permissions and file publication. Its capabilities promise
read, exclusive creation and replacement; advisory checks and atomic rename do
not provide conditional write against arbitrary external writers. Receipts report
the publication method actually used. An uncertain write outcome preserves the
dirty draft and its recovery state rather than advancing the savepoint.

Before any Java or plugin API becomes public, it must have its own version
policy and automated contract checks. Storage schema versions and plugin/API
versions remain independent.

`notes` also publishes Java 17 API/bytecode and depends on the portable
`project-search` API for title/body projection searching. Both remain free of
TUI, JVM filesystem traversal and Java 25 APIs; there is no reverse dependency
from `project-search` to `notes`. SnakeYAML Engine 2.10 is an
implementation dependency; its node types do not appear in the Notes API.
The external `verifyNotesJvm` consumer exercises parsing, preserved metadata
edits, grouping and Unicode search on Java 17. The JVM vault adapter remains
Java 25 and is outside that portable graph.

Notes configuration uses `.tuink/vault.json` with the current `format: 1`
marker and the exact `notesDirectory`, `attachmentsDirectory` and `automatic`
fields. `automatic` supplies the initial Notes overview expansion until an
explicit palette preference is saved; Note Search starts collapsed. Configured
vaults always make their palettes available in the current directory context.
Invalid JSON, unknown fields, duplicate keys, unsupported markers,
unsafe paths and symlink components are rejected. Creating configuration is
exclusive; replacing it requires the captured current version. A rejected
configuration is preserved for manual correction. This format adds no reader
or migration for older Notes layouts. YAML frontmatter belongs to ordinary
document text: unknown YAML fields are retained by supported metadata edits.

## Git operation recovery

Git operation journals are independent of editor snapshot schemas. Independently
prepared mutations write exact format-1 records; protected native checkouts and
worktree directory operations write format 2 with `protocol: native-checkout`.
Neither is an automatic replay/migration format. Native records retain raw
before/expected files, complete index artifacts and canonical blob packs, and
original/result native metadata. An unresolved `tuink/checkout-pending` marker
refuses further application mutations and successful result checks until explicit
manual recovery. Clone/Init retain owned sibling directory artifacts and use
receipts bound to the published state. See [Git publication and recovery](prepared-git-changes.md)
for admission limits, artifact interpretation and marker removal after recovery.

## Default rule

Outside the documented recovery-reading exception, do not add compatibility
machinery for obsolete TUInk versions. In particular, avoid:

- migration classes or migration chains;
- multiple readers for historical formats;
- aliases for removed properties, commands, or paths;
- release-specific conditionals;
- deprecated APIs kept only for old callers;
- silent repair or reinterpretation of incompatible data;
- installer or uninstaller logic for layouts that TUInk no longer owns.

Security invariants are not legacy support. Validation, path containment, ownership markers, permission checks, and safe failure remain mandatory even when old data is rejected.

## What is not legacy compatibility

Platform and environment support should not be removed merely because it introduces alternatives. Examples include:

- terminal capability and ANSI variants;
- POSIX and non-POSIX behavior;
- atomic-move fallback when the filesystem does not support atomic moves;
- glibc and musl native targets;
- portable CPU builds;
- language aliases and documented CLI forms;
- graceful degradation in limited interactive terminals.

These branches support current environments rather than historical TUInk releases.

Terminal key sequences may arrive in separate reads. CSI, SS3 and recognized
terminal-key prefixes retain their decoding state across idle polls until they
complete or are cancelled. A bare legacy Esc waits up to 500 ms on all
transports. `TUIFRAME_ESCAPE_MS` overrides this window
with an integer from 1 through 500. Invalid values use the session default.
Unambiguous complete keys and Alt combinations are delivered immediately.
The first byte of a Kitty sequence, ambiguous OSC and overlapping complete
terminfo keys retain a separate 500 ms window.

## Document opening

Resident decoding accepts files up to 64 MiB; a conservative budget based on
remaining JVM heap can reduce that threshold. The JVM filesystem adapter uses
private immutable disk copies, sparse indices and bounded decoded caches when
the file's byte size exceeds the resident threshold. The editing model accepts
up to 10 GiB of input. Logical line counts and per-line UTF-16 positions remain int-bounded.
Read-only Log navigation and streaming literal search can address larger
local files using 64-bit byte positions. They read a bounded window or scan
to a captured end offset without admitting the file into the editing model.
The volatile line index and cached blocks are local to the reader generation.

The disk-backed representation requires additional temporary disk space and
bounded worker reads; it does not retain the original file as mutable snapshot
backing. Admission does not guarantee that every later operation will fit the
available memory. Project search and Markdown Preview retain their own lower
input and result limits. Reads are bounded independently of the initial size;
a rejected load preserves the existing document, metadata, baseline and history.

Interactive opening reads into an independent immutable result in a worker;
the owner thread attaches the document only after successful completion. Quit
and shutdown revoke that admission and abandon the read without waiting for
the provider; a late result cannot create a tab. A
second open-file identity check uses the file actually read, including when a
symbolic link changes during the operation. File-picker scans share entry and
memory budgets across all expanded directories. A directory exceeding the
remaining budget is rejected as a unit, with a visible incomplete-tree notice.

Ordinary command-line file and profile paths containing `U+FFFD` are rejected
before startup: native argument decoding may already have substituted that
character for undecodable filename bytes. This includes literal `U+FFFD` names.
The file picker and `--file-uri=<uri>` provide exact document identity instead.
The explicit URI must be an absolute ASCII `file:` URI with percent-encoded
filename bytes; its path and authority must round-trip through the native
filesystem without changing their bytes. Ordinary positional paths, including
those after `--`, retain literal path syntax.

File labels use a shared presentation policy. Native byte sequences and Unicode
characters which terminal sanitization would change receive an escaped `file:`
label, including in the picker, tabs and confirmations. A basename label such
as `file:a%FF.txt` is a display identifier, not the absolute URI accepted by
`--file-uri` or Save As. Literal names starting with `file:` are escaped as well,
so the label namespace remains distinct from ordinary filenames. Encoded
basenames must fit completely in destructive confirmations; otherwise the prompt
requires a wider window before accepting the action.

## Document saves

Interactive saves capture immutable text and file state on the owner thread,
perform filesystem work in a background worker, and apply a matching successful
result on the owner thread. A standalone save to the current file lets editing
continue. The saved version forms an Undo boundary. Its receipt updates the
on-disk baseline and the savepoint even if the buffer now has different text or
line endings. Later edits remain unsaved. Save As, format conversion, overwrite
approval and saves for close or quit keep their exclusive edit lock.
Navigation and other tabs remain usable. Only one document file operation is
in flight, with no growing queue of captured drafts.
Path, saved-file baseline and savepoint change only after a successful write.
The Format panel changes output metadata in memory as an undoable edit;
it does not write the file. The separate Save as UTF-8 error flow publishes its
format change only after a successful save. Verification
and staging can be cancelled without waiting for their worker result; a late
result cannot approve or publish a target. Cancellation and the start of external
publication share an atomic decision. If publication has started, quit and
shutdown wait up to five seconds for its real outcome. A timeout stops the
frontend with an explicit unknown-outcome error and attempts final recovery
without changing the savepoint or granting snapshot cleanup permission. The
provider is not interrupted and may still finish updating the target; verify
that file before retrying. This limit covers document I/O, not recovery storage.

An interrupted save or a concurrent parent-directory rename can leave its staged
file behind. The old pathname may no longer reach that file during cleanup.
Staging contains the intended saved text and, after attribute preparation, can
have the destination's permissions. Inspect these files and recovery data before
removing leftovers; their presence does not confirm a successful save.

The footer's RO/RW indicator and confirmation labels use a background access
observation refreshed about once per second. Until an observation is available,
the footer shows `??`; rendering never waits for a filesystem access check.
These hints do not authorize writing. Command-time path and identity advisory
checks can still access the filesystem synchronously.

Save As first inspects the target in the worker, then binds approval to its
resolved address and observed contents. The write rechecks that approval before
staging and publication. A changed target requires a new approval; a queued save
cannot silently follow a retargeted symbolic link.

Existing destinations have no separate overwrite-size limit. Inspection and
verification read in bounded buffers and report progress, checking cancellation
between chunks. Reads are bounded by the observed byte count plus one byte;
subsequent verification rejects size or identity changes before scanning again.
Staging also uses bounded buffers and cancellation checks, including within long
logical lines. Cancelling or requesting exit retains the draft and original file
until publication has begun. Providers that do not expose their preparation
boundary conservatively treat the entire write as publication.

Saving to a new name never overwrites a file created concurrently. Where hard
links are supported, TUInk atomically publishes the complete staged bytes and
permissions. Otherwise it exclusively creates the destination with `CREATE_NEW`
and writes through that open handle. This portable path can leave a partial new
file if writing or closing fails; the error identifies that path, and document
metadata and the saved-file baseline remain unchanged. TUInk does not delete the
destination after such a failure because another writer may have replaced it.
Existing-file replacement retains its atomic-move behavior and baseline checks.
On this portable fallback, publication includes the final copy and cannot promise
a short duration or cancellation. Unsupported publication attempts that definitely
left the destination untouched return to cancellable preparation before retrying;
an uncertain outcome never does.

The saved-file baseline includes the original byte count. A changed count rejects
the save before reading file contents; the digest check reads at most that count
plus one byte, so a file growing during verification cannot extend the read.
Save As uses this loaded identity when classifying existing targets. A retargeted
opening symlink does not make its new physical target an owned document: selecting
that target explicitly requires overwrite confirmation. Exact owned names still
require the baseline check when deleted or retargeted, including a Save As request
that would otherwise use `CREATE_NEW`.

For an owned destination, baseline verification reads the pinned physical target
that will receive the staged file. Checking the requested alias separately
confirms that it still resolves to that target. Repeatedly resolving a changing
alias for both checks cannot transfer ownership to another physical filename.
Changes by a writer that ignores TUInk's locks after the final verification
remain outside this protection.

Before replacing an existing file, TUInk copies its POSIX permissions and
owner/group, user-defined extended attributes, and ACLs available through the
Java filesystem provider to the staged inode. An error reading or applying
these attributes aborts the save before replacement and leaves the document's
saved-file baseline unchanged. Attributes unavailable through these views,
including platform-specific security labels, are outside this guarantee.
On providers exposing `unix:mode`, this includes all rwx permissions and the
`setuid`, `setgid`, and `sticky` bits. They are restored after writing contents
and setting ownership, including on edited files, and verified before commit.
If the filesystem refuses or silently clears a required bit, the original
file and save baseline remain unchanged.
On Linux's default filesystem provider, POSIX access ACLs are read and written
through libc's extended-attribute functions using `system.posix_acl_access`.
The complete ACL, including named entries and the exact mask, replaces any ACL
inherited by the staged file. If the original has no extended access ACL, any
inherited staged ACL is removed. Both the ACL and Unix mode are verified before
commit. Failed calls or a mismatch abort saving and retain the original; no
`acl` package or separate `libacl` library is required. Other providers without
an ACL view do not promise ACL preservation. Atomic replacement deliberately breaks
hard links; other names continue to refer to the old inode.

## Interactive search and bulk comments

Interactive wildcard counting, navigation and replacement each have a work limit
for the chosen search scope. A query exceeding it reports `Search is too complex`
and keeps the entered query available for editing. Incomplete counts are never
shown as zero matches. Shorten the wildcard query or use literal search to
continue. Replace All completes its preparation before changing the document,
including when the work limit is reached while building the result.
Optional tab markers use a separate budget. If their scan exceeds it, the failure
is cached until the query, options or documents change; the current tab's count
and highlights remain available when All tabs is disabled.
An identical single replacement resolves its following match before publishing
the new selection. Exceeding the search budget leaves the previous selection,
cursor, viewport and undo grouping intact.

Find, Replace and Save As fields prepare edits and terminal metrics before
publishing their value. Admission covers normalization, text copies and layout
arrays while the previous field remains reachable. A refused edit retains text,
caret, selection and viewport and produces visible input-rejection feedback.

Line-comment toggling prepares the changed lines, line-ending metadata and undo
entry before publishing the edit. If the available-memory budget cannot admit
the operation, the document and history stay unchanged; select fewer lines.

Logical lines use immutable balanced text blocks. Local edits and snapshots share
unchanged blocks; compatibility APIs requesting a complete String still materialize
one. Rendering and syntax context check their range/work limits before doing so.
Grapheme and terminal indices reuse unchanged ranges after a local edit and do not
retain prior text versions. Initial indexing is linear. Regional-indicator parity
and other boundary dependencies may propagate beyond the edited block. General
word/tab wrapping may also reflow the whole line; fixed-width runs use virtual row
starts. These changes do not promise a bounded latency for every Unicode input.
Typing assists limit lexical prefixes and local indentation heuristics. A Markdown
line beyond 1,048,576 UTF-16 units makes its following block context unknown until
that prefix changes; uncertain list and fence assists are suppressed.

## Storage formats

Persisted files must have an explicit format marker, strict validation, complete current-schema serialization, and safe handling of incompatible content. A format change replaces the current contract; it does not imply a migration path.

### Settings

Settings are stored at `$XDG_CONFIG_HOME/tuink/tuink.properties`. Unset, empty,
relative, or invalid `XDG_CONFIG_HOME` values use `~/.config` as the base.
An absolute value is used as supplied, including spaces and symlink/parent
components. The selected profile is used exclusively; no default-profile reader
or automatic migration is introduced. An otherwise usable absolute
`XDG_CONFIG_HOME` containing `U+FFFD` is rejected before opening the editor:
Java's native environment decoding may have replaced Unix filename bytes, so
using that string could select a different directory. The same check applies to
`user.home` when the default profile is selected, including malformed Unicode
surrogates. A valid explicit `XDG_CONFIG_HOME` does not depend on `user.home`.
Relative or invalid XDG values are unused and keep the ordinary home fallback.
Literal `U+FFFD` directory names are conservatively rejected as indistinguishable
from decoding loss. The diagnostic asks for an unambiguous absolute
`XDG_CONFIG_HOME`; no settings or recovery files are read or written in another
profile. The current marker is:

```properties
format=2
ui.showTabBar=true
ui.showDocumentPath=true
ui.wrapLines=false
ui.wrapWords=false
ui.readingMode=false
ui.confirmOnClose=true
ui.mouseMode=true
# Optional; omission means true.
ui.autoReloadUnmodifiedFiles=true
# Optional; omission means true.
ui.autoRefreshExplorer=true
# Optional; omission means false.
ui.dragSelectedText=false
# Optional; omission means false.
ui.rightClickClipboard=false
# Optional; omission means true.
ui.fileHistoryNotifications=true
# Optional; omission means unified. Accepted: unified or parallel.
ui.diffLayout=unified
ui.localHistory=false
ui.markdownOpenBothTabs=false
ui.markdownOpenInPreview=false
ui.highlightActiveLineNumber=true
ui.smartHomeEnd=true
ui.autoIndent=true
ui.autoPairs=true
ui.autoList=true
ui.visibleWhitespace=false
ui.syntaxHighlighting=true
# Optional; omission means false.
ui.markdownCodeHighlighting=false
# Optional; omission means false.
ui.markdownVisualCopy=false
ui.rainbowBrackets=true
ui.autoSelectionHighlight=true
ui.gutterDiffMode=...
ui.tabWidth=4
ui.tabInsertMode=...
ui.theme=...
```

`ui.diffLayout` is an optional format-2 preference shared by all Git and local-history comparisons.
The writer records `unified` or `parallel`; absence means `unified`. Invalid
values use the existing unsupported-settings flow and preserve the file.

`ui.localHistory` is an optional strict Boolean in format 2, defaulting to
`false` when absent. The writer always records the preference. Enabling it
retains opening/current and successful-save checkpoints separately for each
document in the running process. Snapshot text, identifiers, times and the
marked comparison pair are never serialized or restored. The in-memory limits
are 128 entries and an estimated 32 MiB of additional retained old text/structure
per document, excluding the newest shared baseline; older checkpoints are
released first. Disabling releases the pins. This adds no on-disk history schema
and does not change the recovery format or Git repository.

Checkpoint event IDs, previous-event links, known provenance and optional byte
fingerprints also remain session-only. A fingerprint is the raw SHA-256 and
size of confirmed saved bytes, including BOM/EOL; it is not a Git object ID.
Enabling history for a dirty buffer leaves that fingerprint unknown. Equal
fingerprints may share text without merging events or file-format metadata.
Retention or an optional capture failure can leave a missing predecessor; the
reader reports that boundary instead of comparing against invented empty text.

The current source API shares `editor.diff.TextComparison` rows/results and
`editor.diff.LineageDiff` between providers; Git result records expose these
portable types. Git content requests return immutable raw blob bytes for the
document decoder. These contracts remain Java 17 compatible. No historical
type aliases or changes to the persisted settings/recovery formats are added.

The reader accepts only the current schema. Unknown formats, malformed values, missing required fields, and unsupported combinations are incompatible. TUInk must preserve the incompatible file, use documented defaults for the running process, and emit a clear warning. It must not silently rewrite the file as though it had been read successfully.

`ui.theme` accepts only `cyan`, `blue`, or `monochrome`. The Monochrome theme
uses `ui.theme=monochrome` in settings and `--theme=monochrome` on the CLI.
There are no legacy-name aliases or automatic conversions. An unsupported
theme value follows the incompatible-file rules below, including explicit Fix
with the default value.

Settings format 2 adds the two independent Markdown opening preferences.
Format 1 files are rejected, including automatic saves from that session.
Explicit Fix may replace an unsupported whole format with current defaults;
it does not interpret historical fields. There is no automatic conversion or
historical settings reader.

The current format 2 schema also accepts the optional Booleans
`ui.markdownCodeHighlighting`, `ui.rightClickClipboard` and
`ui.markdownVisualCopy`. Their absence means `false`, so existing format 2
profiles remain readable without conversion. The writer omits each default and
stores `true` when the corresponding preference is enabled. Markdown visual copy
controls ordinary copying from Preview; explicit block-source and TSV commands
keep their own representations. These are independent preferences;
right-click copy/paste does not enable mouse tracking or change the ordinary
clipboard commands. Existing required fields and unknown-key rejection remain
strict; malformed optional values also reject the profile without rewriting it.

The optional Boolean `ui.fileHistoryNotifications` defaults to `true` when absent.
The writer records its current value explicitly. It controls only temporary
success notices for filesystem Undo/Redo in the sidebar, independently of errors
and persistent deleted-file or external-change banners. Existing format 2 profiles remain
readable without conversion; malformed values follow the same rejection rules.

The optional Boolean `ui.showDocumentPath` defaults to `true` when absent. The
writer records its value explicitly. It controls the passive path row in Source
and Preview; temporarily hiding the row in a short terminal does not change the
preference. Existing format 2 profiles remain readable without conversion.

The optional Boolean `ui.autoReloadUnmodifiedFiles` defaults to `true`; clean
bound files reload on external changes while preserving bounded cursor/viewport.
Dirty files retain their drafts and warning. `ui.dragSelectedText` defaults to
`false` and enables stationary 500 ms selection moves within Source. Both values
round-trip in format 2; malformed values follow the incompatible-profile rules.

The optional Boolean `ui.autoRefreshExplorer` defaults to `true` and is written
explicitly. It enables filesystem notifications for explorer and picker listings,
processed at most once per second. Disabling it closes their watchers; manual
refresh and refresh after file operations remain available. Re-enabling it reloads
missed changes. Its absence keeps the current format 2 profile valid, and malformed
values reject the profile without rewriting it.

Palette/tab reorderability is a TUIframe component/container capability, not
an application setting. The accidental format-2 keys `ui.reorderPalettes` and
`ui.reorderTabs` are recognized only as optional strict `true`/`false` values
and ignored. Loading them leaves the profile unchanged; the writer omits both
keys on the next explicit settings write. Malformed values still use the
ordinary incompatible-profile flow. Header/tab dragging retains the existing
stationary 500 ms press-and-hold gesture; there is no new immediate-drag policy.

The optional Boolean `ui.showHiddenExplorer` defaults to `false` and controls
hidden files and folders in the Files sidebar. The file picker and project
search keep their own hidden-file controls. This preference is written
explicitly in format 2; malformed values use the incompatible-profile rules
without replacing the original file.

The optional Boolean `ui.showExplorerSizes` defaults to `false`. It enables
compact file sizes in the Files sidebar, omitting directory child counts and
keeping the file picker's legacy metadata columns independent.

The optional Booleans `notes.markdownOpenBothTabs` and
`notes.markdownOpenInPreview` store the Notes opening policy separately. If a
key is absent, it inherits that profile's corresponding ordinary Markdown value
when loading, preserving earlier behavior. The writer records both keys
explicitly so later choices stay independent. The Notes menu
owns its controls while ordinary Settings items remain independently available. Metadata
editing and new-note creation still admit Source directly. Files/Notes search
navigation shares one guarded opener and uses the relevant mode's independent
Source/Preview and Open both preferences; already open views are preserved.

The optional Booleans `ui.markdownReplaceTabOnToggle` and
`notes.markdownReplaceTabOnToggle` control same-slot Source/Preview switching
on Ctrl+P. The ordinary default is `false`; a missing Notes value inherits the
ordinary value on load. Both are saved explicitly and independently. These flags
do not replace the fresh-file opening preferences. Closing one linked view keeps
the document and Undo alive until its last presentation closes.

The common Files/Notes search uses the existing optional current-format
`search.*` preferences, with no new schema or duplicate Notes search keys.
Automatic execution and maximum results apply to both providers; file masks,
ignore, hidden, encoding and file-size preferences remain file-specific. Omitted
fields use the [documented defaults](project-search.md#defaults-and-limits).
The writer records all seven values. Boolean and enum spellings remain strict;
resource limits use canonical bounded integers. Unknown keys, malformed values
and invalid limits reject the profile without rewriting it. Query text, results,
panel focus and transient filter overrides are not persisted.

Palette help adds optional format 2 Booleans `palettes.filesHints` and
`palettes.searchHints`. Each defaults to `true` when absent, and the writer
records both values explicitly. Their values are independent of palette
expansion, focus and layout. Invalid Boolean spellings reject the profile
without rewriting it; unknown-key rejection remains strict.

All seven palettes retain their layout with optional format 2 fields.
`palettes.layout` accepts exactly `single`, `equal` or `custom` and defaults to
`custom`. `palettes.singlePalette` defaults to `files` and accepts one stable
palette ID from the full order below. Both fields are written explicitly.
Single displays only its chosen body's expansion while retaining the multiple
expansion preferences; Equal retains custom weights without applying them.
Custom heights remain relative weights in the existing 1–10000 range; a divider
adjustment normalizes their sum to 10000 and records the new proportions.
Invalid mode spellings or palette IDs reject the profile without rewriting it.

`palettes.order` lists each ID exactly once, with no spaces or duplicates:
`files,file_search,notes,note_search,git,git_branches,history`. If omitted, this
order follows `palettes.searchFirst` for the first two entries. If both fields
are present their relative Files/File Search order must agree. The optional
`palettes.maximized` additionally accepts `notes`, `note_search`, `git`,
`git_branches` and `history`, alongside `none`, `files` and `search`.
Temporarily unavailable palettes keep their settings without affecting the
currently applicable layout.

The prefixes `palettes.notes`, `palettes.noteSearch`, `palettes.gitChanges`,
`palettes.gitBranches` and `palettes.history` accept `Height`, `Expanded` and
`Hints` suffixes. Height defaults are respectively 6, 18, 14, 14 and 14, using
canonical integers 1–10000. Hints default to `true`. Expansion defaults to
`false` except Git Changes (`true`) and Notes overview (the vault's automatic
preference). `palettes.notesExpanded` is omitted until an explicit user choice;
the writer records other contextual fields. An explicit Notes expansion takes
priority over the vault preference; Note Search opens on demand. All expansion
and hint values use strict Booleans. Invalid layout fields follow the same
preservation and repair flow as other invalid preferences. Full defaults and
opening rules are documented in [Tool palettes](tool-palettes.md).

Readable, bounded settings with unsupported schema, values, or properties
syntax open **Fix / Delete / Later**, initially focused on Later. The question
is **Unsupported settings. Replace invalid values with defaults?**. The hint
is **Y=Fix  D=Delete  N/Esc=Later  Ctrl+Q=Quit**. Fix retains valid known fields
of the current format, replacing invalid or missing fields with defaults and
removing unknown fields. An unsupported whole format or malformed properties
syntax resets the complete profile to defaults. No aliases, historical readers
or migrations are introduced.

Fix and Delete require the requested path and captured file contents to remain
unchanged, and use the existing settings-write guards. Failure preserves the
file, keeps the prompt open and reports the error. Delete unlinks only the
selected profile entry; when that final entry is a symbolic link, its target is
kept. Successful Fix or Delete applies the resulting settings to the current
session, reapplies temporary CLI overrides and refreshes the guarded snapshot
for later preference saves.

Later leaves the file unchanged, uses defaults and disables preference saves
for this session. A persistent warning explains that changes are temporary;
Source or Preview preference changes repeat that warning. Ordinary I/O failures
and files exceeding the size limit retain the warning path without a repair
prompt. Recovery is offered only after the settings response. Ctrl+Q requests
ordinary application exit without changing the settings file, and releases any
queued recovery claims while retaining their copies. Current dirty documents
still require the usual Save/Discard/Cancel choice. Fix and Delete cannot run
when their question or controls are clipped; Later and safe Quit remain usable.

The complete settings file, including comments, is limited to 64 KiB. Larger
files are rejected before parsing and left unchanged; the session uses defaults
and reports a warning. Reads also enforce this limit if the file grows after
its size is checked. Conflict checks hash the current file with a bounded
streaming read, so an external writer growing it past the limit produces a
settings conflict without loading the enlarged file into memory.

Each settings save stages a complete snapshot in its own unique temporary file
beside the resolved settings target, then replaces that file. A final symbolic
link is preserved and its existing regular-file target is updated. Dangling
links and non-regular targets are rejected before opening a stream. Concurrent editor
instances never write, move, or delete each other's temporary files.

Automatic preference saving retains the physical target and a fingerprint of
the same bytes used to load the settings. Before staging and again before
replacement, it checks that the target and bytes still match. Detected changes,
including comments or edits saved from TUInk itself, preserve the current file
and produce a warning after exit that the session's menu preferences were not
saved. Deletion, a redirected symlink, or a file appearing where none was loaded
also causes a conflict. A new settings file is published without overwriting
an existing name. An incompatible initial file is never automatically rewritten.
Settings from different instances are not merged. Cooperating TUInk instances
hold an exclusive filesystem lock across the final baseline check and publication.
Documents and settings share persistent locks in
`${user.home}/.local/state/tuink/save-locks-v1`, independently of configuration
profiles. The key identifies the canonical directory entry; symbolic aliases
use the same lock. Unix providers also lock the entry identified by its parent
device/inode and exact filename bytes, coordinating bind-mounted aliases of the
same entry. Different hardlink filenames remain independent destinations.
The original URI lock is retained for compatibility with older versions at the
same canonical path; bind-alias protection requires updated writers on both paths.
A busy, unsafe, or unsupported lock leaves the target intact
and causes a settings conflict or an unsaved document. Lock files remain after
unlocking so a later writer cannot acquire a different inode while another
writer still owns it. No new lock files are created beside edited documents.
Other applications do not participate in this protocol and can still race a save
after its final check.

### Recovery snapshots

Recovery snapshots are stored under the same configuration base in
`tuink/recovery/` (`~/.config/tuink/recovery/` by default). Resident snapshots use
format 8 with the following metadata:

```properties
format=8
pathPlatform=unix
createdAtEpochMillis=...
textGeneration=0123456789abcdef0123456789abcdef
dirty=true
currentFile.present=false
currentFile=
saveDisposition=CREATE_NEW
fileEncoding=UTF-8
bomKind=UTF_8
defaultLineSeparator=LF
lineSeparators=packed2:3:AA==
fileBaseline.present=false
fileBaseline.target=
fileBaseline.sha256=
fileBaseline.byteSize=
cursor.line=0
cursor.col=0
viewport.topLine=0
viewport.topWrapSegment=0
viewport.leftColumn=0
viewport.leftVisualColumn=0
selection.present=false
selection.line=0
selection.col=0
```

Provider-backed snapshots use `format=9` with the same document, binding and view
fields. Their generation file holds a `TUINK-RECOVERY-SEGMENTS-1` manifest that
references immutable UTF-8 LF text blobs; `lineSeparators` uses `segments1:`
with separator ranges. Unchanged bases are exported once and edited fragments
separately. A leading U+FEFF in a canonical text blob is literal text, not a BOM.

Materialization and restore run on workers. Referenced blobs remain protected
until publication or cleanup completes; restored private copies remain valid
after the durable draft is deleted. Initial export and restore require a
sequential pass and additional disk space. Canonical UTF-8 can expand legacy
input up to three times. The representation and ownership contract is described
in [document file fidelity](adr/0004-document-file-fidelity.md).

`bomKind` is one of `NONE`, `UTF_8`, `UTF_16_LE`, or `UTF_16_BE` and must be
compatible with `fileEncoding`. Formats 7 and 8 store `lineSeparators` as
`packed2:<count>:<Base64>`, using two bits per separator (`LF`, `CRLF`, or `CR`).
Codes are 0, 1 and 2 respectively, packed from the least significant pair of
each byte; code 3 is reserved, and unused high bits must be zero.
The example contains three LF separators. Count, padding, reserved codes and
canonical Base64 are validated before allocating a per-line list. Formats 5 and 6 use
the original comma-separated `LF`, `CRLF`, and `CR` values. For
`n` recovered logical lines either encoding contains exactly `n - 1` values. A final file
separator is represented canonically by a trailing empty logical line.
`defaultLineSeparator` is used for newly inserted lines; loading chooses the
most frequent separator, with the first encountered separator breaking ties.
`saveDisposition` is either `CREATE_NEW` or `REPLACE_EXISTING`; it preserves
whether the current path was observed absent and therefore must not be
overwritten without a later explicit authorization.

`pathPlatform` is `unix` or `windows` and must match the native filesystem of
the running editor. `currentFile` and `fileBaseline.target` store canonical ASCII
`file:` URIs produced from native, absolute normalized paths, including percent
escapes for spaces, Unicode and raw Unix filename bytes. They are decoded as
URIs, never through display strings. URI schemes other than `file:`, query or
fragment components, noncanonical encodings and paths that do not round-trip
losslessly on this platform are rejected. Absent paths use an empty field.
Non-root document URIs omit a trailing directory slash, so their decoding does
not depend on an external process replacing the target with a directory.
For example, `file:///home/user/legacy-%FF.txt` retains the byte `FF`; it must
not become a filename containing the Unicode replacement character.

`fileBaseline` records the last successfully loaded, saved or explicitly reloaded
version's physical, absolute normalized target path, original byte
count and SHA-256 digest. It is
preserved across recovery so saving a restored document can detect changes made
by another process since that accepted version. The digest is exactly 64 lowercase
hexadecimal characters. `fileBaseline.byteSize` is a nonnegative integer, or `-1`
when the original size is unknown. When `fileBaseline.present=false`, target,
digest and byte size must all be empty. A baseline requires `currentFile.present=true` and
`saveDisposition=REPLACE_EXISTING`. An existing-path snapshot without a known
baseline can be restored, but ordinary save refuses to overwrite its file; use
Save As with a different name or reopen the original file.

Automatic and manual Update do not change the recovery schema. Update changes
text/format as one session Undo step. Explicit overwrite confirmation uses a
fresh inspected disk version without changing the draft before publication. Undo does not roll the accepted disk baseline back.
Unsaved frozen Preview text after Undo is checkpointed with the same
document fields as live drafts. Recovery retains that current text, format and
baseline, while Undo/Redo entries, external notice scopes and the original-open
text used for historical gutter markers remain current-session state.

`textGeneration` selects `<entry>.<generation>.txt`; the stable
`<entry>.meta.properties` file is the commit point. The resident text or segmented
manifest and its blobs are prepared before metadata is replaced. Where atomic move is supported,
interruption of the editor process between those writes can therefore leave
only an unreferenced orphan, never a hybrid of two snapshots. The portable
non-atomic fallback and this protocol generally do not claim power-loss
durability without filesystem-specific fsync guarantees.

Explicit deletion first renames live metadata to
`<entry>.delete.properties`, which is a deletion commit marker, and only then
removes generation files. Partial cleanup is retried on startup (and before the
same runtime id is reused), so live metadata never points at text already
removed by the discard operation.

Recovery writers use `format=8` or `format=9` according to the text representation;
readers accept their exact schemas and formats 5, 6 and 7. This bounded exception
protects unfinished work from format-5
writers from `v0.13` through `v0.15`, as well as formats 6 and 7.
It does not authorize general historical readers or migration chains. Format 8 also
retains `fileBaseline.byteSize` so an externally grown file can be rejected before
reading its content during Save. Discovery and Restore leave compatible older
metadata and text unchanged; a later ordinary autosave uses the current format
for its text representation. Older baselines have an
unknown byte count (`-1`); their conflict checks use the observed file size
plus one byte, with streaming progress and cancellation.

Format 5 has neither `pathPlatform` nor `fileBaseline.byteSize`. Its `currentFile`
and `fileBaseline.target` are absolute normalized native display strings,
serialized with Java properties escaping. They are read literally, including
names containing `file:`, percent escapes, spaces or Unicode; they are not URIs.
Malformed paths, relative paths and paths that cannot round-trip on the current
native filesystem are rejected with guidance to restore using the old binary on
the original platform and use Save As. Format 6 and newer retain their strict
platform-marker and canonical file-URI checks.

The format-5 writer could replace undecodable Unix filename bytes with U+FFFD
in either path field. Such a path cannot establish a safe save destination,
even when another file with the displayed name has the same bytes. Those
snapshots restore their text, encoding and line endings as dirty unnamed drafts,
with `CREATE_NEW` disposition and no file baseline. Use Save As to choose a new
filename. This conservative rule also applies when U+FFFD was a literal filename
character. Neither the original file nor a file matching its display spelling
is written during recovery. An ordinary autosave records the unnamed draft in
the current format for its text representation.

Earlier schemas, missing or unknown markers and incomplete metadata are rejected
before restoration. There is no automatic
migration for incompatible schemas; rejected metadata and text remain unchanged
and cannot be replaced by autosave.

Startup discovers and claims snapshot descriptors without loading their text.
Text is decoded only after Restore is selected. Resident formats share hard
limits of 64 Mi UTF-16 code units, 192 MiB of UTF-8 text, and 8 MiB of encoded
metadata. Format 9 uses bounded manifests and streamed blobs instead of the
resident text limit; metadata remains bounded at 8 MiB and each canonical blob
at 30 GiB. A rejected write retains the previous committed snapshot.
Formats 5 and 6 metadata have a separate 24 MiB read limit, subject to available
memory, to recover snapshots produced by old writers beyond their 8 MiB limit.
Compact separator descriptors are validated without expanding their per-line lists
during discovery. Restore inspects UTF-8 incrementally before allocating the
document, then checks a conservative remaining-heap budget for decoded text
and per-line objects; oversized or malformed text produces a restore error and remains available for Later or
explicit Delete. A partial restore keeps only failed snapshots in the prompt,
so retrying cannot duplicate tabs that were already restored. Restored drafts
are added alongside documents opened explicitly for this session; only a pristine
unnamed startup placeholder is replaced.

Each entry has a private `<entry>.lock` sidecar. A running editor holds an
exclusive filesystem lock while it owns that entry, including while a startup
restore/discard prompt is awaiting input. Other instances skip owned entries
and cannot overwrite or delete them, including pending deletion cleanup.
Closing the store or terminating its process releases ownership without
deleting the snapshot. Stores share a stable `.namespace.lock` while they can
open entry locks. After closing every entry channel, the last cooperating store
can take the namespace lock exclusively and reclaim unused entry sidecars.
This prevents a waiter from locking an unlinked inode. The namespace lock itself
is retained; a tab that never had a snapshot requires no entry sidecar.
Run versions using this lock protocol together; an older binary without the
namespace guard must not open entries concurrently in the same profile.
Lock files contain no document data and do not change the snapshot schema.
A filesystem that cannot provide locking fails safely with a recovery warning.

On its first successful initialization, a store resolves its recovery directory
to a physical path and uses that path for both snapshots and locks for its
lifetime. Retargeting a parent symlink affects newly initialized stores; active
stores continue using their original directory.

Only an application exit authorized by the editor's quit flow clears its
remaining runtime snapshots. End of input, an external interrupt, or an
application failure preserves recovery and attempts a final save of dirty
documents, including unsaved frozen Preview text, without the usual autosave
delay. Abrupt process termination can retain
only the last successfully committed snapshot.

Automatic snapshot writes are spaced by at least two seconds after each
attempt, including a failed attempt. A failed update retains the previously
committed snapshot. The final save on end of input, interruption, or application
failure bypasses this retry delay.
The owner thread captures immutable text-block references and view fields; a single
background worker materializes the snapshot and performs its filesystem I/O.
At most one operation is in flight; pending edits
are captured from the current state on a later turn rather than queued as extra
snapshots. Completion and retry state are applied on the owner thread. Shutdown
drains the outstanding operation before final synchronous saves or cleanup,
so an old write cannot recreate a discarded snapshot.
Final recovery temporarily clears a pre-existing thread interrupt so it does
not pre-cancel a NIO checkpoint, then restores the interrupt flag.

Paste and single Replace admission check replacement text, changed-line objects,
whole-document reference arrays, metadata, and compact undo deltas. Text,
metadata, view and history are prepared before publishing the replacement;
a rejected operation leaves text, selection, viewport, revision, and undo/redo intact.
Display payloads are limited to 256 UTF-16 units per grapheme. Oversized clusters
use a one- or two-cell replacement glyph to preserve their original geometry;
the document, clipboard, and saved bytes retain the complete text.
Standalone zero-width formatting characters, including bidi marks, embeddings
and isolates, are displayed as `�` rather than emitted literally. Their source
code points remain unchanged in the document and saved file. Joiners inside
ordinary text and emoji graphemes retain their shaping behavior.

All fields must be validated before a snapshot is used. Incompatible snapshots must remain intact, must not be overwritten by autosave, and may be deleted only through an explicit user action. The recovery directory and files must use restrictive permissions where the platform supports them: `0700` for directories and `0600` for files. The recovery directory itself and snapshot/lock files must not be symlinks.

## Installation archives

The supported system installation layout is `/opt/tuink` with the launcher at `/usr/local/bin/tuink`. Packaging scripts may replace an existing installation only when its ownership marker identifies the same supported TUInk layout.

Installation must refuse markerless, unknown, or foreign directories. Uninstallation must remove only paths proven to be owned by TUInk and must not infer ownership from a familiar directory name alone.

The current archive layout also installs third-party notices under
`/opt/tuink/licenses/`. `/opt/tuink/.tuink-license-files` records ownership of
those files: its first line is exactly `# tuink-license-files-v1`, followed by
a nonempty list of paths relative to `licenses/`. Existing license data requires
a regular manifest with this current format. Unknown or malformed manifests,
absolute paths, `.`/`..` components, and symlinked files or parent directories
are rejected before installation or removal changes.

Replacement must not overwrite license destinations absent from the previous
ownership manifest. Uninstallation removes only the recorded license files and
their empty parent directories. Unlisted files and foreign empty directories
remain intact; if they remain, the license directory and installation container
are preserved after the managed executable, launcher, and ownership markers
are removed. No historical manifest readers or directory-name ownership
fallbacks are supported.

## Safe rejection

Filesystem access policies are shared by document replacement and Git directory
publication through `file-attributes-jvm`. Linux access/default ACLs and Unix
mode bits are captured as data and verified after publication. Unsupported
attribute access fails without discarding the owned recovery copy. The Linux
provider keeps its existing Java/service/native substitution names after its
physical extraction from `editor-storage-jvm`.

Worktree Remove/Prune retain whole administration stores, including child Git
objects, rather than treating a clean working tree as permission to delete them.
Manual native-operation records remain `format: 2`; retirement records add an
explicit `retiredDirectories` artifact map. Application settings and document
recovery snapshot formats do not change.

When current code encounters incompatible data or state, it must:

1. detect the incompatibility before mutation;
2. explain what was rejected and where it was found;
3. preserve user data unless deletion was explicitly requested;
4. continue with safe defaults when that is unambiguous, otherwise stop;
5. avoid creating a file that could be mistaken for a successful conversion.

## Tests

Persistence changes must test current-format round trips, missing and unknown format markers, incomplete schemas, non-canonical values, preservation of incompatible data, atomic saves, permissions where supported, non-POSIX behavior, and symlink/path traversal defenses.

Installer and uninstaller changes must test a clean installation, replacement of a marked TUInk installation, refusal of markerless or foreign paths, path containment, and idempotent cleanup of owned files.

Tests cover the current schema and rejection of missing, unknown, or malformed markers.

## Documentation and releases

Documentation and release notes describe the current supported contract,
including the recovery-reading exception and its Save As guidance. Other
obsolete versions do not receive migration instructions.

### File history view capture

File history View is window state: Current branch, All local branches or Latest
per branch. It does not change settings or snapshot storage. Cross-branch pages
pin the local ref names and object IDs together with history boundaries. A ref
move, creation or deletion requires refresh before pagination or comparisons.
Remote-tracking refs and tags are outside these modes. The bounded traversal
supports 512 local branches, 128 historical names and 5000 displayed commits;
its candidate budget is 32 MiB and 65536 events, under the existing 20-second
and 4-MiB-per-command Git limits. An exceeded limit reports an explicit error;
it does not silently substitute the current branch. The last immutable traversal
is cached for paging and is revalidated before reuse.

The shared scrollbar API accepts an immutable per-frame projection for partial
ranges. Its four-argument constructor retains ordinary linear geometry; the
record also exposes the projection component. No settings format changes.

TreeView item descriptors expose a row policy in addition to decoration. Default
constructors retain ordinary selectable rows and depth-based indentation. This
is an in-memory public API shape change; no persisted data is affected.
