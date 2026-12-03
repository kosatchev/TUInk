# ADR 0009: modular application and workbench ownership

- Status: accepted
- Date: 2026-11-13

## Context

TUInk already separates document contracts, editing, session coordination,
platform providers and terminal presentation. Notes, Git and another frontend
need application scenarios over those boundaries. Putting their state into the
editor session would couple document correctness to unrelated product features.
Giving each feature its own document registry or all-purpose service container
would introduce competing owners.

The working-folder context also needs a lifetime independent of the Files/Search
dock. Hiding a palette changes presentation; it does not close a project or
retire background results. A root path alone cannot distinguish an old request
from a later opening of the same path.

This decision completes the application-boundary rules requested by A1 in the
[modular architecture plan](../01-modular-architecture-development-plan.md).
It extends the existing decisions about
[document contracts](0001-editor-contract-ownership.md),
[session and frontend state](0002-session-and-frontend-view-state.md),
[asynchronous ingress](0003-async-and-plugin-failure-model.md) and
[project search](0008-project-search.md).

## Decision

### Application responsibilities

TUInk is a modular application with built-in features and narrow provider ports.
The workbench names application coordination shared by product scenarios. Its
initial implementation belongs to the existing window/application classes;
the name does not imply a new Gradle module or a second workspace.

| Responsibility | Owner |
| --- | --- |
| Text, history, savepoint and atomic document changes | Editor engine |
| Document identities, revision checks, document I/O and recovery coordination, document/view registry | Editor session |
| Working-folder context, opening/closing and navigation scenarios, coordination of file outcomes with open documents | TUInk workbench/application layer |
| Feature requests, domain state and domain outcomes | The feature's model and coordinator |
| Focus, widgets, terminal/GUI geometry, input routing and painting | The frontend |
| Filesystem access, platform metadata and external processes | Platform adapters behind provider ports |

`EditorWorkspace` remains the single document/presentation registry. Application
scenarios use its existing membership and session command boundaries. Features
receive immutable inputs and the specific ports needed for their actions. They
do not receive mutable engine state, a terminal controller or unrestricted
access to every application service.

Notes catalogs, Git repositories and language-server state do not enter the
editor engine/session. Their eventual contexts need not coincide with the
window's working folder. Each real consumer defines its own context and
generation when it is introduced; A1 does not create empty context registries.

### Internal interfaces and provider SPI

Application interfaces coordinate trusted built-in features. Provider SPI
interfaces describe a particular replaceable capability, such as storage,
matching, diff or rendering input. Their contracts specify inputs, ownership,
limits, cancellation and typed domain outcomes. An adapter keeps its concrete
library types and runtime dependencies private.

Both categories remain internal/incubating Java APIs. A public Java declaration
or use by several built-in modules does not promise third-party binary or
source compatibility. A future public plugin API requires a real external
consumer, an explicit versioning policy and compatibility fixtures.

The plugin-related ownership and failure rules in ADR 0001–0003 remain
applicable boundaries. They do not introduce dynamic loading, a plugin host,
a universal extension registry or a sandbox. In-process provider code retains
the process-level trust limitations described in ADR 0003.

Storage formats and recovery readers follow the separate
[compatibility policy](../compatibility.md). Internal Java API status does not
weaken persisted-data validation or authorize format migrations.

### Working-folder ownership

The window/application state owns one `ProjectContext`. Files and Search
receive that context as a dependency; `SidebarState` owns dock presentation
and does not create or retire the working-folder authority.

Opening, replacing or closing the working folder advances its generation.
Changing palette visibility, expansion, order or geometry leaves the root and
generation unchanged. Folder changes preserve open documents, including
documents outside the new root.

An operation derived from the working folder captures the applicable root and
generation before leaving the owner. Publication checks that capture against
the current context. Reopening the same path does not make an older generation
current. Closing the context revokes project-derived publication rights;
it does not authorize discarding documents or their recovery entries.

Project context, query generation and document revision identify different
changes. A result uses the identities required by its own domain. Its lifetime
is independent of whether its palette is currently visible. A2 connects this
ownership to the existing TUI scenario without moving every window controller
into a new application framework.

### Background operation contract

Application and feature coordinators use the following sequence:

1. On the owner, capture immutable input and the relevant document,
   presentation or project identity. Capture the source revision, request
   generation, context generation and lifetime needed to validate the result.
   A request does not borrow mutable UI or editor state for worker access.
2. Define limits on active work, retained input/results, pending intents and
   result batches. Use the existing coordinators, cancellation ports and bounded
   ingress/backpressure primitives. Specify a deadline when the operation needs
   one; a publication deadline follows the document I/O protocol.
3. Perform detached work with cooperative cancellation. Preserve progress across
   bounded portions instead of restarting the same scan. Requesting cancellation
   must not interrupt a file channel shared by unrelated consumers.
4. Return a typed domain result to the originating owner. Before applying it,
   recheck the identities, revisions, generations and lifetime on which it
   depends. A changed selection or a reused tab index cannot redirect it.
5. Publish a current result through the existing document or feature boundary.
   An incomplete, failed or cancelled operation does not become a successful
   complete result. Report overload and failure according to that domain.

This is a contract for concrete operations, not a requirement for a generic
operation base class, event bus or universal outcome type. Existing local
workers do not imply a process-wide CPU, disk-bandwidth or fairness guarantee.
The coordinator states which queue and result bounds its scenario actually
enforces.

Cancellation and a timeout revoke the right to apply a read result; they do not
claim that arbitrary provider code has stopped. After a write may have published,
the host collects its real outcome under the existing Save/recovery protocol.
Rejecting a stale UI continuation does not undo a filesystem operation, discard
a write receipt or grant permission to delete recovery data. Unknown outcomes
retain the draft. Optional background budgets do not skip final checks or
interrupt a publication that has already won its cancellation fence.

### Dependencies and runtime boundaries

Dependencies point toward the stable contract needed by the consumer. Portable
editor API, engine and session remain independent of frontends, filesystem
adapters, Markdown, Git and LSP. TUIframe remains independent of TUInk product
policy. Platform adapter types do not leak through a portable API or a shared
feature model.

The existing Java 17 API/bytecode boundaries remain in force. A new concrete
JVM adapter chooses its runtime baseline explicitly; a newer adapter does not
raise the baseline or runtime closure of its portable consumer. Optional
providers remain optional dependencies of their application composition.

Start application/feature functionality in a Java package. Introduce a Gradle
module when a real consumer requires independent reuse, dependency isolation
or a separate runtime baseline, following [CONTRIBUTING](../../CONTRIBUTING.md).
When adding a module, update its dependency allowlist and runtime-closure
checks in the same change. Do not add empty API/implementation module pairs
or duplicate shared document values for a future consumer.

## Consequences

- Built-in features can share application scenarios without making the editor
  session a container for project, repository or frontend state.
- Working-folder lifetime survives dock changes; captured generations reject
  replies belonging to a previous folder context.
- Provider substitution has an explicit capability boundary while public plugin
  compatibility remains a separate future decision.
- Architecture/dependency and Java-baseline checks enforce existing module
  boundaries. Scenario tests verify folder changes, stale replies and retained
  documents through the real frontend consumer.
- This decision introduces no new plugin host, dynamic loading, Gradle modules,
  persisted formats or feature implementation. Later extractions follow the
  first concrete consumer described in the modular architecture plan.

## Implementation, 2026-12-01

`apps/tuink/workbench` now holds the portable application workflows and frontend
ports on Java 17. `apps/tuink/workbench-jvm` owns the workflows that need paths and
JVM storage providers. Both are independent of terminal controls and rendering.
The terminal frontend consumes the same public operations exercised by the
headless save/open/workspace/Git/Notes/Markdown checks. Source/Preview transitions
operate over the existing `EditorWorkspace`; no parallel document registry was
introduced. Recovery formats and document ownership remain unchanged.

Git Merge/Stash/Network/Replay/Reset decisions and local-tool admission now use
typed application actions. Frontends capture their immutable input and project
the resulting review, confirmation or write decision. Abandoned composite read
results release their owned plans through `GitReadCoordinator.OwnedResult`.
External opening, authentication terminals and clipboard helpers use provider
ports; their Linux process implementations live in `workbench-jvm`. Architecture
checks prohibit direct process creation and the extracted Git preparations in TUI.

The current boundary and contract inventory is maintained in
[the architecture map](../00-architecture.md). A native graphical frontend still
needs its own input, focus, IME, geometry, rendering, forms and launcher acceptance.
