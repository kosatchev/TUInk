# Prepared local Git changes

All built-in working-file mutations use exclusive publication rather than letting
native Git overwrite the live checkout. `GitFilePublication` is shared by the
prepared-result executor and `GitNativeCheckout`. Native Git retains ownership of
refs, reflogs, operation metadata and its merge/sequencer algorithms.

| Scenario | Working-file authority |
| --- | --- |
| Stash create/apply/branch/drop, raw patch import, whole-file and selected-line restore | Independently prepared result; shared displacement and exclusive file creation |
| Switch, Reset Soft/Mixed/Hard, Merge, conflict-side checkout and Delete | Protected native checkout and index; shared file publication |
| Rebase, interactive/preserved replay, cherry-pick/revert, Continue/Skip/Abort, AM | Protected native checkout, including resumed externally started operations |
| Pull FF/Merge/Rebase | Transport first; the same protected checkout used by local operations |
| Manual Bisect and automatic Bisect marks/reset | The same protected native checkout for every candidate transition |
| Initialized submodule Update | Protected checkout in the child under its own write gate/index lock; no parent gitlink staging |
| Uninitialized submodule Update | Reuse its worktree-specific native gitdir through protected checkout, or publish an owned clone with separate administration and a `.git` link |
| LFS Pull and Track/Untrack | Protected extension checkout; Fetch remains object transfer only |
| Worktree Add/Move/Remove and Clone/Init | Owned directory artifacts; exclusive destination creation; removal retains the complete physical directory |
| Stage/Unstage, selected-line staging, ordinary Commit/Amend/Fixup, refs/config/signing | Existing native index/ref/config leases; no built-in working-file checkout |
| Status/history/diff/blame/signature inspection, Fetch/Push | Read-only inspection or metadata/object/ref transport; no built-in working-file checkout |
| Ignore proposals and automatic Bisect test commands | Ignore is an ordinary editor proposal. Explicit test programs remain user-authorized external programs, not Git checkout algorithms |

Document guards and post-write refresh match native filename identities, including
non-UTF-8 Unix names. Display text never selects a different file with the same
replacement-character spelling. Forms requiring a UTF-8 path reject an unsupported
selected name explicitly; dropping that name must not broaden the action's scope.

`GitProcess.write` refuses checkout-capable commands, including non-cached `rm`.
Callers must select protected checkout or the explicit owned-directory API.
Network commands likewise cannot invoke clone, submodule update or LFS pull via
the metadata-only transport entry point. This prevents a new workflow from
silently bypassing the publication contract.

Remote configuration, Push's upstream settings, branch settings, identity and
signing share one configuration transaction. It resolves symbolic aliases and
locks `<resolved-file>.lock`, preserving the aliases when replacing the physical
file. Before publication it rechecks the binding, file identity, bytes and access
policy; changed bindings, concurrent edits and foreign locks leave the original
and external changes intact. Each configuration input and candidate is bounded
to 1 MiB. Existing filesystem access attributes, including supported ACLs, are
retained; POSIX attributes are not required on other filesystems. New
configuration files use `0600` where supported.

Global identity uses `GIT_CONFIG_GLOBAL` when set, including relative paths
resolved from the selected worktree. Symbolic directory components are resolved
before `..`, matching native Git's file selection. It keeps the same symbolic-target locking
and access-policy checks as other configuration writes.

Local write callbacks share the operation's original write deadline through
transfers, validation and publication. A successful submodule clone/fetch does
not expire its publication context merely by exceeding the shorter read budget;
cancellation and the overall write deadline remain enforced.
Pull preparation starts its local read budget after the remote ref query, so a
successful transport does not consume the subsequent local validation budget.

Remote names are exact Git subsections, including dots, slashes and case.
`origin` and `origin.backup` have independent local/inherited scopes, edits and
result checks. Moving unchanged values between scopes invalidates the captured
remote catalog before a write or transport begins.

Submodule administration is resolved through Git's `--git-path modules` for the
selected superproject worktree. A linked worktree never borrows the main
worktree's child gitdir. Review includes a retained, deinitialized store's
physical identity, refs, logical index, configuration and operation state.
Changed stores, foreign working-directory bindings, nested Git stores, links, locks, pending
recovery and staged/unresolved index entries refuse reattachment before checkout.
Clone and explicit-URL fetch keep the superproject as their working directory,
so native local-path, URL-alias and SSH resolution retain the same basis.
Fresh initialization publishes the child gitdir into that worktree's module
store and a `.git` file into the checkout; ordinary native `submodule deinit`
and subsequent initialization can reuse it. Gitdir/worktree bindings use relative
paths on the same filesystem root, so moving the complete superproject retains
the child checkout. The private source administration
remains in the operation's recovery directory.

## Protected native checkout

`GitNativeCheckout` captures indexed files, reviewed paths, ordinary untracked
inputs and effective local attributes. Git receives a private working directory
and a separate index. The live `index.lock` excludes concurrent cooperating
writers. Relative hook/attribute configuration is bound to its captured source
location; submodule recursion is disabled. Hooks receive the protected checkout,
not the live working directory. Unreviewed ignored build artifacts are not an
implicit input or write scope. Arbitrary configured programs and explicit Bisect
tests retain their own external effects; absolute paths in such programs are not
a filesystem sandbox.

Every candidate path, including a path absent at Review, is checked before any
file displacement. Displaced files are moved into recovery and checked again.
New files use exclusive creation. A concurrent replacement is retained either
at its live path or in the displaced artifacts; it is never rolled back over a
newer file. Directory/file transitions use the same complete-subtree admission
as stash and patch import. Native conflict results and index stages are published
without running the native command a second time.

Native refs/sequencer updates and multi-file publication are not atomic. Before
native execution, `tuink/checkout-pending` is flushed with the operation ID.
Successful complete file/index verification removes only that operation's marker.
Cancellation reconciles the actual native file result without replaying commands;
if reconciliation cannot complete, raw inputs/results and metadata remain in
recovery. Further application writes and successful result checks are refused
while the marker remains. A changed HEAD or exit status alone cannot clear it.
A refused private candidate clears its marker only if no live file publication
was attempted and the complete native metadata and original index bytes are
provably unchanged; such a refusal permits a fresh Review.

Directory creation retains its owned artifact and publishes files without
replacement. Clone receipts bind the complete published directory; Init receipts
bind the published `.git` administration and preserve unrelated existing files. Merely
finding another repository at the destination does not prove creation succeeded.
A cancelled/failed clone leaves the requested destination unpublished and retains
partial downloads in the reported sibling `.tuink-create-*` directory.
Worktree Remove first preserves the entire physical directory and unregisters
only an operation-owned missing path. Writes through already-open directory
handles therefore remain in `preserved-worktree/`, rather than being deleted by
native recursive removal. Move retains its complete owned source on publication
failure. Unsupported cross-filesystem directory displacement is refused.

Only the independently prepared executor's `VerifiedChange` can authorize
automatic stash cleanup. Native checkout/directory receipts cannot authorize it.

## State and authority

`GitChangeState` separates raw filesystem state from canonical Git state. A file
identity includes its kind, exact byte digest, native symlink target and executable
bit. Index identity includes every path and stage, mode, object ID, assume-unchanged,
skip-worktree and intent-to-add flags, and resolve-undo records for all saved
conflict stages. Cache timestamps and inode numbers are not logical index state;
the publication index refreshes them against the real worktree before replacement.
Refs include direct/symbolic identities and HEAD.

`GitPreparedChange` owns an independent gitdir, worktree, index and object store.
Native Git computes the candidate there. Original objects are read-only alternates.
Effective configuration and attributes are captured; configuration edits that the
recipe cannot publish are refused. Preparation does not run repository hooks.
Recipes declare writable refs and whether HEAD can change; undeclared effects
are refused during preparation, before any publication.
External clean/smudge filters and custom merge drivers are refused before status
or preview application can run them. The source is checked again before publication.

The executor publishes those prepared file/index/ref artifacts. It does not rerun
the merge or patch in the real repository. Only complete equality with the expected
state produces `VerifiedChange`, whose constructor is private. Stash removal needs
that capability and another verification immediately before cleanup. Successful
command exit, an applicable reverse patch, matching display text, and a caller's
boolean cannot authorize deletion.

Hooks run once during real publication. Hooks invoked by the prepared operation
disable automatic stash removal even if the observed result matches: their
effects need not be limited to the recorded paths. A modified result, conflict, cancellation, stale
input or uncertain outcome retains the stash and recovery data. Review displays
the hook restriction. Check result rechecks the recorded expected state.
The relevant hooks are `reference-transaction` when publishing refs,
`post-checkout` when changing HEAD, and `post-index-change` when publishing an
index. Other executable hooks remain part of environment validation but do not
disable cleanup. Explicit Drop runs none of these hooks: its prepared metadata
is published under native leases with hooks disabled.
Checkouts with `includeIf.onbranch` configuration and operations changing the
hook programs are refused during preparation: they can activate an unreviewed
program after HEAD or the working tree changes. The environment is checked again
before running hooks. Each hook absent at Review stays disabled even if another
process installs one concurrently.
Unchanged-result classification also compares the complete prepared input state,
including refs created before cancellation. Restore receipts bind the full index,
tracked file state, refs and environment, rather than only the restored file hash.

Directory/file replacements are admitted as complete subtrees before refs or
working files are changed. Every non-directory descendant must be a reviewed
file scheduled for displacement. Empty intermediate directories are removed
deepest first after displacement; unreviewed data, mount points and unwritable
directory parents refuse publication. Stash checkout and patch import share
this policy, including multiple nested directory levels and the reverse
file-to-directory transition.

The files ref backend has a separate prepared stash-reflog edit, generated by
native Git against the original raw reflog. Publication holds a native ref
transaction and packed-ref lock, compares complete original metadata bytes and
publishes the prepared metadata. This distinguishes entries with identical object
IDs and detects concurrent reflog appends. Unsupported ref backends are refused.
Publication also holds one native transaction verifying HEAD and its referent.
The prepared HEAD/reflog edit checks their full original bytes under that lease,
so a same-OID branch switch or a separately edited reflog cannot be overwritten.

## Recovery records

Before any file/index/ref mutation, an operation record is flushed below the
worktree's Git directory at `tuink/operations/<id>/`. Results report its URI.
For a linked worktree this is its private Git directory, not `.git` in the worktree.
The parent directory is private on POSIX systems. Records contain:

- `manifest.json`: operation phase, repository identities, before/expected HEAD
  and refs, and raw path bytes encoded as Base64;
- `before/`, `expected/` for the reviewed scope (all observed paths when hooks
  can run), and standalone `before.index` / `expected.index`;
- `index-objects.pack`: the canonical blobs needed by both indexes, including
  resolve-undo stages, independently of Git garbage collection;
- `displaced/`: actual files moved out during publication, mapped by the manifest;
- `saved-blobs/`: canonical base/index/working/untracked bytes for all saved stash
  changes, with paths and modes in the manifest, independent of subsequent GC;
- `metadata-before/` and `metadata-expected/`: exact stash ref/reflog/packed-ref
  bytes and explicit absence records when stash removal was prepared;
- `head-metadata-before/` and `head-metadata-expected/`: exact HEAD and HEAD reflog
  bytes when the operation switches branches.

The journal preserves saved data; it is not an archive of the entire commit
history. Stash blob bytes are canonical Git bytes and may differ from checkout
bytes; `before/` and `expected/` contain the raw filesystem versions. A symlink
artifact is itself a symlink, so copying it for recovery must preserve the link
rather than follow its target.

Publication across multiple files, index and refs is not atomic. A crash can leave
partial state. The executor deliberately does not roll back over newer external
edits. First preserve the current worktree and journal, then compare the manifest
with current files and refs. Recover an individual raw file by copying its mapped
artifact to a separate physical directory for inspection. Only replace a working
file after reviewing the difference. Before inspecting an index recovery, restore
its archived objects in the original repository (this only adds Git objects):

```sh
git unpack-objects -q < '/absolute/path/to/operation/index-objects.pack'
GIT_INDEX_FILE='/absolute/path/to/operation/before.index' git ls-files --stage
```

Older records without `index-objects.pack` rely on their objects still being in
the repository. Restoring the whole index replaces staged changes for every path.
Never copy HEAD, packed refs or
reflogs over a live repository without exclusive ownership and comparison with the
current metadata. There is no automatic journal replay or recovery UI yet.

Records are never automatically pruned. After inspecting a completed result and
preserving anything still needed, remove that operation's directory explicitly.
Do not delete interrupted/diverged records without recovering their data. A store
over 1 GiB or 100,000 filesystem entries refuses further prepared mutations until
obsolete records are reviewed and removed. Preparing an operation supports at most
10,000 paths, 32 MiB per file and 256 MiB each for raw file bytes and canonical
index recovery bytes. A filesystem must
support the required atomic moves, ordinary files/links and directory durability;
unsupported operations fail before mutation when journal creation cannot establish
durability. Displacement across worktree/gitdir filesystems and mount points is
refused before changing refs; use native Git for those layouts. These are explicit
admission limits, not truncated verification.

## Regression boundaries

Native differential tests cover stash merges with changed hunk context and
emulated symlinks with checkout conversions. Fault tests cover byte changes at
verification, identical-OID reflog appends, interruption after file publication,
loose/packed ref writer exclusion, rejected external programs, conflict stages,
semantic index flags and closed preparations. Boundary tests also exercise native
Git immediately after publication, canonical staged recovery after pruning,
resolve-undo edits, concurrent HEAD switches, changed HEAD reflogs and worktrees
on a different filesystem from their gitdir. Existing scoped-stash, patch,
restore and UI suites exercise the shared implementation.

Further local operations can migrate by supplying a bounded recipe and declaring
its complete write scope. Recipes that need configuration, sequencer metadata,
submodule effects or arbitrary external programs need explicit state models for
those effects before automatic cleanup can be enabled.

## Native and directory recovery records

Prepared-result manifests keep their exact `format: 1` contract. Protected native
checkout and worktree directory records use `format: 2` with
`protocol: native-checkout`; they are independent manual recovery records, not
historical readers or a migration of application recovery snapshots.
Native records retain `before/`, `expected/`, `displaced/`, `before.index` when
present, `before.raw.index` for original bytes, `native.index`, `expected.index`, and standalone `before-objects.pack`
and `expected-objects.pack`. Their manifest records raw paths as Base64,
root-relative artifact locations, original/result refs and HEAD, and exact
metadata snapshots under `metadata-before/` and `metadata-expected/`.
Operation metadata includes sequencer files, AM messages, refs and reflogs;
these are evidence for manual inspection, not automatic replay instructions.
Native input/result files and canonical index recovery each admit at most
512 MiB and 10,000 paths; metadata snapshots admit 64 MiB. The existing recovery
store quota applies. Index refresh after publication must preserve logical index
state and make the result immediately usable by native Git. Recovery indexes are
expanded to standalone files, including repositories using split index.

Worktree directory records retain `owned-worktree/` or `preserved-worktree/`.
Clone/Init use a private sibling record containing `destination.txt` and the
owned `repository/`; those downloads are retained after failure/cancellation.
Directory publication admits 10,000 entries and 512 MiB. No record is pruned
automatically. A preserved `.git` link is historical evidence, not an invitation
to operate on that copied directory as a live registered worktree.

Clone resolves its source from the application's working directory while its
absolute destination stays inside the operation-owned directory. Native Git
retains relative local paths, paths containing spaces, SSH syntax and configured
`url.*.insteadOf` aliases; publication still uses the reserved user destination.

Remove and Prune retire complete physical administration directories instead of
executing native recursive deletion. Remove retains both `preserved-worktree/`
and `preserved-administration/`; Prune retains each native dry-run target as
`preserved-administration-<n>/`. This includes submodule object databases,
deinitialized child repositories, private refs and metadata unknown to TUInk.
The selected registration must belong to this common repository, point back to
the selected worktree and remain unlocked. Retirement uses atomic moves on the
same filesystem. Late writes through open directory descriptors stay in the
preserved stores. The manual `format: 2` manifest adds `retiredDirectories`, an
array of original directory URIs and root-relative artifact names; an interrupted
retirement records `INTERRUPTED` and never deletes its artifacts. Native
`worktree remove`/`prune` writes cannot bypass this preservation policy.

Recovery links and `commondir` files can refer to their original locations.
Inspect a retained child object store with explicit paths, for example
`git --git-dir=/record/preserved-administration/modules/child --work-tree=/existing/folder show <commit>`.
Do not register a retained store or restore its pointers over live metadata
without first reviewing the complete current registration and repository state.

Directory publication uses a captured destination identity and access policy.
New destinations start private; existing Clone/Init destinations keep their root
access policy. Root and nested directory policies, owner/group, special Unix
mode bits, Java ACL/DOS attributes where supported, and Linux access/default ACLs
are captured and verified with file contents. Restrictive directory modes are
restored after their children, with the root last. Attribute failures retain
the owned copy and cannot produce a verified success. Access metadata admits
8 MiB. The shared `file-attributes-jvm` adapter also supplies document Save's
Linux ACL provider; its existing service and native substitution names remain
unchanged. Directory receipts frame paths, kinds, content hashes and access
policies separately, so a file's contents cannot impersonate another entry.

For an interrupted native checkout, preserve both the current worktree and the
reported operation directory first. Compare the manifest's before/expected paths,
HEAD/refs, operation metadata and index with the actual state. Unpack the relevant
archived object pack before inspecting a standalone recovery index, as in the
prepared-record example above. Recover individual raw files to a separate physical
folder for comparison; do not copy metadata, refs or a whole index over a live
repository without exclusive ownership and review. After restoring a coherent
working tree/index/native operation state, remove that worktree's
`tuink/checkout-pending` marker explicitly and refresh the application. Removing
a marker alone does not recover files or validate a partially published result.
