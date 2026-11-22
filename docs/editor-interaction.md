# Контракт взаимодействия редактора

Контракт владения документами, представлениями и результатами фоновой работы
для Source, Markdown Preview и полей окна.

## Владельцы состояния

| Состояние | Единственный владелец | Доступ остальных компонентов |
|---|---|---|
| Исходный текст, revision, история и savepoint | Document backend через `EditorDocumentSession` | Document commands и согласованные snapshots |
| Логический cursor/selection Source | Editing view сессии | `ViewSnapshot`; изменение через `MoveTo`/`Select` и существующие document commands |
| Порядок presentations, группы, membership, selection | `EditorWorkspace` | Проекции единого реестра; UI не ведёт второй список |
| Preview semantic selection и visual affinity | Presentation state конкретного Preview | Общий interaction controller вычисляет переход по переданному состоянию |
| Viewport и preferred visual column | Состояние frontend view | Geometry/content adapters; без второй копии логического cursor Source |
| Текст, cursor и выделение поля | Существующий widget state поля | Общий field dispatcher и placements |
| Focus и presentation-local modal state | `TabUiState` адресуемого представления | Focus scope и подготовленные placements |
| Quit confirmation и startup recovery | Окно приложения | Общие workflow и window-modal scope |
| Pointer capture | `WindowPointerCapture` и widget capture manager | Стабильный scope/target; актуальные placements передаются на событие |
| Parse/layout tasks, отмена и bounded caches | Preview service и владельцы принятых layout | Immutable results, identity/revision/generation/token validation |
| Save inspection, authorization, publication | `DocumentIoCoordinator` выбранного save subject | Detached tasks и receipts; UI применяет адресованные effects |
| Preferences | Общая модель настроек и существующий settings writer | Вычисленные параметры поверхности; focus/capabilities не записываются в профиль |

Операция адресует исходные document/presentation IDs и поколение.
Выбранная в момент завершения вкладка не становится её новым получателем.
Смена Source/Preview и открытие диалога не меняют владельца документа.

## Конечный результат маршрутизации

`WindowInput` — конечное решение о действии, адресованное `UiRecipient`.
Он находится в `terminal-ui`, поскольку описывает ввод конкретного frontend,
а не переносимую команду документного движка.

| Вариант | Данные | Единственное допустимое действие |
|---|---|---|
| `Consumed` | Нет исполняемых данных | Завершить обработку |
| `Command` | Исходный `CommandInvocation`, проверенный `RoutedCommand`, получатель | Выполнить семантическую команду |
| `Text` | Значение, признак paste и усечения, получатель | Передать текст соответствующему получателю |
| `Gesture` | Указатель с модификаторами либо смещение viewport, получатель | Передать жест соответствующему получателю |

Команда не хранит исходный клик, текст или клавишу. Преобразование выбранного
пункта меню сохраняет уже проверенный route без повторного dispatch.
Параметризованный `ActivateTab` сохраняется вместе с аргументами invocation.
Неизвестная, некорректная, недоступная или отклонённая команда завершает
обработку: её физическое происхождение не служит резервным способом ввода
в документ. Промежуточный `Unhandled` разрешён внутри router chain, но не
запускает повторную интерпретацию уже разрешённой команды.

Обычный текст сохраняет Unicode scalars. Paste остаётся отдельным намерением
внутри текстового варианта: сохраняются переводы строк и признак усечения.
Поле ввода адаптирует только полученный вариант в событие общего `TextField`;
исполняемого физического события рядом с командой не существует.
Alt+стрелки представляются смещением viewport, без передачи произвольной
непривязанной клавиши обработчику содержимого.

События resize/lifecycle обрабатываются до этой границы. Меню, диалоги,
pointer capture, команды и редактирование полей используют общие маршруты
с явными владельцами. Обработчик содержимого получает только разрешённое
намерение без пары физического события и команды.

Проверки контракта находятся в `WindowInputTest`,
`TerminalEditorInputRoutingTest` и `HelpHintsControllerTest`. Сквозные проверки
`PreviewMenuPointerIntegrationTest`, `EditorCommandRoutingIntegrationTest`,
`MarkdownPreviewSearchFieldIntegrationTest` и `DialogBehaviorIntegrationTest`
проверяют взаимодействие с существующими получателями.

`executeResolvedCommand` проверяет актуального получателя и capabilities для
всех семантических команд, включая параметризованные команды вкладок.
`CommandRegistry.accepts` выполняет side-effect-free preflight исходного
binding перед raw-переходом виджета. `invoke` проверяет актуальную регистрацию
и schema перед единственным вызовом handler. Исходные аргументы не стираются
контекстным search remap; owner intents выполняются после approval.

## Правила выбора получателя

Области образуют иерархию с существующими modal/focus policies:

1. Системное событие обрабатывает владелец lifecycle или геометрии окна.
2. Актуальный capture получает продолжение своего жеста, если его scope
   остаётся разрешённым текущей модальной политикой.
3. Активная модальная область, меню или focused control получает относящийся
   к ней ввод. Поглощённое событие не передаётся содержимому.
4. Команды окна и вкладок проходят общую policy; разрешённые переходы вкладок
   сохраняются согласно действующим dialog rules.
5. Поле получает редактирование и clipboard при focus в поле. Документ
   получает только разрешённые ему команды и жесты.

Открытие перекрывающей области, retirement получателя, отключение мыши
и смена presentation отменяют несовместимый capture. Существующие
`DialogCommandPolicy`, `ModalInputPolicy`, `WindowPointerCapture` и
`ControlCommandRouter` остаются исходной базой этих правил.

Ранний просмотр, Log и сохранённый поиск по частичной области готового файла
используют общий маршрут команд просмотра. Query text, clipboard, навигация
и жесты получают одного актуального получателя; открытые меню, диалоги и
поле проводника сохраняют свой focus. Вставка обрезанного terminal paste
не принимается как полный поисковый запрос. Текст документа в этих
представлениях остаётся только для чтения.

Операция открытия заканчивается при принятии готового документа. Если ранний
поиск ещё открыт, его представление принадлежит вкладке и сохраняет запрос,
область и выбранное совпадение без владельца загрузки. Его закрытие возвращает
готовый редактор; закрытие поиска в Log сохраняет Log. Готовность истории
не заменяет явное отключение Log и прежнюю проверку исходника.

## Общий текстовый механизм и политики адаптеров

Geometry port преобразует позиции содержимого в визуальные строки/колонки
и обратно. Source использует логические позиции исходника; Preview —
семантические offsets и отдельную visual affinity для двумерного содержимого.
Контроллер рассчитывает movement, selection, pan, page и reveal по этим
контрактам. Source применяет логическое изменение через session API.

Общий алгоритм сохраняет уже действующие политики: ручной pan Source
сохраняет логический cursor; pan Preview переносит visual caret вместе
с viewport, сохраняя semantic copy selection. Несколько строк формулы могут
соответствовать одному semantic offset. Page Source при выделении сохраняет
существующее правило панорамирования. Эти различия выражаются параметрами
и mappings адаптера, а не отдельными реализациями scroll/navigation.

Набор подготовленных строк и геометрия используются paint, hit testing
и interaction одного состояния. Обычные scroll/selection не повторяют parse,
layout или highlighting стабильного содержимого.

## Матрица обязательных сценариев

| Сценарий | Source | Live Preview | Frozen Preview |
|---|---|---|---|
| Общая команда через меню/клавиатуру | Один dispatch и общая capability policy | То же | То же |
| Редактирование содержимого | Session command при разрешённой mutation | Отказ без raw replay | Отказ без raw replay |
| Find и Save As | Общие editable fields | Те же controls поверх readonly content | Те же controls поверх readonly content |
| Scroll, drag, page, resize | Общий controller, Source geometry/policies | Общий controller, Preview geometry/policies | То же |
| Save | Актуальный buffer | Актуальный live buffer | Raw frozen snapshot |
| Ctrl+P | Показать Preview в паре или той же вкладке, перенести курсор | Показать Source и перенести курсор | Disk reopen либо существующий владелец ресурса |
| Закрытие Source | Пока открыт Preview, сохранить editing owner без запроса | Сохранить живой документ в оставшемся месте workspace | Независимый frozen subject не меняется |
| Закрытие последнего представления | Save/Discard/Cancel и retirement | То же для живого документа | Подтверждение только при собственных несохранённых правках |
| Поздний async result | Проверить адресата и версии | Дополнительно generation принятой связи | Результат старой live-связи отвергается |

Сочетания `ConfirmationShortcuts` различают выход и закрытие вкладки:

| Подтверждение | Save | Discard | Cancel |
|---|---|---|---|
| Выход из приложения | `Y`, `Ctrl+S` | `N`, `Ctrl+Q` | `Esc` |
| Закрытие изменённой вкладки | `Y`, `Ctrl+S` | `N` | `Esc`, `Ctrl+Q` |

При отсутствии принятой раскладки frozen snapshot берётся из исходника,
захваченного при создании Preview. Чужой dirty buffer при reopen сохраняется.
Недоступный файл и version conflict продолжают обрабатываться existing
storage protocol; автоматический Save в Save As не добавляется.

## Переносимая граница

`CommandInvocation`, document commands/results и registry уже нейтральны.
Каталог `TuinkCommand`, physical input, terminal geometry и widget focus
остаются терминальными там, где выражают действия конкретного frontend.
Переносимые сценарии приложения принимают смысловые решения и opaque
получателей, возвращая запросы действий для платформенного адаптера.

Android и desktop переиспользуют document/session/Markdown contracts
и общие use cases. Их measurement, drawing, IME, touch, clipboard, storage
и lifecycle подключаются собственными адаптерами. Нейтральный engine
не хранит терминальные клетки или пиксельную раскладку.

## Исполняемый маршрут окна

`handleInputPoll` вызывает `routeWindowInput`, затем `dispatchWindowInput`.
Нормальный ввод, захваченный указатель и разрешённый ввод под диалогом
попадают в единственный `dispatchContentInput`. `routeBlockingInput`
возвращает typed решение и не выполняет содержимое. Pointer placements
используют тот же content entry при первоначальном событии и capture.

Панель вкладок маршрутизируется один раз с window/local modal policy.
Confirmation widget выдаёт зарегистрированные команды Save/Discard/Cancel;
решение подтверждения не передаётся дополнительным nullable side channel
рядом с исходным событием или командой.

## Фокус и редактирование полей

`FieldInputDispatcher` выполняет clipboard, перевод approved commands
в TextField actions и admission текстового ввода у Source Find/Replace,
Save As, Open-location и Preview Find. Лимит Preview query — 4096 UTF-16
units; Source fields сохраняют существующее ограничение памятью виджета.
Disabled/unfocused field не получает clipboard или text mutation.

Видимость запроса и получатель клавиатуры разделены. Source и Preview
используют существующие `TabUiState.searchEditorFocused` и search focus manager.
Клик содержимого, клик поля и Tab/ShiftTab меняют фактического владельца;
запрос и matches сохраняются. Cursor и caret overlays получают immutable
проекцию того же focus: поле, содержимое либо скрытый caret под модальным
control. Query scope участвует в общем pointer capture.

Геометрическая eligibility поля и временная недоступность capture под
меню/диалогом разделены. Меню использует логический recipient исходного
поля, сохраняя его selection. Modal transition отменяет capture до смены
владельца. Старый общий `InputActionDispatcher.dispatch` удалён; Source
document dispatcher имеет только необходимый document context.

## Контракты текстовой поверхности

`render.surface.TextSurfaceGeometry<P>` описывает визуальную геометрию,
преобразование позиции и атомарные spans. `TextSurfaceContent<P>` задаёт
смысловые границы позиции. Identity/revision и copy остаются у существующих
session/presentation ports: горячий interaction controller не требует
полного String или нового универсального host interface.

`TextSurfaceInteraction` вычисляет navigation, target, hit, pan, page, clamp
и reveal; его состояние передаётся immutable значениями. `TextSurfacePointer`
владеет gesture state и возвращает selection/scroll/capture intents. Geometry
и placements заимствуются только на время вызова. Controller не удерживает
engine, Markdown-модель или application callbacks; ScrollInteraction/Scrollbar
и Unicode primitives переиспользуются из TUIframe.

Source и Preview сохраняют типы позиций и политики word selection, двумерной
visual affinity и page overlap. Политики представлены данными; алгоритмы
общие.

## Адаптер проекции Markdown

`MarkdownTextSurface` предоставляет geometry и semantic boundary port поверх
принятого layout и существующего bounded MarkdownGeometry. Формулы/Mermaid
сохраняют many-rows-to-one-atom mapping и raw copy semantics. Controller
использует ту же navigation/pointer state machine, что Source.

PreviewSelection хранит semantic selection и visual affinity и применяет
результаты общего controller; старые move/pan/hit вычисления удалены.
MarkdownPreviewState применяет общие clamp/reveal/reflow/pointer результаты.

## Адаптеры Diff и исторического файла

`ReadOnlyTextSurface` предоставляет те же geometry/content ports для неизменяемых
строк без переноса. Метрики находятся в admitted `TerminalTextLayoutCache`,
видимые срезы рисуются через `PreparedRowCache`/`PreparedRowPainter`. При отказе
admission используется потоковый путь; геометрия курсора и мыши остается общей
с геометрией рисования. Табуляция использует настройку редактора.

`GitTextContent` отделяет текст файла и стороны Before/After от заголовков,
номеров строк, блоков изменений и пустых ячеек Parallel. `GitTextSelection`
хранит позиции внутри этой проекции и применяет `TextSurfaceInteraction`;
`GitTextTab` использует `TextSurfacePointer`, включая повторную прокрутку при
выделении у края. Выделение ограничено одним файлом и одной стороной Parallel.
Unified копирует показанные текстовые строки в порядке Diff. Исторический файл
сохраняет исходные окончания строк при копировании. Извлечение текста проходит
через clipboard admission, без создания editing document/session.

Find использует общие `SearchMatcher`, `SearchOptions`, `SearchBarView` и
`SearchInputRouter`. Область — текст развернутых Diff, включая контекст и обе
стороны Parallel, либо полный захваченный исторический файл. Имена файлов также
доступны для навигации по списку, включая свернутые элементы; служебный chrome
исключен, содержимое свернутых файлов не загружается ради поиска. Результаты
имен выбирают заголовок файла, текстовые результаты содержат файл, сторону
и диапазон исходного текста; навигация проходит каждое вхождение и раскрывает
его по горизонтали. Рабочий бюджет ограничен, первые 10 000 результатов имеют
явную отметку лимита. При изменении запроса/параметров/проекции старые результаты
сбрасываются; ошибка поиска не меняет принятый текст или буфер обмена.

Ctrl+P переносит курсор в обе стороны при каждом переключении. Перенос
выделенного диапазона пока не включён: его можно точно поддержать для
literal spans с проверкой совпадения raw и semantic текста и разным смещением
границ у Markdown-разделителей. Wrap не мешает такой карте; code, формулы,
Mermaid, переходы между ячейками и некоторые переносы строк требуют отказа
от приблизительного выделения. Отдельный перенос диапазона должен проверять
document/revision, направление anchor/caret и принятый layout; глобальный
поиск похожего текста не нужен.
Query flag назван `searchVisible`: он описывает наличие строки, а focus
по-прежнему принадлежит существующему TabUiState/focus manager.

## Общие текст окна и параметры подсветки

Source rasterizer и Preview renderer вызывают `WindowTextPainter` для
заголовка, status, многострочного prompt и notification. Unicode clipping,
widget tab stops, палитра и размещение этих строк имеют одну реализацию.
Source/Preview frame constructors используют общую проверку prompt ownership.

`PresentationSyntaxPolicy` вычисляет Source availability/master/code-provider
options и независимый Preview color capability. Builder, language factory,
menu capabilities и Preview painter используют готовые решения. Master
Source syntax не пересоздаёт language provider. Policy сохраняет принятую
матрицу предпочтений и существующий settings writer. Клик encoding/EOL
в status вызывает тот же semantic command entry, что клавиатура.

## Переносимый сценарий закрытия

`editor-session.application.ApplicationCloseWorkflow` владеет решениями
close/cancel/confirm/save/wait/timeout. Получатель и операция представлены
opaque типами; завершение сверяется по identity операции. Frontend передаёт
монотонное время и смысловой выбор Save/Discard/Cancel, выполняет effects
и отображает прежние widgets. В workflow нет terminal events, окна, worker
или platform storage.

Открытие, сохранение и lifetime остаются у существующих workspace и
DocumentIoCoordinator; новый сценарий координирует их без второго реестра.
Тот же workflow используется терминальным контроллером, headless session/storage
тестом и внешним Java 17 API-потребителем.

## Lifetime и горячий путь

Interaction controllers не удерживают geometry/layout: pointer сохраняет
только gesture state и семантическую позицию последнего клика. Source positions
не содержат ссылок на engine. Принятый Preview владеет bounded geometry; при
suspend/close/reflow освобождает selection index, geometry, task consumer
и соответствующие leases. Активные frame handles удерживают свою фактическую
плату до закрытия, независимо от eviction.

Parse cache ключуется document identity/revision, работа layout — тем же
ключом и шириной. Geometry получает отдельную producer identity, revision
и bounded row caches; raster keys включают параметры текста и style.
Cache admission refusal использует streaming geometry с теми же смысловыми
границами, не запускает повторную неудачную подготовку каждый кадр.

Навигация и pan используют принятый result; parse/layout/code highlighting
подготавливаются worker только при изменении зависимостей. Narrow source
vertical pan не строит индекс ширин невидимых строк. Владение ресурсами и
устаревшими завершениями проверяется существующими lifecycle/paired/async
тестами; dependency tests закрепляют общие production consumers.

## Общий контракт переноса объектов TUIframe

`libs/tuiframe/core` владеет `PointerDragPolicy`: перенос файлов,
выделенных фрагментов текста, заголовков палитр и вкладок использует одно правило.
Левую кнопку удерживают в исходной терминальной ячейке 500 мс; после этого
движение начинает перенос. Движение хотя бы на одну ячейку до окончания
задержки отменяет возможность переноса для всего текущего нажатия. Возврат
курсора и дополнительное ожидание не восстанавливают её: нужно новое нажатие.
Само неподвижное удержание не начинает перенос. Выделение и изменение размеров
работают сразу и не используют эту задержку.

`PointerDragPolicy.Gesture` хранит только исходную ячейку, монотонное время
нажатия и фазу. Потребители вызывают `move` при движении, `tick` при наступлении
срока и включают `nanosUntilWakeup` в общий deadline окна. Время задаёт вызывающий
код, поэтому проверки граничных значений обходятся без ожидания. Доставку
drag/release вне исходного элемента и отмену при клавиатурном вводе, новом
нажатии, resize, скрытии или смене поверхности обеспечивает `PointerCaptureManager`.
После раннего движения доставка до отпускания может сохраняться, чтобы событие
не попало в другой контрол, но перенос для этого нажатия уже запрещён.

`ToolPalette` и `TabBarDrag` из `libs/tuiframe/widgets` используют тот же
`PointerDragPolicy.Gesture`: удержание в одной ячейке 500 мс, затем движение.
Раннее движение отменяет перестановку до отпускания, даже после возврата и
дополнительного ожидания. В Files/Search и Notes/Search действует одинаковый
контракт. Отключаемое свойство `reorderable` принадлежит экземплярам `ToolPalette`
и `TabBar`, по умолчанию включено и сохраняет обычные клики, сворачивание,
закрытие и изменение размеров. Глобальных настроек перестановки в приложении нет.

Общий `TabBarDrag<K>` использует стабильные идентификаторы вкладок, место вставки по опубликованной
геометрии `TabBar`, прокрутку у края каждые 100 мс и запрос перестановки после
отпускания. Смена порядка/состава вкладок или геометрии отменяет текущий жест;
обновление подписей и прокрутка допустимы. Приложение принимает новый viewport
и меняет порядок представлений по идентификатору, сохраняя активный документ,
состояние и связи Source/Preview.

## Единая опубликованная геометрия диалогов

`WindowChrome` готовит immutable `FrameComposition.Layers.blockingBounds`
из фактического picker/help/format placement или clipped inline prompt.
Source и Preview публикуют эти же Layers через `adoptChrome`; input, cursor
и attention читают готовую область. Отдельного `modalInputBounds` и пересчёта
геометрии в TerminalEditorApp больше нет. Frame constructors проверяют,
что bounds соответствуют placements того же кадра; форматный диалог входит
в тот же контракт.

`DocumentFormatPolicy` определяет разрешение по назначению операции, а не
только типу представления. OPEN доступен из Source/live/frozen и reading mode;
FORMAT требует редактируемый Source, REOPEN — Source. Button и semantic APPLY
используют одно решение; текущие busy/operation guards сохраняются.

## Поле и поисковая проекция Preview

Готовый Preview placement всегда сохраняет настоящий TextField.Placement
видимого запроса. Неизменяемый Focus QUERY/CONTENT/NONE — производное
от текущего владельца, а не отдельное состояние фокуса. Его задаёт оконная
подготовка; paint и cursor не выводят focus из наличия поля или caret.

Смысл Find Next разрешается после проверки исходной команды и до capability
gate: активные Enter/Ctrl+F не превращаются в запрещённое readonly editing.
Пустой запрос с body focus возвращает Ctrl+F в поле.

Preview использует существующий portable SearchMatcher над логическими
строками semantic projection. Общие SearchOptions наследуются при создании
пары и далее принадлежат TabUiState данного представления; allTabs остаётся
Source-only. Новый capped findAll останавливает сканирование без накопления
остальных результатов; одна операция делит nonlinear wildcard work budget
между всеми строками. Диапазоны переводятся в глобальные UTF-16 offsets.
Отказ поиска отделён от layout.error и не удерживает engine/model;
стабильные кадры не повторяют отклонённую работу.

## Общая поисковая палитра и переход

Files и Notes используют одну форму, статусы, results renderer и focus/input
machine. Files подключает Filters, Notes — Scope; per-mode query/options,
selection, disclosure и scroll не смешиваются. Query Down переводит фокус в
Results; Enter открывает результат, Left/Right меняют раскрытие, двойной щелчок
открывает hit или переключает группу. Popup перехватывает закрывающий ввод.

Search/Stop/Refresh, NOTICE_* и активное/неактивное SEARCH_* выделение общие.
Текущий match получает яркую роль только при фокусе Results; потеря фокуса
сохраняет спокойный фон строки и подчёркивание совпадений. Snippet выбирается
около текущего диапазона и рисует готовые ranges без повторного поиска.

Общий opener захватывает typed hit/version/query/options/intent и выбирает
Source/Preview по независимой настройке режима. Переход применяется после
admission/layout нужной версии и не отнимает фокус поздним callback.
Preview хранит цель поискового перехода отдельно от ручного copy selection и
локального Find. Последующий Ctrl+P переносит ту же цель; ручная навигация,
явный локальный Find или правка отзывают её. Это не общий перенос произвольного
выделения Source/Preview. Подробности — [ADR 0012](adr/0012-unified-search-and-result-navigation.md).

## Системный буфер обмена

Переносимый `ClipboardPort` описывает чтение и запись обычного текста.
Конкретный frontend выбирает адаптер и правила его выполнения: терминальный
`ProcessClipboard` вызывает desktop helpers вне потока ввода и рисования.
Engine, session, Markdown layout и виджеты не обращаются к ОС.

`EditorClipboard` остаётся общим внутренним буфером workspace. Его `revision`
меняется при публикации, включая повторное копирование того же текста.
Откат неподтверждённой команды восстанавливает текст и revision вместе;
пустые Copy/Cut не публикуются. Один `SystemClipboardController` наблюдает
успешные публикации редактора, Preview, source/TSV и всех полей после dispatch.
Он последовательно выполняет ограниченные по времени системные операции,
объединяет ожидающие записи и завершает их перед следующим чтением.

Ctrl+V читает системный текст, проверяет исходные presentation, modal, поле,
выделение и revision документа, затем повторно использует ту же команду Paste.
Импорт текста обновляет внутренний буфер без обратной записи в ОС. Пустая
строка отличается от недоступного clipboard: первая вставляет пустой текст,
второй сохраняет внутренний fallback. Terminal `PasteEvent` уже содержит текст
и не читает системный буфер повторно.

Пока чтение не завершено, ограниченная FIFO сохраняет порядок последующего
ввода. Очередь работает до raw routing, поскольку маршрутизаторы полей могут
редактировать их ещё до dispatch семантических команд. Между отложенными
событиями frontend подготавливает актуального владельца и новый кадр с
placements. Frame fence сохраняется также при переполнении FIFO. Закрытие
отзывает callbacks и права позднего receipt на вставку; worker хранит только
текст, платформенный порт и непрозрачный token операции.

Регрессии: `EditorClipboardTest`, `EditorEngineDocumentCommandTest`,
`SystemClipboardControllerTest`, `ProcessClipboardTest` и
`SystemClipboardIntegrationTest`. Сквозной сценарий
`verification/ui/clipboard.py` использует настоящий PTY и собственный helper,
не затрагивая системный буфер пользователя.

Опциональный `Right-click: copy/paste` разрешает получателя по текущим
`RoutedTarget`, clipped placements и общей геометрии текстовых viewport.
Сначала учитываются capture, mouse capability, modal policy и реальные
текстовые поля. Фокус меняется на найденного владельца без синтетического
левого клика, поэтому caret и выделение не перемещаются к указателю.
Затем выполняется обычный `EDIT_COPY` или `EDIT_PASTE`. Выделение снимается
только после подтверждённой clipboard publication; Source использует session
`Select(RESTORE, caret, null)`, поля и Preview — операции collapse, сохраняющие
caret, viewport и визуальную позицию. Отказ подготовки Copy или collapse
оставляет окно рабочим; история документа при Copy не меняется.

`MD copy as displayed` меняет только формат обычного Copy содержимого Preview.
И Ctrl+C, и ПКМ проходят через один обработчик, выбирающий semantic projection
или готовую раскладку с copy metadata. Схемы и формулы копируются символами;
структурные переводы строк и пробелы сохраняют геометрию. Soft wrap обычного
текста собирается обратно в логические строки. Экранный cell buffer, viewport,
скрытый редактор и повторный вызов math/Mermaid providers для этого не нужны.
Явные source/TSV actions и clipboard полей сохраняют собственные форматы.
Дополнительная удерживаемая metadata учитывается в том же layout budget;
буфер публикуется только после подготовки полного текста копирования.

## Доступность команд и оформление

Доступность команд описывает `ActiveSurface.availability`: разрешение и причина
отказа вместе. Меню и обработчик команды используют этот же результат.
Generic `MenuBar.Unavailable` сообщает о попытке активировать полностью видимый
неактивный пункт, сохраняя открытое меню и выбранную строку. Адаптер передаёт
попытку отдельно от обычного invocation; действие не выполняется. Причина
отображается существующим notification bar, как при вызове команды клавишами.
Обрезанные, скрытые пункты и разделители сохраняют прежние правила ввода.

`PresentationSyntaxPolicy` сохраняет независимость предпочтений Source и
возможностей терминального вывода. Тема «Monochrome» (`monochrome` в CLI и настройках)
использует полноценные стили в серой
гамме: синтаксис и уровни скобок доступны, ошибочные скобки инвертированы,
жирность и подчёркивание сохраняются. Явные нейтральные foreground не оставляют
терминалу сочетание `DEFAULT + bold`, которое может отображаться цветным.
Согласованная пара foreground/background документа сохраняет контраст независимо
от фонового цвета терминала; фон блоков кода Preview выделен отдельно.

`UiStyles.Palette` содержит три независимых immutable набора: `windows`,
`preview`, `syntax`. Первый задаёт controls и общие interaction overlays,
второй — роли Markdown и поверхности документа/кода, третий реализует
`SyntaxStyleResolver` и задаёт токены и скобки. Source и Preview получают один
syntax resolver. Форматы настроек не меняются; редактор пользовательских палитр
можно добавить поверх этих групп отдельно.

В Source bounded syntax cache удерживает семантические токены и одну лениво
разрешённую раскраску; лимит учитывает оба списка. Смена resolver обновляет
поколение визуальных стилей, сохраняя лексический контекст и факты о скобках.
В Preview prepared rows используют точную identity immutable палитры и режим
цветовых возможностей. Изменение оформления не вызывает повторного parsing,
layout или highlighting Markdown. DEFAULT-каналы наследуют стиль поверхности;
явные каналы токенов и interaction overlays сохраняют приоритет.

Терминальный backend поддерживает нейтральные RGB/ANSI-256 уровни с ANSI-16
fallback. Он не знает о теме «Monochrome» и Markdown. При `--no-color` поверхности документа
в Source и Preview используют default terminal body без фиксированного серого
фона; существующее монохромное выделение сохраняется.
