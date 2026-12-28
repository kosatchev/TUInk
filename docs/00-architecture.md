# 00 Архитектура TUInk

TUInk объединяет переносимый движок редактирования, независимый терминальный
набор TUIframe и приложение с поддержкой Markdown. Модули сгруппированы по
владельцу в `libs/`, `apps/` и `verification/`; стабильные Gradle project paths
заданы в `settings.gradle`. [Карта репозитория](../README.md#repository-layout)
сопоставляет эти имена с физическими каталогами.

Будущие извлечения для Desktop, Notes, Git и языковых возможностей описаны
в [плане развития модульной архитектуры](01-modular-architecture-development-plan.md).
Распределение ответственности ниже описывает текущую реализацию.

## Модули и зависимости

| Группа | Ответственность |
|---|---|
| `unicode-text` | Независимые Unicode/grapheme primitives и границы слов |
| `editor-contract` | Документные snapshots, команды, storage и provider ports |
| `core` | Текст, история, поиск, применение языковых отношений отступов и версионных правок |
| `language-modules` | Реестр, лексеры, подсветка, роли отступов, анализ преобладающего стиля, ограничения преобразований и навигация одного документа, Java 17 |
| `editor-search-text` | Общий matcher, Unicode ranges, вычислительные лимиты и отмена |
| `project-search` | Переносимый поиск по источникам текста, события и полнота выдачи |
| `project-search-jvm` | Обход файлов, ignore-правила, потоковое чтение и кодировки |
| `project-git` | Java 17 repository/worktree snapshots, HEAD и точные байтовые имена |
| `project-git-jvm` | Обнаружение репозитория и ограниченные процессы системного Git |
| `notes` | Frontmatter, сохранные правки метаданных, группы и поиск по title/body; Java 17 |
| `notes-jvm` | Проверка vault-конфигурации, ограниченный каталог и файловые операции Notes |
| `file-operations-jvm` | Нейтральные файловые операции, receipts, история и порт системной корзины |
| `editor-session` | Документы, views, presentations, I/O и recovery coordination |
| `workbench` | Общие application workflows, workspace/Source/Preview, Notes, Git, Markdown semantics и frontend ports, Java 17 |
| `workbench-jvm` | Файловые receipts, external update, recovery persistence/lifecycle, Notes catalog, project search, Git/document coordination и desktop process providers |
| `editor-storage-jvm` | Файловая система, атомарная запись и Linux metadata |
| `editor-diff-jgit`, `highlight-regex` | Провайдер diff и совместимый экспорт подсветки из `language-modules` |
| `markdown-preview` | Immutable Markdown, Math и Mermaid models и provider ports |
| `markdown-commonmark`, `markdown-math`, `markdown-mermaid` | Парсеры и поддержанные поднаборы синтаксиса |
| `tuiframe-core`, `tuiframe-jline`, `tuiframe-widgets` | Terminal runtime, cells, text surfaces, geometry, input, presenter и widgets |
| `tuiframe-explorer` | Сканирование и терминальное файловое дерево, колонки и drag |
| `render` | Терминальная геометрия редактора и Markdown, подготовленные строки и render plans |
| `tui` | Терминальные окна, focus, input/команды, формы, настройки и подключение общих сценариев |
| `app` | CLI entry point, launchers и упаковка |

Зависимости направлены к контрактам и переносимым моделям. Engine и session
не зависят от терминала, Markdown или JVM filesystem adapter. CommonMark types
остаются внутри своего адаптера. TUIframe не знает документов, правил
редактирования и прикладных команд TUInk.

Общие `TextSurfaceGeometry`, `TextSurfaceContent`, `TextSurfaceInteraction`,
`TextSurfacePointer` и `ReadOnlyTextSurface` находятся в `tuiframe-core`.
Они принимают непрозрачные семантические позиции и существующие индексы геометрии;
Source и Markdown сохраняют собственные адаптеры. `unicode-text` поставляет общую
классификацию и границы слов для engine и терминальных компонентов. Единственная
новая зависимость TUIframe — этот независимый Unicode-модуль; engine не зависит
от TUIframe. Поиск, Undo, допуск копирования и публикация в clipboard остаются
за прежними владельцами. Двойной клик и перенос границ выделения целыми словами
используют общие `ClickTracker` и `WordSelection` без копии документа.

`UiSessionState` владеет сервисом файловых операций текущего поколения папки.
Explorer получает его при подключении; Notes использует тот же сервис без
терминального дерева. `ExplorerFileController.reconcile` вычисляет изменения
привязок по реальной квитанции на worker, окно принимает их через session даже
после смены папки. Эффекты прежней палитры требуют её актуального владельца.

`PaletteModel` хранит коллекцию палитр с постоянными ID. Files/Search и
Notes/Search имеют отдельное состояние расположения в пределах окна;
скрытие панели не закрывает каталог или поиск. Старый формат предпочтений
Files/Search сохранён.

По `Alt+G` к обоим режимам добавляется палитра Git с одним стабильным ID.
Её расположение и viewport сохраняются в текущем окне; Files/Search preferences
по-прежнему описывают взаимный порядок и размеры этих двух палитр. Каждый
разделитель дока имеет собственные state и pointer scope.

`dev.tuink.workbench.git.RepositoryCoordinator` владеет поколениями контекста,
одним worker и ограниченными замещаемыми запросами статуса и сравнения. Он не зависит от terminal controls,
focus, `Path` или mutable документов. `GitPanel` получает immutable observation;
окно передаёт рабочую папку и её поколение, отдельно вычисляя dirty-buffer overlay
из уже известных привязок. Shared repository directory, git directory worktree
и корень файлов различаются; рабочая папка может быть вложенной.

CLI-backend требует Git 2.31+, использует `--no-optional-locks` и porcelain v2
с NUL-разделителями, раздельно читает ограниченные stdout/stderr и поддерживает
отмену и общий deadline. Имя файла хранится в исходных байтах; подпись с
экранированными управляющими символами не становится путём операции.
`GitReadCoordinator` владеет замещением и отменой запросов Git, проверкой
захваченного repository context и освобождением неопубликованных prepared plans
на worker. TUI adapter `GitReadController` адресует ошибку форме, захваченной при запуске; закрытая или скрытая
форма передаёт её оконному уведомлению. Фоновый опрос Stash сохраняет собственную
политику без уведомлений, а сетевые адаптеры — скрытие credentials в диагностике.
`GitDialogs.State` хранит общий focus, размещение и статус; конкретный вариант
`GitDialogDrafts` владеет данными операции, её именованными полями и сбросом плана
при редактировании. Renderer адресует виджеты через `Target`, не переиспользуя
данные другой формы.

`GitOperationRouter` в модуле `:tui` направляет ввод, отмену и идентификатор
запущенной операции обработчику видимой формы. Для продолжения после Save
и получения результата он выбирает обработчик по исходному запросу.
Например, Stash и Rewrite могут запускаться из общей формы подтверждения.
Она получает результат первой, а обработчик операции завершает работу
даже после перехода пользователя в Details.

`GitOperationController` запоминает проект и вкладку при запуске операции.
При получении результата он проверяет контекст окна, обновляет представления
Git и передаёт исходный запрос на сверку открытых документов. Вызов Git
и повторную проверку результата выполняет `GitWriteWorkflow`.

`GitDocumentWorkflow` владеет ожиданием Save/Save copy перед Git-действием,
подготовкой Stage по квитанции Save и очередью обновления открытых документов
после записи. Квитанции документа собираются до проверки отменённых продолжений.
На время изменения рабочих файлов Git и последующей сверки вкладок окно
приостанавливает фоновые проверки наличия и содержимого файлов. Начатые ранее
проверки теряют силу, даже если привязка документа сохранилась. Открытый файл
может на короткое время исчезнуть при замене. Решение о переводе вкладки
в черновик принимается по состоянию пути после завершения операции.
Первый ответ на подготовленную запись запускает сверку документов один раз,
в том числе при неизвестном результате записи. Очередь чтения принадлежит
этой операции. Команда Check result уточняет результат в журнале Git,
сохраняя уже обновлённые документы и последующие правки пользователя.
Stage повторно проверяет HEAD, repository context, владельца и binding документа,
а также SHA-256 и размер сохранённых байтов. Закрытие окна отзывает позднюю
публикацию Stage и освобождает ожидающие prepared requests.
`GitDocumentImpact` задаёт область затронутых файлов: worktree, набор точных путей
или поддерево подмодуля; native Git bytes сохраняются при сопоставлении с bindings.
Обновление с диска требует прежнего binding и сохраняет появившиеся локальные
правки. `RepositoryOperationSession` продолжает владеть самой Git-записью,
её результатом, Stop и Check result.

Статус обновляется по `Alt+R`, после Save и каждые 30 секунд при видимой палитре.
Смена/закрытие папки отзывает старые ответы; paint, ввод текста и смена Notes
не запускают Git-команды. HEAD/index/disk не изменяют buffer dirty/savepoint.
`RepositoryComparison` захватывает стороны, HEAD/index/disk version, unified rows
и допустимые координаты Working tree. Backend читает Git blobs без diff/textconv
и clean-фильтров, применяя существующий bounded `JgitLineDiff`. Входы повторно
проверяются; ограничения текста и coalesced detail показываются явно.
`DiffTab` — самостоятельная projection без editing view/document owner. Его
адаптер использует общие text geometry, navigation/pointer и prepared-row
механизмы через `ReadOnlyTextSurface`; Find использует общий `SearchMatcher`
и read-only search controls. Copy/search/reveal используют
порты B2; Save и Undo принадлежат Source, а не сравнению.

`RepositoryBranches` описывает каталог local/remote-tracking refs, явно выбранный
режим tips/merge-base, список изменений двух commit trees и file comparison.
`GitBranchesPanel` (`Alt+K`) фильтрует сохранённый каталог и передаёт typed requests;
все виды foreground-запросов делят один замещаемый слот `RepositoryCoordinator`.
Каталог не отзывается при вводе фильтра; compare/file reply проверяют владельца,
intent, контекст и эпоху списка. Backend повторно проверяет repository/worktree,
HEAD (включая symbolic identity) и выбранный ref до и после чтения immutable OID.
Отсутствующая/неоднозначная merge base требует явного выбора tips.
`RepositoryDiff` объединяет поверхность saved-data и branch comparisons;
`UnifiedComparison` использует один ограниченный алгоритм и renderer. Tree Diff
не получает фиктивные index/disk versions или Source mapping. Его Source-порт
отсутствует; несохранённые документы и их Undo не участвуют в сравнении.

`ResourceRangeRequest` в workbench отделяет общий B4 admission от query/options поиска.
TUI `ResourceRangeOpenRequest` добавляет файловый адрес и authority конкретной функции.
Files/Notes Search поставляют оформление и Source/Preview policy; Diff —
immutable comparison version и явный Source presenter. Переходы проверяют
инициатора, intent, binding, документ и его text/recovery revision. Неоднозначная
позиция в dirty buffer отклоняется, его текст и история сохраняются.
`RepositoryHistory` задаёт страницы истории, commit files, Diff и исторические
версии. `GitHistoryTab` располагается в области документа; `GitRevisionTab`
хранит отдельный immutable blob subject. `GitTextTab` разделяет с `DiffTab`
render/input, Find, Copy и viewport, сохраняя разные subjects и операции.
Выбор строки использует отдельный B2 Activate-порт, не подменяя RevealSource.
Исторический файл не создаёт editing view, document binding, save или Undo owner.
Его путь служит подписью; открытый Source с этим путём не участвует в чтении.

История запрашивает до 200 записей на страницу (TUI использует 100) и хранит до
5000 коммитов. OID вершины, HEAD/ref и repository/worktree закреплены; страницы
также фиксируют digest shallow/graft boundaries и повторно проверяют его.
Commit files читают canonical parent headers с лимитом 128 KiB, отличая root
от отсутствующего shallow parent. Merge явно использует первого родителя.
Raw tree parser и bounded blob/unified renderer общие для branches и commits.
Глобальный foreground-слот координатора также обслуживает историю/версии;
публикация проверяет presentation identity, lifetime, intent, контекст и эпоху.
Смена root/закрытие owner отзывают операции; сохранённые исторические вкладки
остаются доступны для чтения, Find и Copy.

`TreeView.Decoration` — общие immutable badge/style данные без зависимости от Git.
`FileTreeView` и `Explorer` принимают готовую карту оформления, сохраняют opaque
entry identity, selection и viewport. Badge участвует в leading width/scroll,
trailing metadata остаётся закреплённой; selected/disabled styles имеют приоритет.
Изменение оформления сбрасывает только presentation cache и pointer capture.
Виджет получает decorations как данные и не вызывает Git/filesystem во время paint.

`GitTreeDecorations` адаптирует saved status к этой карте: XY index/disk у файлов,
сводные статусы потомков у папок, включая исчезнувшие пути и оба конца rename.
Несохранённые buffers не участвуют. Карта ограничена 50000 путями; неполный статус,
лимит и ошибки видимы в Files header, частичная сводка содержит `…`.
`physicalWorkingFolder` приходит из JVM status worker и связывает вложенный или
symlink root с lexical путями дерева. Raw Git bytes percent-encode в file URI;
display labels не становятся identity. Смена/закрытие root очищает оформление,
late status отзывается coordinator generation; видимый Files поддерживает опрос,
даже когда палитра Git свёрнута. Notes/pickers остаются независимыми.

Просмотр Git G1 завершён; операции записи — G2.

`NotesWorkbench` координирует vault, формы и обычные документные действия.
Каталог получает захваченные владельцем immutable Source snapshots и
дисковые записи; frozen Preview не подменяет live Source. Фоновое чтение
не обращается к mutable session. Каталог имеет собственный ограниченный
обработчик; поиск Files/Notes использует общую реализацию SearchCoordinator с
ограниченной очередью, отменой и отзывом поколений и один оконный SearchWorker. Для внешних изменений
состава используется явный Refresh без нового watcher или дискового индекса.
Правки свойств и автоматического `modified` проходят через `WorkspaceEdit`,
Undo, savepoint и recovery. Детали поведения описаны в [Notes](notes.md).

JVM-приложение использует Java 25. Переносимые editor и Markdown modules
сохраняют Java 17 API/bytecode; это само по себе не означает готовность
Android frontend. Библиотечные Java API пока внутренние и incubating.
Storage и installation formats имеют отдельную
[политику совместимости](compatibility.md).

## Владение документом и результатами работы

Mutable text, история и savepoint принадлежат document backend за
`EditorDocumentSession`. Views хранят независимые cursor и selection.
`EditorWorkspace` владеет одним реестром presentations, их порядком, группами
и выбранным представлением; frontend использует проекции этого реестра.

Source и Preview образуют связанные presentations. Preview получает immutable
snapshot, собственные selection и viewport. Пока открыто любое связанное
представление, живой документ сохраняет правки и Undo. При закрытии Source
оставшийся Preview становится адаптером того же editing owner в одном
видимом месте workspace; запрос сохранения относится к последнему представлению.
Независимое открытие только в Preview может использовать `FrozenDocumentSource`
с точным текстом, форматом и resource binding без создания editing session.
Последующие внешние Update имеют собственную историю frozen subject в текущем сеансе. Snapshot save использует тот же
`DocumentIoCoordinator`, что и живой документ, через `FrozenDocumentSession`.
Подробности описаны в [ADR владения парой](adr/0007-paired-markdown-presentations.md).
Правило последнего представления уточнено в [ADR переключения видов](adr/0011-markdown-view-switching-and-document-lifetime.md).

`WindowTab` описывает identity, generation и UI lifetime; документ необязателен
и доступен через отдельный `DocumentPresentation`. Общие команды используют
типизированные порты `PresentationCommands`: copy, search, save, export,
reveal source и history. `ActiveSurface` получает immutable capabilities этих
портов; обычная projection не считается Markdown Preview и не получает
редактирование или сохранение чужого документа. Source/live Preview сохраняют
документ, frozen Preview — свой subject; текстовая история и история внешних
Update снимка имеют разных владельцев. Файловая история остаётся у сервиса
операций; Git-действия подключаются своей подсистемой.

Адрес UI-команды включает presentation ID, generation, editing view при его
наличии и конкретное UI state. Перестановка вкладок сохраняет адрес; retirement
и rebind отзывают его. Команда содержимого для уже не выбранного представления
отклоняется; начатое I/O продолжает проверять собственного владельца и receipt.

Фоновая операция получает immutable input и явного владельца. Результат
проверяется по document/presentation identity, revision, generation и lifetime
до публикации. Выбранная в момент завершения вкладка не становится новым
получателем. Подготовка Save, inspection, overwrite approval и publication
имеют отдельные фазы; неопределённый исход сохраняет документ или снимок.

`WindowUiController` владеет модальным состоянием окна, адресами сохранения и
доставкой уведомлений presentation-владельцам. `DocumentFormatController`
координирует открытие, подтверждение и закрытие формы формата/кодировки;
`workbench.format.DocumentFormatWorkflow` владеет отменяемой подготовкой и
публикацией изменения документа; одноимённый TUI adapter захватывает поля формы. Окно подключает эти сценарии к chrome, picker и session.

Прикладной слой разделён на два Gradle-модуля. `workbench` использует Java 17
и переносимые editor/feature contracts. `workbench-jvm` использует Java 25 и
подключает filesystem providers. Оба модуля не зависят от терминальных controls,
rendering и launchers; `tui` собирает их с терминальными представлениями.

| Сценарий | Зафиксированный контракт | Ответственность frontend |
|---|---|---|
| Save/Close и Open/Reopen | `DocumentSaveWorkflow`, `SaveQuestion`, `SaveCloseWorkflow`, `DocumentOpenWorkflow`, `DocumentReopenWorkflow`, `ResourceRangeRequest` | Показ вопросов, выбор ресурса, focus и допуск текущего намерения |
| Format/Reopen | `workbench.format.DocumentFormatWorkflow`, `DocumentFormatSpec`, `Question`, `DocumentChangeLimitException` | Захват полей формы, busy state и подтверждение discard; отмена адресует только свою операцию |
| Workspace и Source/Preview | `WorkspaceWorkflow.Views`, `DocumentPreview`, `EditorWorkspace`, `ResourceLosses<R>` | Opaque attachment, состояние отображения, suspend/close view; реестр остаётся один |
| Worker/project lifetime | `DocumentIoController.Operation`, `SearchCoordinator`, `SearchWorker`, `ProjectContext<R>.Token` | Пробуждение event loop и сбор готовых результатов на owner thread |
| Файлы и внешние изменения | `FileOperationWorkflow.Outcome`, `ExternalChangeController.Outcome`, `ExternalDocumentWorkflow.Host` | Проверка живого владельца и эффекты принятого обновления в представлениях |
| Recovery | `RecoveryParticipant<C>`, `RecoveryParticipants<C>`, `RecoveryAutosaveService`, `PreparedRecoveryRestore` | Capture viewport/caret; writer получает подготовленный immutable checkpoint |
| Git и history | `RepositoryService`, `GitReadCoordinator`, `GitWriteWorkflow`, `GitPreparation`, `GitAuthenticationBroker`, `GitDocumentWorkflow.Host<P>`, `FileVersionComparison` provider ports | Формы/review, текущий UI intent, представление вопросов и диагностики |
| Git review/control | `GitMergeActions`, `GitStashActions`, `GitNetworkActions`, `GitRewriteActions`, `GitRecoveryActions`, `GitToolQueries`, `GitToolActions`, `GitWriteIntent` | Захват immutable запроса, отображение typed решения Prepare/Confirm/Write, owner-thread dirty/guard callbacks |
| Внешние приложения и clipboard | `ResourceOpener`, `ExternalTerminal.Launch`, `ClipboardPort`; JVM providers `XdgResourceOpener`, `LinuxTerminalLauncher`, `ProcessClipboard` | Выбор ресурса, scheduling, отображение результата и закрытие владельца |
| Notes/Search | `NoteGroups.Scope`, `NotesSaveWorkflow<S>`, `NotesDocumentWorkflow`, `NotesInventoryCoordinator`, `NotesCatalogController`, `NotesSearchController`, `ProjectSearchController.Port` | Панели и ввод; поиск получает detached inventory, metadata edit — точную ревизию |
| Markdown | `MarkdownSemanticService`, `MarkdownParser`, `MarkdownSemanticService.Retention` | Общий budget admission, терминальная либо графическая раскладка и подписки на результат |

Сохранение, Git write и файловые мутации сохраняют долговечный receipt при смене
формы; заменяемые чтения используют generation/identity fences. Подготовка Git
review захватывает значения формы на owner thread, а повторный review после Save
проверяет HEAD, target, scope и lease. Ответ аутентификации адресуется конкретному
challenge; отмена пробуждает ожидающий worker, завершение очищает retained ответы.

Общие Git actions проверяют соответствие просмотренного плана текущему запросу
до обращения к dirty callbacks. Merge проверяет index stages и fingerprint сохранённого
Result; Continue завершённого merge возвращает `CommitRequired`. Stash сохраняет
привязку к объекту при смещении selector и различает scope выбранного файла и всех
сохранённых изменений. Network определяет local remote, upstream и повторный review;
неуспешный Push with lease сохраняет просмотренный lease. Replay проверяет версию
показанной операции; Reflog допускает старую страницу только при сохранении уже
показанного префикса. TUI не выполняет эти проверки заново.

`GitReadCoordinator.OwnedResult` задаёт владение составными результатами подготовки:
после успешной публикации план принадлежит вызывающему коду, а при отмене или смене
репозитория coordinator вызывает `close()` на worker. Это не заменяет протокол
долговечных write receipts. `GitRewriteActions.Input` копирует steps до запуска worker;
редактируемые поля формы не читаются при подготовке в фоне.

`ExternalTerminal.prepare()` на owner создаёт одноразовый запрос с копией аргументов;
`Launch.open()` исполняется на worker. `cancel()`/`close()` отзывают также ещё не
начатый запрос и завершают процесс, появившийся после отмены во время запуска.
`ResourceOpener` принимает URI после проверки допустимости вложения. Linux providers
вызывают внешние программы с отдельными аргументами; frontend не создаёт процессы.
`ProcessClipboard` реализует существующий `ClipboardPort` с прежними лимитами и
fallback на локальный буфер приложения.

`WorkspaceWorkflow` использует единственный `EditorWorkspace`; `Views<P>` не
передаёт controls в общий код. `DocumentPreview` хранит live/frozen attachment,
presentation/group ID, generation и weak proof прочитанного снимка. Переходы
Source/Preview проверяются также отдельным headless attachment без TUI.

`MarkdownSemanticService` выполняет bounded чтение и маскирование Notes frontmatter
с сохранением координат, кэширует модели двух последних версий и освобождает их
через retention port. `MarkdownPreviewService` оставляет у frontend подписки,
ширину/symbols и терминальную раскладку; общего UI toolkit не появляется.

`WorkbenchBoundaryArchitectureTest` запрещает зависимости общих сценариев от TUI,
а переносимой части — от файловой системы и JVM adapters; TUI запрещены прямые
Git preparations и создание `ProcessBuilder`. Gradle проверяет
направление зависимостей, Java 17 variants и runtime closure. Эти Java API остаются
внутренними incubating contracts согласно [политике совместимости](compatibility.md).

Модуль `apps/tuink/workbench` не зависит от TUI, rendering или JVM storage.
`DocumentSaveWorkflow` принимает `DocumentSaveSubject`, стабильные view/presentation
ID и ресурсные handles; выдаёт `SaveQuestion` для target, overwrite, encoding и
закрытия. `SaveCloseWorkflow` владеет состоянием Close/Quit поверх переносимых
правил `ApplicationCloseWorkflow`. Живые документы и frozen subjects проходят
через общие решения; headless-проверки используют storage в памяти.
`NotesSaveWorkflow` готовит metadata до обычного Save. Выбор имени, файловые
проверки и оформление сообщений поступают через ограниченные порты.

TUI `SaveWorkflow` и `SnapshotSaveWorkflow` преобразуют общие вопросы в
терминальные диалоги. `WindowSaveController` и `SnapshotSaveController`
подключают I/O, адреса UI, focus и chrome. Готовый receipt принимается до проверки
срока ожидания; смена или закрытие presentation не отбрасывает результат записи
и не перенаправляет его уведомления другой вкладке. Единственный реестр
документов и представлений остаётся в `EditorWorkspace`.

`DocumentOpenWorkflow` решает, читать ресурс, активировать существующий view,
принять matching load или запросить явную кодировку. Повторная проверка alias
учитывает реально прочитанный ресурс. `DocumentReopenWorkflow` применяет
подготовленное чтение через session с проверкой discard approval, ревизий,
принадлежности view и конфликта владения ресурсом. Picker, directory navigation,
partial/log presentation и форматирование ошибок остаются в TUI.

`ResourceRangeRequest` захватывает immutable live snapshot или выполняет detached
disk read с проверкой версии. Прикладные правила допуска и reuse frozen source
общие для интерфейсов. Версии сравниваются через `ResourceVersion.contentFingerprint()`
либо собственное equality провайдера; тип JVM baseline в общий код не передаётся.
Frontend дополнительно проверяет workspace membership, presentation lifetime и
актуальность намерения, затем показывает Source или Preview.

`AvailableText` — immutable модель доступных логических строк и их identities.
`AvailableTextAssembly` сначала выбирает совместимые поколения и кодировки,
затем устанавливает границы head/tail и объединяет пересечения одной физической
строки. Сборка не читает provider и не копирует prefix; Find, selection и renderer
получают одну модель диапазонов.

`IndentationStructure` задаёт копируемый ограниченный контракт структурного
анализа. Shell, Python/YAML и языки со скобками имеют независимые состояния и
проверки завершённости; `LanguageIndentation` использует их общий результат для
отношений строк и выравнивания. Неопределённый синтаксис сохраняет прежние запреты
преобразования.

## Ввод и отрисовка

Decoder выдаёт физические события. Keymap, focus и command registry выбирают
единственное намерение и получателя: Command, Text, Gesture или Consumed.
После команды исходный клик или клавиша повторно не исполняются. Поля,
меню, модальные диалоги и pointer capture используют общие политики.
См. [контракт взаимодействия редактора](editor-interaction.md).

Source, Preview, Diff и исторические файлы используют общие text interaction, scrolling и prepared-row
primitives через собственные geometry/content adapters. Подготовленные строки
хранят стабильные текст и стили; selection, search и caret накладываются при
рисовании. Кэши учитывают удерживаемую память, включая данные, ещё принадлежащие
кадру после вытеснения. Отказ admission допускает ограниченный streaming path.

Terminal cells, ANSI, Unicode cell widths и window geometry остаются в
терминальных модулях. Portable models используют semantic styles и позиции
в zero-based UTF-16 offsets. Подробные решения находятся в [ADR](adr/).

## Дерево рабочей папки

`ProjectContext` принадлежит состоянию окна `UiSessionState` и владеет
единственным рабочим корнем и его поколением. Files и координатор Search
получают тот же контекст как зависимость. `SidebarState` размещает палитры
в одной области; создание и освобождение дерева, видимость, порядок и геометрия
палитр не открывают и не закрывают рабочую папку. Контекст меняется только
в оконных сценариях открытия, смены, закрытия папки и завершения окна.
Проводник сохраняет раскрытые каталоги, выбранную строку и прокрутку при смене
вкладки; состояние палитр включает порядок, размеры, раскрытие и подсказки.
Смена или закрытие корня не закрывает документы. В первой версии это состояние
живёт до завершения приложения. `FileTreeModel` наблюдает за корнем и раскрытыми
каталогами через filesystem notifications и обрабатывает их не чаще раза в секунду.
`Settings → Auto refresh explorer` включает наблюдение (по умолчанию включено);
при отключении остаются ручной Refresh и обновление после файловых операций.

Вкладка создаёт дерево выбора файла или папки при открытии диалога. Окно
разрешает наблюдение только активному диалогу. При смене вкладки, чтении
файла или запросе кодировки дерево сохраняет выбор и раскрытые каталоги,
а `FileTreeModel` закрывает `WatchService`. При возврате с включённым
автообновлением модель перечитывает каталоги и возобновляет наблюдение.
Если диалог больше не нужен, вкладка освобождает дерево. Проводник рабочей
папки управляет своим деревом независимо от диалога.

Поиск по проекту использует snapshots открытых Source и дисковые источники
через отдельный JVM-адаптер. Он не создаёт editing sessions для закрытых файлов
и не занимает worker сохранения. Пакеты результатов проходят ограниченную
очередь и проверку поколения. Координатор проверяет поколение рабочего
контекста до приёма progress, пакетов и завершения; открытие того же пути заново
также отзывает старый поиск. Проверка действует и перед выдачей поколения для
навигации. Переход проверяет версию источника и использует обычное открытие
документа и команды выделения.

Переносимый ProjectSearch выполняет поиск по предоставленным источникам,
включая типизированные LineRange и TITLE/BODY ProjectionRange. Notes предоставляет
проекции названия/тела, читая подтверждённую заметку один раз; собственного цикла
matcher/snippets/batches у Notes нет. Зависимость notes → project-search остаётся
в Java 17 и не образует цикл.

Общая реализация SearchCoordinator владеет выполнением, debounce, ограниченными
очередями, отменой и generation; отдельные состояния используют один оконный
SearchWorker. ProjectSearchController/NotesSearchController
адаптируют захват, принадлежность и версии источников; не создают второй executor.
ProjectSearchStateAdapter связывает owner-only controls с immutable Input/Observation.
ProjectSearchPanel/View/Presentation/Results — единая реализация состояния формы,
layout, paint, focus, навигации, статусов и выдачи обоих режимов. NotesSearchPanel
остаётся адаптером Scope, заголовков и typed hits. Экземпляры UI-состояния Files
и Notes отдельны; замена provider не смешивает запросы и результаты.

Открытие результата использует общий typed target и проверку query/options,
версии, binding, identity и intent. Выбор Source/Preview следует отдельным
настройкам Files/Notes, а live документ имеет приоритет над диском.
Диапазон Preview подтверждается source map той же версии и хранится отдельно
от copy selection и локального Find. См. [ADR 0012](adr/0012-unified-search-and-result-navigation.md).

Файловая mutation возвращает настоящий outcome даже после смены папки:
привязки захваченных документов обновляются по receipt. Обновление дерева,
фокуса, модальности и автоматическое открытие созданного файла допускаются
только для того же экземпляра файловых операций и подходящего режима палитры. См.
[ADR 0008](adr/0008-project-search.md),
[ADR 0009](adr/0009-modular-application-and-workbench.md) и
[руководство](project-search.md).

TUIframe предоставляет универсальные `TreeView`, `SplitPane` и `Splitter`.
`SplitPane` вычисляет непересекающиеся области и разделитель, а `Splitter`
возвращает типизированные изменения размера и gesture state через существующий
контракт pointer capture. Если минимальные размеры не помещаются, основная
область получает всё место; приложение сохраняет желаемую ширину панели.
Дерево знает плоские descriptors и операции навигации, но не `Path` или дисковые I/O.

`tuiframe-explorer` переиспользуется между picker и боковой панелью: он владеет
файловой моделью, безопасным отображением путей, фоновым сканированием и
ограниченными snapshots с проверкой generation. Профиль `READ_ONLY` разрешает
только просмотр и выбор; все popup-деревья TUInk используют его. Профиль
`MANAGE_FILES` включён только в боковой панели с закреплённым корнем. Запрет
изменений проверяется и общим сервисом операций, а не только доступностью меню.
CLI различает существующую папку и документ до входа в event loop.

Общий `PointerDragPolicy.Gesture` требует неподвижного удержания 500 мс для
заголовков палитр, вкладок, файлов, папок и выделенного текста. Раннее движение
отменяет перенос
до нового нажатия, даже после возврата на исходную позицию. После удержания
движение в `Explorer` включает
метку у указателя, подсветку назначения, раскрытие по hover и прокрутку у края.
До отпускания файловая система не меняется; допустимый drop создаёт одно
намерение Move. Pointer capture обеспечивает доставку за пределами строки;
Escape, смена поверхности и изменение геометрии отменяют жест.

Заголовки палитр и вкладок сохраняют тот же hold/never-rearm контракт;
отдельного мгновенного жеста перестановки нет. `ToolPalette` имеет отключаемое
свойство `reorderable` у экземпляра, а `TabBar` — у контейнера полосы вкладок.
По умолчанию оно включено. Свойство запрещает перестановку, включая команды
Move up/down палитры, сохраняя клики, закрытие, сворачивание и размеры.
Отключение отзывает активный жест через capture owner. Это API компонентов
TUIframe, без глобальных пользовательских флажков Settings в TUInk.

`ExplorerOperations` и `ExplorerFileService` выполняют изменения и ведут
ограниченную историю текущего экземпляра. Undo/Redo проверяют identity и занятые
назначения; Undo Create удаляет только тот же пустой объект. Copy публикует
проверенную копию с диска, сохраняя исходник и bindings открытых документов.
Undo Copy проверяет всё дерево копии, а Redo — исходник и подготовленную копию;
изменённые извне данные не удаляются и не подменяются. Снимки истории ограничены
по числу элементов; слишком большая копия завершается с предупреждением без Undo.
Удаление и перенос
в Linux system Trash не отменяются и обрывают предыдущую файловую историю.
Недоступная корзина не заменяется постоянным удалением. Адаптер TUInk отвечает
за фоновые задания и применение receipt к resource bindings открытых документов,
сохраняя текст и его отдельную Undo history. Успешный собственный Save обновляет
ожидаемую identity после атомарной замены файла для перемещений и переименований;
это не разрешает Undo Copy удалить сохранённые изменения.

Source и Preview получают выделенный прямоугольник основной области; rendering,
gutter, wrapping, курсор и mouse hit-testing используют эту же геометрию.
Фокус дерева отделён от фокуса документа: необработанный ввод дерева не должен
редактировать текст. Команды меню и клавиатуры используют общую маршрутизацию;
политики диалогов и захвата указателя остаются обязательными для обеих областей.
Ctrl+Z/Ctrl+Y выбирают файловую историю только при фокусе боковой панели;
явные команды меню Explorer не зависят от фокуса Source или Preview. Уведомления
об успешном файловом Undo/Redo принадлежат панели и отключаются настройкой.
Ошибки не скрываются этой настройкой.

Подтверждённое удаление открытого файла оставляет dirty draft без resource
binding. Приложение хранит предупреждение по identity документа и показывает
общий `NoticeBanner` под Source или связанным Preview до успешного сохранения
файла либо Dismiss. Обычное редактирование и recovery checkpoint его не снимают.
При активации, Refresh и после ошибки сохранения `ResourcePresenceObserver`
проверяет атрибуты файла. Если он или `ExternalFileObserver` обнаружил пропажу,
после возврата управления окну запускается ещё одна фоновая проверка атрибутов.
Она позволяет пережить короткое исчезновение пути при замене файла.
Возврат файла, отказ в доступе или неопределённый ответ сохраняют привязку.

`ObservedFile` фиксирует документ, привязку, поколение и путь на момент запроса.
`ExternalDocumentWorkflow` проверяет их перед переводом документа в черновик.
Результат принадлежит исходному документу даже после смены вкладки. Закрытый
или занятый документ и активный читатель лога защищены от такого перехода.
Явное повторное чтение, в том числе при сверке после Git, уже проверяет путь
и передаёт результат напрямую. Удаление через дерево файлов обрабатывается
по квитанции самой операции в `FileOperationWorkflow`.

Окно владеет `ExternalFileObserver`: для активного subject метаданные проверяются
примерно раз в секунду. При неизменившихся метаданных содержимое файлов до 32 MiB
проверяется примерно раз в пять секунд; для больших файлов интервал зависит
от размера и стоимости чтения, с верхней границей 30 минут. Активация и Refresh
запрашивают свежую проверку. Это периодические worker reads без OS filesystem watcher. Результат
содержит subject, ожидаемый binding, generation и fingerprint конкретной версии.
Успешный собственный Save обновляет baseline и не порождает ложное предупреждение.

`ExternalDocumentNotices` хранит нерешённую версию по identity документа.
Жёлтый `NoticeBanner` под Source или Preview содержит только подсказки: Update
через File → Update from disk (F1 → U), сохранение текущего текста через File →
Save (Ctrl+S). Уведомление остаётся до успешного reload или явного Save.
`ExternalChangeController` повторно читает файл на worker; binding и generation
защищают от принятия результата после локальных правок. По умолчанию чистый
subject обновляется автоматически; настройка отключает это для всех документов.
Frozen subject отдельно учитывает локальные правки сохранённого Preview.

Сохранение при внешнем конфликте сначала инспектирует текущую дисковую версию,
затем запрашивает явное подтверждение её уничтожения. `SaveAuthorization.Approved`
разрешает замену старого loaded baseline, сохраняя provider-owned ticket и все
проверки точной подтверждённой версии, включая гонки до публикации.
Owner-only `acceptExternal` меняет текст и формат одной Undo записью, сохраняя
прежнюю локальную историю и историческую разницу с первоначальным открытием.
Undo не откатывает принятый дисковый baseline. Live Preview разделяет решение
Source; frozen subject хранит свои внешние Undo/Redo, а несохранённый текст
участвует в close/quit и recovery.
Recovery использует текущую схему текста/формата/baseline; Undo и первоначальный
текст для исторического gutter после перезапуска не восстанавливаются.

## Проверки и границы поддержки

`./gradlew check` запускает module tests, dependency/architecture gates,
внешние Java 17 API consumers и проверки offline-документации.
Реальные keyboard, pointer, resize, history и recovery workflows проверяет
`./gradlew :app:uiRegressionTest`. Дополнительные Markdown и native probes
описаны в [руководстве по сборке](building.md),
[PTY-проверках](../verification/ui/README.md) и
[проверках переносимости](../verification/compatibility/android/README.md).

D8/R8 conversion и JVM consumers проверяют переносимые границы. Android ART,
UI, lifecycle и storage adapters требуют собственных проверок. Операции записи Git,
многокорневые workspaces и внешний plugin host пока не реализованы.
Полнота Mermaid/TeX ограничена [документированным поднабором](markdown-preview.md).
