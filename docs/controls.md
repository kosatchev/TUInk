# Shared terminal controls

`libs/tuiframe/widgets` owns interaction, geometry and default presentation for
controls. TUInk supplies labels, values, application actions and theme colors.
Source search, Markdown Preview, project search and project-search settings use
the same controls.

`tuiframe-core` also owns `surface/TextSurfaceGeometry`, `TextSurfaceContent`,
`TextSurfaceInteraction`, `TextSurfacePointer` and `ReadOnlyTextSurface`. These
provide multiline text geometry, navigation, pointer selection and bounded
prepared-row painting without an editing document. Applications supply their
source/projection adapters and retain text, Undo, clipboard admission and lifetime.
Markdown keeps its visual/semantic mapping and atomic formulas; Diff keeps its
file/side mapping and excludes gutters from text positions.

`ClickTracker` supplies the shared 450 ms double-click interval and cancellation
on keyboard input, scrolling or dragging. Text doubles select words; navigation
items retain their open/expand action. Source, Markdown, Diff and `TextField`
borrow their existing grapheme indexes for the same Unicode word-run policy.
The neutral policy lives in `unicode-text`; editor commands remain independent
of TUIframe. Double-click dragging extends by whole words in either direction.
`WordSelection` retains only bounded position ranges during that gesture, reusing
the current word while the pointer moves inside it rather than rescanning a long
word. Release and lifecycle cancellation retire the gesture.

| Widget | Contract |
|---|---|
| `TextField` | Inverse background across its entire allocation, including empty padding. Focus uses the theme accent; text selection contrasts with the input. A placeholder is presentation only. |
| `CheckButton` | Owner-controlled boolean value, a persistent check mark. Colors follow the same focus roles as an ordinary button. Activation emits the next boolean value; both states reserve the same width. |
| `DropDown<T>` | An ordinary button with a down arrow when closed; the open list inverts its own container's colors. Typed immutable choices, current value and retained popup interaction. Enter, Space, Down or Alt+Down opens the list. Arrows, Home/End and Page keys navigate; Enter/Space confirms. Esc, Tab and an outside press cancel without changing the value. |
| `ToolPalette` | Accented headers by default, single-click expansion and captured reorder gestures. The dots menu prefers the owner's body and avoids the header when space allows. A per-palette hint toggle and optional help row share the same component. |
| `PaletteDock` | Placement, minimum sizes, separators and space allocation for palettes. |
| `MenuBar<C>` | Native nested command menus, informational labels, semantic checkbox/radio indicators, retained parent selection and viewports, keyboard mnemonics, and captured scrollbars. |

`ControlStyles` defines default input, list selection and popup surfaces. `ACCENT`
is the common focused input/list role. Themes can explicitly
override `TEXT_FIELD*`, `BUTTON*` and `POPUP_BODY` / `POPUP_SELECTED` roles.
Buttons, check buttons and closed dropdowns share `BUTTON*` roles. A check mark
indicates a value, while only focus changes a button's colors.
Unfocused inputs are inverse by default. TUInk uses explicit dark-text/gray-background
colors in palettes and dialogs; empty padding has the same surface. Focus changes
the entire field to the theme accent. The exception
is an inline notification container: Find/Replace and Save As fields inherit the
ordinary colors of their respective message row until focused, when the field
inverts the row's colors. Text selection contrasts with that focused surface. A dropdown in
that same row still inverts its container when opened; inherited popup styles
from outer surfaces cannot replace its colors. Palette menus retain their own
popup roles. A checked value, keyboard focus and a highlighted menu row remain
distinguishable without color.

`TEXT_FIELD_PLACEHOLDER`, `TEXT_FIELD_PLACEHOLDER_FOCUSED` and
`TEXT_FIELD_PLACEHOLDER_DISABLED` control secondary, readable placeholder ink.
`ControlStyles.placeholder` retains the input's background and inversion, even
when a placeholder theme role supplies another surface. Focus leaves the example
visible until text is entered; it never becomes the value. Disabled inputs use
muted content and their labels are dimmed by the owner. They are skipped by focus
navigation; no additional “disabled” label is rendered. Placeholder visibility
uses the same empty-value condition in every enabled state.

The framework's default input inversion is a `CellStyle` attribute, encoded as
ANSI reverse video by the terminal presenter. TUInk's explicit neutral input
palette also guarantees its visible background when the parent surface or the
terminal's default colors differ. Semantic inversion remains available to themes
which use terminal-default colors; swapping two unspecified colors would not
provide contrast. The renderer resets
reverse video when writing a subsequent ordinary style.

## Command menus

TUInk orders the headings as File, Edit, View, Tabs, Explorer, Git, Notes,
Settings and Help. Existing function-key bindings retain their semantic targets.
Git is disabled without a repository; Notes keeps its folder-opening commands.
View owns presentation and palette layout, Settings owns application behavior,
and domain menus keep their file, repository or note operations.

`MenuBar.Submenu` uses a key unique among siblings. `MenuBar.State` retains the
parent keys, their selections and scroll positions, plus the active level.
Right, Enter or Space opens a readable enabled submenu; Left or Escape restores
its parent, and Escape at the root or Tab dismisses the menu. Home, End and Page
keys navigate the active level. Hover opens visible submenus; outside presses
close the menu without reaching document content. Each scrolling level uses the
shared scrollbar and pointer-capture contract.

`MenuBar.Label` displays informational text with the ordinary menu body style.
It has no command, receives no keyboard selection and cannot activate by pointer.
A clipped label does not prevent nearby readable actions from activating.

Popups prefer an adjacent column, including the left side when necessary. When
neither side fits, the active level replaces the parent and offers `‹ Back` when
space permits. Left and Escape also work on tiny frames. Resize retains the
logical path. A clipped label cannot activate until it becomes fully readable.

Labels contain no state markup. `Item.indicator` separately represents `[✓]` /
`[ ]` checkboxes and `(●)` / `( )` radio choices. Indicator columns align within
a popup; `›` marks its highlighted row independently of the selected value.
Shortcuts align at the right, and submenu rows use `▸`. Disabled entries remain
visible and cannot become the keyboard selection. `Item.keepOpen` lets a
consumer retain the native path after activation, as TUInk does for the three
Editor / Markdown / Diff checkboxes of each text-display feature.

## Placing and routing a dropdown

A window retains each `DropDown` instance, as it retains a `TextField`. It can
synchronize the selected value with `setValue`; setting the same value preserves
an open popup. A new layout is required after handling state-changing input.

Use `layout(anchor, viewport)` with the viewport of the containing surface, rather
than the toolbar's single row. The popup fits within that viewport and opens
above an anchor near the bottom. `PlacedPopup.paintPopup` is a separate overlay
pass after ordinary content; route input to an open popup before document or
toolbar targets. Outside presses are consumed while dismissing the popup.
`mapOutput` retains popup, cursor and pointer-capture capabilities.

TUInk dismisses local search popups on resize, hidden/blocked search controls and
surface switches. Application-specific search modes and encoding options live in
`ui/SearchControls`; the widgets depend on neither search services nor files.
Palette content, persistence and worker lifetime remain application-owned; see
[Tool palettes](tool-palettes.md).

## Palette headers and operations menus

`ControlStyles.paletteHeader` supplies an accent by default. Applications can
specialize `PALETTE_HEADER` and `PALETTE_HEADER_FOCUSED` through their theme;
normal headers remain distinct from ordinary body text.

`ToolPalette.layout(paletteBounds, viewport)` accepts the full owning palette,
including its body. The placement's interactive bounds still describe only the
header. The menu aligns inward from the dots and prefers the body. If it cannot
fit there, it uses the surrounding viewport below or above the header. A short
menu with keyboard/wheel scrolling takes priority over covering the header;
overlap is unavoidable only when no other viewport row is available.

## Palette hints and list selection

`ToolPalette` exposes **Hide hints / Show hints** as the last owner-controlled
menu action; End selects it even in a shortened menu.
`bodyLayout` reserves a help row only when the minimum content height still fits;
when hints are hidden, the row returns to the content. `BodyLayout.paintHint`
uses the same informational notice style in every palette. Applications supply
contextual help text and persist each palette's visibility preference.

`ListView` and `TreeView` share `ControlStyles.listSelection`: the selected row
uses the accent only while its list has focus. Focus on an input or palette
header, another palette or the document leaves an inverse selected row.

Primary search buttons use `BUTTON_PRIMARY` or `BUTTON_WARNING` for colored
text on the containing body. Their focused variant inverts that button surface;
Search, Stop and Refresh do not keep a filled background while unfocused.

## Moving objects with the mouse

`PointerDragPolicy` defines the shared stationary 500 ms hold for palette
headers, tabs, file drag/drop and optional selected-text moves. They use
its immutable `Gesture`. Movement before the deadline permanently cancels that
press. Returning to the starting cell or waiting longer cannot rearm it; releasing
and pressing again starts a fresh gesture. Holding alone only prepares the move;
subsequent motion starts dragging. Each terminal cell of movement counts.

Owners schedule `Gesture.nanosUntilWakeup(now)`
and call their tick method to prepare a stationary hold. The same transition also
works on the first motion event after the deadline, without a preceding timer tick.
Cancellation clears pending and active drags. Ordinary clicks, text selection,
disclosure clicks, scrollbars and resize handles keep their immediate interaction.

Palette headers and tabs retain this same hold/never-rearm contract;
there is no separate immediate reorder gesture. `ToolPalette` exposes a
per-instance `reorderable` capability and `TabBar` exposes it for its whole
container, enabled by default. `TabBarDrag` honors the placed capability
throughout a gesture. Disabling it cancels movement and retains ordinary
clicks, close buttons, menus and sizing. Palette Move up/down commands obey
the same capability. The owner retains the order and commits a drop only
after validating the current presentation identities. These are reusable
component/container properties, not global Settings controls in TUInk.

`MultiSelectDropDown<T>` retains a set of checked options and emits immutable
selection snapshots to its owner. Pointer clicks, Enter and Space toggle an
option without closing the popup; Left, Escape and an outside click dismiss it.
Updating options preserves checked values, highlighted identity and the open
popup. Single-value controls continue using `DropDown<T>`.

Selected-text moves require holding inside the existing range before motion.
A quick drag starts ordinary selection immediately. Source owns a captured
revision/range, renders a separate insertion cursor and cancels stale captures.
The editor engine composes original text ranges and separators without publishing
to the clipboard, committing one undoable command. Dropping inside that range,
outside content, or after cancellation leaves the document unchanged.

`TreeView.Item.rowPolicy` separates navigation depth from visual indentation.
Selectable nodes, continuation details and informational rows share the same
arrows, paging and scrollbar lifecycle. Keyboard navigation skips details and
notices; clicking a continuation selects its preceding node at the same depth.
Informational rows are inert. An indentation override lets a graph grow to the
left of a node's usual hierarchy level without changing its parent navigation.
Git Branches & Tags uses this shared tree, retaining its application-owned
history pages, single expanded source and colored graph. Prepared descriptors
are reused while only selection, scroll position or pointer capture changes.

Git background status polling and read/output budgets are in **Settings → Git →
Refresh / Limits**. **Refresh now** works even while the Git menu is unavailable.
**Capabilities...** opens a local diagnostic report with the common Find/Copy
commands. Manual refresh mode keeps discovery of new contexts and refresh after
an application's own write; it does not fetch remote data.

### Git: подготовка и Commit

При обновлении Git Changes выделение остаётся на выбранной строке сведений
о репозитории. Если строка исчезает, например после завершения Refresh,
выделение возвращается на Repository. Пробел на этих строках не меняет индекс.

В Git Changes Enter сворачивает группу или открывает Diff файла; в Unsaved —
переходит к открытому документу. Space выполняет Stage/Unstage только строки
файла из групп индекса/рабочего дерева. F8 → Actions for selection предлагает
Stage file..., Stage saved version и Unstage file для подходящей цели.
Dirty-документ получает явный выбор Save and stage / Stage saved version / Cancel.

F8 → Prepare changes содержит пакетные операции над сохранёнными версиями.
F8 → Commit... открывает состав индекса, Summary и Description. Tab/Shift+Tab
перемещают фокус; Enter в Description вставляет новую строку, Enter в списке
файлов открывает Diff. Закрытие и повторное открытие Commit сохраняет черновик
текущего рабочего дерева. Изменение HEAD/индекса требует Refresh. Details/Stop
используют тот же механизм операций, что и Current operation в F8.

### Git: фрагменты и версии

В полном Diff сохранённого файла F8 → Actions for selection / Prepare changes
предлагает Stage/Unstage current hunk и selected lines. Блок определяется
текстовым курсором; выбранные строки относятся к одному файлу и одной стороне.
В Unified диапазон с обоими знаками `+` и `-` неоднозначен: выберите одну сторону
или используйте Parallel. Копирование продолжает возвращать обычный текст.

Подтверждение показывает источник, цель и число изменяемых строк. Входные версии
проверяются до включения Continue и перед записью. Ограниченный Diff, неподдерживаемая
конверсия и устаревшие входы блокируют запись с объяснением.

Restore current hunk / selected lines изменяет рабочий файл и сохраняет Index.
Restore working file из Index/HEAD/исторической версии заменяет файл целиком.
Dirty-документ, включая сохранённый в памяти Source, требует Save / Save copy /
Cancel. После записи используются обычное обновление документов и Undo.
Use version in editor меняет Buffer/Undo без сохранения; BOM и окончания строк
отменяются вместе с текстом. Действие доступно через Actions и File → History
version actions; локальные версии доступны и вне Git. Если рабочий файл отсутствует
и открытого документа нет, версия открывается как несохранённый Source.

### Git: ветки и теги

F8 → Branch and tag actions требует Git 2.36+ и фиксирует выбранный ref/OID. Enter на ветке
раскрывает граф; Switch остаётся отдельным действием. New branch предлагает
Switch after creation, Delete local branch — отдельный Force delete.
Занятые ветки сначала освобождаются в соответствующем worktree.
Set upstream выбирает remote-tracking ref в общем dropdown; Clear upstream
убирает настройку. Fetch и удаление на сервере не выполняются неявно.

Перед Switch диалог перечисляет dirty-документы и предлагает Save / Save
copy... / Cancel. Save copy использует Save As и привязывает документ к копии.
Исход и ошибки Git видны в общем уведомлении и Current operation.

### Git: Merge и конфликты

F8 → Merge & conflicts → Merge... запрашивает входящий ref/commit. Review
показывает точный OID и затронутые пути; настоящий Merge останавливается перед
обычным Commit. Pull (Merge) выбирается явно в Remote.

Conflicts открывает список неразрешённых файлов. Enter показывает Current и
Incoming над редактируемым Result; Base открывается отдельно. Result использует
обычный Source с его поиском, копированием, выделением слов, Undo и Save.
Previous/Next block и Use current/incoming/both находятся в том же меню F8;
both сохраняет сначала текущий, затем входящий текст. Merge layout выбирает
Auto / Side by side / Stacked независимо от режима Diff.

Save Result сохраняет файл; Mark saved Result resolved... после отдельного
подтверждения помещает сохранённый текст в индекс. Для файловых конфликтов
доступны явные Use current/incoming file and stage и Delete file and stage.
Подробности подтверждения прокручиваются; Save / Save copy... / Cancel остаются
доступны при длинном описании операции. Устаревшие данные требуют Refresh conflict.

Current operation → Inspect читает фактическое состояние Git, включая операции,
начатые вне TUInk. Continue / Skip / Abort зависят от её типа. Для Merge завершение
идёт через Commit merge..., для Stash-конфликта без владельца операции Continue
не выдумывается. При Rebase Current — уже перебазированное дерево HEAD/onto,
Incoming — переигрываемый коммит. Abort согласует dirty-документы через общее
решение Save / Save copy... / Cancel.
Create tag выбирает Lightweight / Annotated; аннотация вводится в общем
TextArea. Tag details доступен через Actions for selection. Delete local tag
удаляет только локальное имя. В тесном терминале используется стандартный
компактный диалог: его можно закрыть или увеличить окно для ввода параметров.

Settings → Git → Identity... предлагает Repository/Global и применяет имя/email
только по Apply. Cancel сохраняет Git config.

### Git: Stash

F8 → Stash → Stashes... открывает список; группа Stashes в Git Changes
сворачивается через Enter на заголовке. Enter на записи открывает разделы
Index / Working tree / Untracked в общем Diff. Доступны Unified / Parallel,
поиск, копирование и обычное выделение текста. Действия выбранной записи
доступны в Stash и Actions for selection; правый клик не требуется.

Create... предлагает Message, Scope, Include untracked и Keep index. Область
Selected file + saved index использует семантику Git: сохраняется также весь
подготовленный индекс, остальные рабочие файлы остаются на месте. Review
показывает зафиксированную цель и пути; смена параметров требует нового Review.
Ignored-файлы не включаются автоматически. Save / Save copy... / Cancel
согласуют несохранённые документы; новая копия не попадает в ожидающий Stash.

Apply... сохраняет запись; Restore index возвращает и подготовленное состояние.
Apply and drop... удаляет запись после успешного применения. При конфликте
запись сохраняется, а Conflicts открывает общий Result. Create branch from
stash... показывает исходный Base и имя новой ветки. Drop... удаляет только
подтверждённую запись, сохраняя рабочие файлы и индекс. OID и версия списка
проверяются заново перед записью; переместившаяся позиция не выбирает соседнюю цель.

Git Changes сохраняет контекст рабочей папки при открытии документа из другого
репозитория. Список и вкладка Stash сохраняют собственный репозиторий, включая
последующие Apply/Drop и повторное открытие списка.

### Git: перенос и перестройка истории

F8 → Replay history открывает Cherry-pick..., Revert..., Rebase... и
Interactive rebase.... Actions выбранного Git-коммита содержит Cherry-pick,
Revert и Rebase commits after this...; локальные версии сеанса не подставляются
вместо Git-коммита. Для merge-коммита нужно явно выбрать Mainline parent.

В Rebase задаются Upstream и Onto (пустой Onto означает Upstream). Серия с
merge-коммитами требует явного Flatten merges; сохранение структуры merges
остаётся отдельным будущим режимом. В интерактивном плане список идёт в порядке
исполнения. Tab переводит фокус в Action, где доступны Pick / Reword / Squash /
Fixup / Drop. Up/Down и Alt+↑/↓ переставляют выбранный коммит; Autosquash явно
перестраивает план по однозначным fixup!/squash! целям. Сообщения Reword/Squash
редактируются общим многострочным полем. При узком терминале показывается
стандартный компактный диалог, а сам план сохраняется.

Enter в поле источника строит/проверяет серию. Review перечитывает HEAD, refs,
операцию, индекс и сохранённые файлы; Start запускает только показанный план.
Несохранённые документы используют общие Save / Save copy / Cancel. Save не
подменяет необходимость подготовить чистые tracked-файлы или staged Result.

При конфликте используются F8 → Merge & conflicts → Conflicts..., обычный
редактор Result, Save и Mark saved Result resolved.... Затем F8 → Current
operation → Continue... позволяет проверить/изменить сообщение текущего шага.
Skip и Abort сохраняют собственную семантику Git; Stop останавливает процесс и
перечитывает фактическое состояние. Закрытие TUInk не выполняет Abort: нативные
Rebase/Cherry-pick/Revert и подготовленные сообщения Reword/Squash доступны
после следующего запуска. Внешнее завершение или смена целей отзывает старые
команды. Отказ hook/editor сохраняет черновик плана либо оставляет реальную
операцию для Continue/Skip/Abort, без сообщения о фиктивном успехе.

F8 → Remote → Pull (Rebase)... сначала выполняет разрешённый Fetch, затем
показывает полученную версию сервера и локальную серию. Это отдельный явный
режим; Fast-forward only остаётся отдельным выбором. Предварительный план
ограничен 200 коммитами и 5000 затронутыми путями, сообщения — 64 КиБ.

### Git: Reflog, Reset и Push с lease

F8 → Recover history → Reflog... открывает историю HEAD или указанного ref.
В строке видны время события, OID, описание и автор. Enter показывает коммит;
Actions for selection предлагает Compare to HEAD..., Create branch here... и
Reset to this commit.... Выбор всегда хранит OID, а не подвижный номер записи.
В конце списка Load older entries загружает ещё 200 записей, максимум 5000;
при изменении начала истории нужен Refresh. Поиск и копирование общие с другими
текстовыми просмотрами.

Reset HEAD... содержит Target и Mode: Soft / Mixed / Hard. До Reset нужно
выполнить Review; показано, что изменится в HEAD, Index и Working tree.
Soft сохраняет индекс и рабочие файлы, Mixed сохраняет рабочие файлы и Buffer/Undo.
Hard согласует несохранённые документы через Save / Save copy / Cancel и
перечитывает затронутые документы даже при выключенном auto-reload. Мешающие
untracked/ignored-пути не удаляются: операция отказывается до записи.

F8 → Remote → Push with lease... — отдельный расширенный режим. Review
показывает ожидаемый OID сервера и отправляемые/убираемые с ветки коммиты.
Fetch и отказ Push не обновляют ожидание; Refresh явно подготавливает новый
просмотр. При изменении серверного ref запись отклоняется. Обычный Push
сохраняет прежнее поведение без принудительной отправки.
