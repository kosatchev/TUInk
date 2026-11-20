# ADR 0010: Notes workflow and shared file operations

- Status: accepted
- Date: 2026-11-13

## Context

Notes is the first folder mode after the window-owned project context.
Its catalog, search, metadata editing and attachment handling reuse existing
document guarantees without introducing another document registry or hidden
editors for closed files. Files and Notes need the same guarded filesystem
operations independently of a terminal tree.

## Decision

The Java 17 `notes` module contains frontmatter parsing and surgical patches,
title projections, groups and selected-source search. SnakeYAML Engine is a
private parser dependency; its AST does not cross the module boundary.
The Java 25 `notes-jvm` adapter owns strict current-format vault configuration,
bounded filesystem inventory and note/attachment publication.

The neutral `file-operations-jvm` module owns file receipts, guarded session
history, access policy and the operating-system trash port. A window creates
one service for each opened project generation. Explorer and Notes receive
that service; neither owns its lifetime. Terminal scanning, tree rows, drag
and geometry stay in `tuiframe-explorer`. The application reconciles actual
receipts with document and frozen-subject bindings before applying any
current-palette effects. A stale UI cannot discard an actual publication.

The Notes application coordinator stays in TUInk. Catalog input contains
owner-captured immutable Source snapshots and typed identity/version data.
Its priority is live Source over disk, independently of dirty status or
the selected presentation. Frozen Preview is not a catalog Source. Accepted
document changes, Save receipts and Source membership changes update the
relevant catalog entries; outside composition changes use explicit Refresh.
There is no additional filesystem watcher, persistent catalog or global
scheduler. Read work and retained observations have explicit limits.

Properties use revision-guarded `WorkspaceEdit` and existing text history,
savepoint and recovery. A dirty live note's automatic `modified` is prepared
off the owner thread and applied as a separate normal edit before the first
save preparation. The logical Save intent owns its timestamp across target
inspection, overwrite confirmation and encoding continuation. Cancellation
or failure leaves the text and date in the recoverable draft. Clean Save and
frozen Save preserve their YAML dates.

Notes Search uses the common Unicode matcher over a captured selected group.
Vault/query generations, membership revision and source versions guard
results and navigation. A projected title range is distinct from a full raw
Source range. A title hit is validated through the same title projection and
opens body start; a body hit is validated against raw Source coordinates.

Notes Preview hides confirmed frontmatter through a content policy included
in model/layout cache keys. Its whitespace mask preserves UTF-16 offsets and
line count. The raw Source and frozen envelope remain complete for Save,
Save As, recovery and navigation. Markdown models remain independent of Notes
widgets and the JVM vault adapter.

## Consequences

The three new modules correspond to an independent portable model, isolated
platform access and a real second consumer of file operations. They are not
a plugin framework. Existing Files/Search settings retain their schema;
the collection of palette states keeps separate Notes layout in the window.
Further view generalization remains with the first new presentation, Git Diff.
The complete Markdown frontend extraction and ordered LSP document protocol
remain later consumers' work.
