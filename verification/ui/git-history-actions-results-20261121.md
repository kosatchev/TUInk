# Приёмка G2.4 и M2: история и исправление коммитов

Статус на 2026-11-21: **G2.4 выполнен целиком, M2 пройдена**.

## Что реализовано

| Пункт | Поведение и подтверждение |
|---|---|
| G2.4.1 | Commit details в основной области: полное сообщение, автор/коммитер и даты, родители, refs и наличие подписи. Version details отличает локальный снимок с его идентичностью от Git-коммита. Обычные Find, выделение и Copy. Проверены root, merge, annotated tag, длинное сообщение и сохранность Buffer/Undo. |
| G2.4.2 | Compare trees принимает два OID или локально известные ref; точки A/B можно выбрать из истории. Результат использует существующий раскрываемый список файлов и Unified/Parallel Diff. Проверены оба направления, addition/deletion/rename, смена ref и отсутствующий объект. Буфер не становится стороной сравнения автоматически. |
| G2.4.3 | Amend показывает заменяемый OID и режим Message only / Message and staged changes. Проверены дерево, родители merge-коммита, отсутствие staged-файлов, смена HEAD и отказ hook. Message only сохраняет подготовленные посторонние изменения; hook не может незаметно включить их в дерево. Черновик остаётся доступен при отказе. |
| G2.4.4 | Create fixup commit использует выбранный target и реальный показанный индекс. Native Git создаёт обычный `fixup!` коммит. Проверены состав, целевой OID, изменённый target/HEAD, пустой индекс и hook failure. Autosquash остаётся G2.8.4. |
| G2.4.5 | Переключаемая колонка Blame в Source, Show line commit и Open previous revision; предыдущая версия сравнивается с HEAD через общий Diff. Вставки и изменённые строки Buffer/Working tree отмечены Uncommitted. Метаданные не входят в поиск/копирование исходного текста. Проверены rename, stale HEAD, binary, shallow, повторное отображение нового буфера и ограничение большого файла. |
| G2.4.6 | Общий диалог History filters: text/hash, author, author dates, literal path; сводка и Clear. Сортировка и область истории сохраняются. Проверены empty/limited/paged results, Current/All local/Latest per branch и независимость локальных снимков. Epoch/nonce отзывают старые чтения. |

Новые действия находятся в F8: Actions for selection, Amend HEAD и Inspect history. Диалоги используют существующие TextField, TextArea, DropDown, Button и modal/focus/capture tuiframe. Метаданные строки вынесены из текстовых координат, а отдельный Diff/поиск/clipboard для них не создаётся.

## Проверки

`./gradlew --offline --no-daemon --no-parallel --max-workers=1 -Dorg.gradle.java.installations.paths=<JDK-25> check :app:uiHarnessTest :app:installDist` — **exit 0**.

- **6080 JVM-тестов**, 0 failures/errors/skipped; в том числе 176 Git JVM и 2986 TUI.
- **61 тест Python UI harness**, exit 0.
- **24/24 сценария настоящего PTY**, exit 0: `git-history-actions`, `git-milestone-m2`, `git-fragments`, `git-versions`, `git-refs`, `git-switch`, `git-workflow`, `git-workflow-compact`, `git-batch`, `git-foundation`, `git-operation`, `git-stage`, `git-actions`, `git-menu`, `git-workspace`, `git-status`, `git-branches`, `git-history`, `git-tree`, `file-history`, `history-views`, `palette-scrollbars`, `palette-layouts`, `notes`.
- В том же прогоне проверено длинное сообщение коммита: Find достигает строки за пределами первого экрана. M2 использует две Source, live Preview и Notes.
- PTY запускался на замороженных 40 JAR из итогового JVM-дистрибутива; совпадение хешей с installDist проверено после прогонов.

Общая проверка: `/tmp/tuink-history-20261121-44hlbfvf/final-check.log`, `/tmp/tuink-history-20261121-44hlbfvf/final-check-result.json`, `/tmp/tuink-history-20261121-44hlbfvf/final-counts.json`. PTY: `/tmp/tuink-history-20261121-44hlbfvf/pty-final/run-1fiql8gf`; факты native Git и текстовые снимки находятся рядом. Архив JVM-дистрибутива и его manifest: `/tmp/tuink-history-20261121-44hlbfvf/final-dist`, `/tmp/tuink-history-20261121-44hlbfvf/final-dist-manifest.json`.


Фокусные проверки backend: `GitHistoryActionsTest`, **17 тестов без ошибок**. Проверки UI включают `GitHistoryActionsIntegrationTest` (8 сценариев), `GitWorkflowControllerTest`, `GitDialogsTest`, CommandRouter/меню и SessionHistory; целевой прогон **46 тестов без ошибок**.

Все Gradle-прогоны используют JDK 25.0.4, offline, single-use daemon, один worker, без parallel. Перед каждым запуском сохранены HEAD, status и хеши исходников; после успешных прогонов исходники совпадают с их входным снимком. Cgroup OOM/kill не увеличивались.

## Контрольная точка M2

В настоящем PTY клавиатурой пройдена цепочка Switch → partial Stage → Commit → Amend при двух Source, открытом live Markdown Preview и Notes. Native Git подтвердил:

- ветка переключилась на `topic`;
- подготовлен и закоммичен только первый из двух блоков файла;
- Amend сменил OID и сообщение, сохранив дерево и родителей;
- второй блок сохранился в Working tree; индекс после Commit/Amend чист;
- обе Source, Preview и Notes доступны после операции.

Факты и текстовые снимки сохранены в PTY-артефактах. Тесты работают с временными репозиториями и отдельным HOME; рабочий репозиторий TUInk не изменяет HEAD/refs.

## Границы поведения

- Наличие подписи определяется без проверки подписи и запуска verifier: Git show вызывается с `--no-show-signature`. Состояние явно обозначено как not verified.
- Blame работает с UTF-8 текстом, ограничен 12 000 логическими строками и 1 МиБ символов текущего текста; нативные чтения также ограничены бюджетами Git. Для очередной редакции буфера переиспользуется один ограниченный кэш атрибуции HEAD. Изменённые строки не получают вымышленное авторство. Shallow-границы помечены `◇`.
- Фильтрация ограничена настроенным бюджетом просмотра истории. При достижении лимита показан текст Filtered scan limited; неизвестные страницы не обещаются. Latest per branch фильтрует последние найденные версии веток, не ищет вместо них более старую подходящую версию. Локальные снимки остаются видимыми независимо от Git-фильтров.
- Message only использует native `git commit --amend --only`, Fixup — native `git commit --fixup`. Семантика сверена с [документацией Git commit](https://git-scm.com/docs/git-commit); формат атрибуции — с [Git blame](https://git-scm.com/docs/git-blame).

До начала G2.4 сохранены 129 изменённых/новых файлов, binary diff и архив в `/tmp/tuink-history-20261121-44hlbfvf`. Старые правки интегрированы без reset/stash; HEAD остался `356e8098df36fd8b3ded321d65e2eae437d84581`. Проверена JVM-сборка; native и deb в этом шаге не пересобирались.

Следующий шаг — **G2.5: сеть и создание репозиториев**.
