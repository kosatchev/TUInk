# Унификация поиска Files/Notes: приёмка и ресурсы

Дата: 14.11.2026. Реализован [план унификации](../../docs/search-unification-plan.md).
Проверяемый checkout: `4fd2b2bcb12b109680a2c1e5f5bbfe2464167dd8` с существующими
локальными изменениями; снимки содержат их содержимое, а не только Git HEAD.

## Результат

Files и Notes используют один `ProjectSearch` для сканирования и сопоставления,
общий `SearchCoordinator` и один `SearchWorker` на окно. Панель, результаты,
статусы и input принадлежат общей реализации ProjectSearchPanel/View/Results/
Presentation. Notes адаптирует Scope, источники, названия и typed TITLE/BODY;
его отдельные matching, snippets, executor/queue/debounce и painter удалены.
Запросы, параметры, результаты и фокус двух режимов сохраняются раздельно.

Открытие результатов проходит через один opener. Настройки соответствующего
режима выбирают Source или Preview и создание пары. Preview-only для закрытого
файла создаётся без временного редактора. Live текст имеет приоритет над диском;
frozen снимок не подменяет актуальный документ по совпадению пути/binding.

Результат в Preview переносится по подтверждённой карте исходника. Представимые
участки подсвечиваются, скрытые получают пояснение и переход к соответствующему
месту без фиктивного выделения. TITLE остаётся проекцией названия и ведёт к
началу тела. Немедленный Ctrl+P переносит ту же поисковую цель; ручная навигация,
новый поиск и несовпадение версии отзывают её. Локальный Find и copy selection
сохраняют своё состояние. Правило сохранения при закрытии последнего вида,
Undo, dirty/savepoint, YAML-даты и проверки binding/version сохранены.

Архитектурные gates разрешают ровно направленную зависимость Notes от общего
Java 17 search API и нужные переносимые DocumentResource/DocumentOpenMode.
Новые JVM-зависимости в model, циклы модулей и платформенный I/O не разрешены.
Схема профиля и существующие ключи настроек не менялись.

## Проверки

- Полный JVM gate: **5566 JUnit-тестов, 24 модуля, 0 failures/errors/skips**.
  Проверены зависимости, ArchUnit и API на Java 17. Последняя команда:

  ```sh
  ./gradlew --no-daemon --no-parallel --max-workers=1 --console=plain -Ppgo \
    :tui:test check :app:installDist :app:uiHarnessTest :app:perfHarnessTest
  ```

  `full-v5` завершён с exit 0. Часть задач была UP-TO-DATE, включая успешную
  полную TUI-проверку из предшествующей фазы с теми же production-исходниками.
- Python UI harness после исправления только имени fixture: **54/54 PASS**.
- JVM PTY: Notes, search-views, project-search, tool-palettes, folder-explorer,
  reordering, tabs, history приняты. Семь сценариев прошли в `pty-v1`;
  search-views принят отдельно после сокращения имени тестовой папки,
  которую startup oracle не мог найти целиком в обрезанной боковой панели.
  Production-код и JVM JARs при этом не менялись.
- Native PTY: все те же **8 сценариев PASS** на свежем бинарном файле.
  Search-views проверяет четыре Files/Notes × Preview-only/Both случая:
  активный Preview, реальную подсветку в документе, Source-диапазон после Ctrl+P,
  обратное переключение, скрытый URL без ложной подсветки и неизменность файлов.
- Полные Markdown PTY на JVM и native: **PASS**. Проверены локальный Find,
  Source/live/frozen file dialogs, формулы/Mermaid (10 страниц), прокрутка,
  непрерывный перенос курсора, удержание live owner, Undo, последнее закрытие,
  frozen Save As/cancel/missing target/disk reopen. JVM-прогон использует jcmd.

Native собран pinned Oracle GraalVM 25.0.4+7.1, O3, compatibility, 2 потока,
heap компилятора 3 GiB. Полный лог заканчивается `BUILD SUCCESSFUL in 6m 11s`,
свежий compiler receipt датирован `2026-11-14T06:55:43.072130188Z`.
SHA-256 проверенного бинарного файла:
`076238de58e4d7d8a9d7a6b507faf9a93d31b1093a59a57e9aba950ec2273770`.

Обёртка мониторинга native-фазы завершилась с 143 раньше компилятора. Результат
сборки подтверждён полным логом, новым receipt/checksum и последующей PTY-приёмкой,
а не кодом выхода этой обёртки. Непрерывная телеметрия cgroup за её последнюю
часть отсутствует; peak RSS самого компилятора в его отчёте — 3.07 GB.
Дополнительный JVM Markdown-прогон был остановлен при сокращении доступной
памяти и затем полностью повторён после сборки. Эти незавершённые попытки
не засчитываются как успешные проверки.

## Сравнение ресурсов

[SearchUnificationProbe.java](SearchUnificationProbe.java) один раз скомпилирован
Oracle Java 25.0.4 против сохранённых исходных JARs. Тот же bytecode и те же
JVM-параметры используются с новыми JARs: `-Xms64m -Xmx384m`, Serial GC,
ActiveProcessorCount=2, CICompilerCount=2. Исходные 38 JARs и новые 38 JARs
заморожены отдельно. Corpus содержит 32 MD и 32 TXT по 768 строк, Unicode,
BOM/CRLF и frontmatter. Каждый режим сравнивается со своей прежней версией.

В каждой JVM выполняются 3 warmup и 5 измеряемых повторов трёх Strict-запросов
для обоих режимов. После исходной пары выполнено чередование ABBA четырёх
отдельных JVM. Точные совпадения/координаты/snippets, result SHA и неизменность
corpus/runtime проверяются oracle вне измеряемого участка. Кэши ОС не очищались;
это проверка повторной работы и ограниченная JVM-проба, не cold-disk benchmark.

Во всех прогонах каждого запроса:

| Режим | Чтений источников | Байтов источников | Разборов NoteDocument |
| --- | ---: | ---: | ---: |
| Notes до и после | 32 | 1 430 670 | 32 |
| Files до и после | 32 | 1 427 968 | 0 |

Повторных чтений/разборов для TITLE и BODY не добавилось. Количество совпадений
и их точные диапазоны совпали. В исходной измеряемой паре `read_bytes` был нулём;
это состояние кэшей, а не обещание отсутствия физических чтений на другой системе.

Ниже медианы объединённых измеряемых выборок ABBA (10 samples на версию/строку).
CPU — поток, выполняющий поиск; allocations — суммарно выделенные им байты,
а не удерживаемая память.

| Режим | Запрос | CPU до, ms | CPU после, ms | Alloc до, MiB | Alloc после, MiB |
| --- | --- | ---: | ---: | ---: | ---: |
| files | `absent-probe` | 20.98 | 17.50 | 5.264 | 5.454 |
| files | `needle` | 20.67 | 20.44 | 4.975 | 5.170 |
| files | `σίσυφος` | 22.43 | 18.41 | 5.075 | 5.268 |
| notes | `absent-probe` | 29.64 | 33.32 | 47.563 | 45.173 |
| notes | `needle` | 35.13 | 35.69 | 47.236 | 47.346 |
| notes | `σίσυφος` | 34.07 | 30.20 | 47.352 | 47.164 |

В Files есть воспроизводимый небольшой рост временных allocations — около
0.19–0.20 MiB за запрос (3.5–4%). Он согласуется с дополнительными полями
границ логической строки и typed range: приблизительно 8 байт на строку,
8 байт на совпадение и небольшой per-source callback. Новые объекты не являются
дисковым индексом или дополнительным editing owner; прежний лимит удержания
результатов 8 MiB сохраняется. В Notes allocations в этой пробе почти одинаковы.

CPU существенно зависит от JIT и фоновой нагрузки: интервалы пересекаются,
разные запросы меняются в разные стороны. Общее ускорение и нулевой overhead
не установлены; небольшие различия отдельных запросов не исключаются.
В первой паре whole-JVM HWM был 167.21/165.86 MiB. Это не измерение retained
памяти поиска и не доказательство снижения RAM. Work/cancellation/memory limits
остались прежними. Paint, hover, focus и resize не читают источники и не
выполняют запрос повторно.

## Воспроизводимость

Локальные артефакты находятся в `build/verification/search-unification/`:

- `baseline-runtime.json`, `probe-compile.json`, `baseline.json`, `candidate.json`,
  `abba-*.json`, `resource-comparison.json` — происхождение и измерения.
- `gate-source-v5.{json,zip,diff}`, `full-v5.{log,json,jsonl}`,
  `junit-results.json` — исходники и JVM gate.
- `native-source.{json,zip,diff}`, `native-v1.log`,
  `native-build-recovery.json`, `native-runtime/tuink.build.json` — native.
- `pty-results/`, `pty-fix-results/`, `pty-fix-acceptance.json`,
  `native-pty-results/result.json` — реальное взаимодействие.
- `markdown-jvm-v2-results/`, `markdown-native-results/` — полный Markdown.
- `acceptance.json`, `final-source.{json,zip,diff}` — итоговая сверка.

После JVM gate изменён только fixture-путь в Python harness; он отдельно
проверен self-tests и JVM/native PTY. После native-сборки production-код
не менялся; финальные изменения относятся к отчёту и статусу документации.
