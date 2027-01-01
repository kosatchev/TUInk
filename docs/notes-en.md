# Notes

[Русский](notes.md)

## Open a vault

Choose **Notes → Folder → Open notes folder...** or turn the current working folder
into a vault with **Notes → Folder → Use current folder...**. Choose directories for
notes and attachments relative to the vault root. The defaults are `notes`
and `attachments`. TUInk saves the configuration in `.tuink/vault.json`.
It leaves damaged or unrecognized configurations intact.

**Notes** and **Note Search** appear when TUInk finds a configured vault
for the working folder or the active file's directory. It looks for the
nearest ancestor containing `.tuink/vault.json`, so opening a single file
is enough. Discovery leaves focus in the document and a hidden dock stays
hidden. Opening a notes folder explicitly moves focus to Notes.

With a working folder open, Files and File Search are available alongside
Notes. Git palettes appear for a repository. Notes stays with the working
folder even when you select an outside file. Without a working folder,
switching to a directory outside any vault removes the Notes palettes.
**Notes → Folder → Focus files** keeps your notes and documents open. It asks you
to choose a working folder first if you have none.

**Notes → Options → Expand Notes automatically** sets `automatic` in `.tuink/vault.json`.
You can also change it in **Notes → Folder → Folder settings...**. It controls the initial
state of the overview until you explicitly expand or collapse that palette.
Your saved choice takes precedence. Note Search starts collapsed and opens
when you request a search.

## Open and switch views

Under **Notes → Markdown opening**, **Open in Preview** selects Preview
when you open a note, and **Open both tabs** keeps Source and Preview open
together. With just the first option enabled, Preview opens alone. Press
`Ctrl+P` to see Source. The same options in Settings apply independently
to ordinary files. Changing either preference leaves existing tabs open.
Creating a note or editing properties always uses Source.

Search results use the same opening mechanism as Files, with the Notes
preferences for the initial view and tab pair. Unsaved text takes priority
over the disk copy.

**Replace tab on Ctrl+P** switches views in place, keeping the editable
document and its undo history. Settings has a separate switch for ordinary
files. **Open both tabs** controls the initial opening. Each `Ctrl+P` maps
the cursor between Source and [Markdown Preview](markdown-preview-en.md)
in either direction. Edits survive closing either view. TUInk asks about
unsaved changes when you close the last view.

## Browse and organize

The left panel lists **All notes**, **Favorite**, **Tags** and **Trash**.
Tags are case-sensitive and use `/` for hierarchy. A parent includes notes
with child tags. Each note counts once even if several tags match.
Trash takes precedence over Favorite and the regular groups.

| Key or command | Action |
| --- | --- |
| `Ctrl+N` | Open the new note form from Notes, Note Search or an open note |
| **Notes → Focus notes overview** | Focus the overview |
| **Notes → Find in notes...** | Search the selected group |
| `Ctrl+E` / `Ctrl+Shift+F` | Focus Files / File Search |
| `Ctrl+F` | Find in the current document |
| `Ctrl+S` | Save from Source or the selected Preview |
| `Ctrl+B` | Show or hide the palettes |
| `Ctrl+P` | Switch between Source and Markdown Preview |

Notes uses the first available title in this order.

1. A nonempty YAML `title`.
2. The first H1 recognized by the shared Markdown parser outside code
   blocks and HTML comments. It checks up to 2,000,000 UTF-16 code units
   and up to 65,536 per line.
3. The file name if no heading can be confirmed within those bounds.

Sort by title, creation date or modification date in either direction.
When YAML has no modification date, the list identifies the date taken
from the filesystem.

## Edit properties and save

**Note properties**, Favorite, Trash and Restore check the revision and
edit ordinary Source text. TUInk opens Source first for a closed note.
Use Undo to revert the change and Save to write it to disk. Unknown YAML
fields, comments and body text survive the edit. Fix invalid metadata
in Source. You can still save it manually with a warning.

Automatic changes require a block-style YAML mapping. A flow mapping
(`{title: ...}`), even after comments or an explicit YAML tag, stays
readable and manually editable. TUInk also disables automatic changes
with a warning for anchors and aliases. Before applying an edit, TUInk
parses the result again, checks every field including unknown ones and
verifies the body except for a heading you asked to rename. A matching
H1 gets a Markdown-escaped literal title. TUInk checks that the heading
still renders that title, including for an underlined Setext H1. If this
validation fails on save, TUInk skips the automatic date change, warns
you and saves your original text.

For a new note, `created` and `modified` stay equal until file creation
succeeds. TUInk refuses to overwrite a name collision. Markdown escaping
keeps even `###` and `<!-- draft -->` visible as the literal H1 title.

Saving a modified live Source updates `modified` as a separate undoable
edit. Save As, encoding selection and overwrite confirmation reuse that
timestamp. A failed or cancelled save leaves the text and date in the
draft. Saving an unchanged note leaves the YAML dates alone.

Notes Preview hides frontmatter but retains coordinates in the complete
Source. A frozen Preview keeps a full raw snapshot. Save and Save As
from that snapshot leave dates alone and create no hidden Source.

## Search notes

Note Search shares [File Search](project-search.md) controls, status,
selection and keyboard navigation. Choose Strict, Wildcard or Regex,
toggle Aa and Word, and use Search, Stop or Refresh. The search includes
unsaved Source edits and checks the computed title and Markdown body.
Other YAML fields and attachment contents are excluded. Results for both
parts of a note appear in one group.

**Settings → Search...** controls automatic search and the result limit.
File masks, ignore rules, hidden files and encoding apply only to Files.
Automatic search waits for a 200 ms pause. Otherwise press Enter or Search.
Changing the scope immediately withdraws old results and follows the same
policy. The status identifies stopped, stale, incomplete and limited
results. Open **Skipped** for reasons.

- **BODY** opens the verified range in your chosen Source or Preview.
  Preview highlights an exact range only when the map matches the current
  revision. Hidden syntax gets a position and an explanation.
- **TITLE** highlights the title in the results and opens the start of
  the body with a message. The decoded YAML title or file name may have
  no literal range in the body.
- `Ctrl+P` carries the target across views until you navigate manually
  or edit. Local `Ctrl+F` stays independent.

In **Scope**, select any number of groups and tags. A note in several
selected groups appears once. An empty selection searches nothing.
Include Trash explicitly to search it. Click, Enter or Space toggles a
choice and keeps the list open. Left, Esc or an outside click closes it.
Choosing a group in the overview sets a single search scope. Subsequent
changes in Scope affect search alone.

## Attachments, deletion and limits

Adding an attachment copies the file and refuses to overwrite an existing
one. The form lets you open it, insert a Markdown link or remove its name
from metadata. Removing the name leaves the file and existing links in
place. Linux uses `xdg-open` to open files externally.

Permanent deletion requires a separate confirmation in Trash. Save or
discard any unsaved edits first.

The catalog lives in memory. Use **Refresh notes** after adding or removing
files externally. TUInk creates no extra watcher or on-disk index. A scan
covers at most 20,000 entries, 64 levels, 32 MiB per file and 512 MiB in
total. Metadata is limited to 4 Mi UTF-16 code units and frontmatter to
64 Ki UTF-16 code units. Scans skip symlinks, hidden files and the attachment
directory. Tags support 64 levels. The canonical vault path must contain
no symlink components.
