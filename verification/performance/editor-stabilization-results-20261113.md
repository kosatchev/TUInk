# Стабилизация редактора и проверка CPU и I/O

Состояние на 13.11.2026: реализация и проверки завершены. Упрощены владение
просмотром и маршрутизация команд, устранены два измеренных повторных чтения.
Общий gate и native-контроли пройдены. Результаты задержек и памяти смешанные:
универсальное ускорение или снижение RSS этим циклом не подтверждаются.
Этот отчёт сопровождает [план стабилизации](../../docs/editor-stabilization-plan.md).

## Исходники и артефакты

Корень — `build/performance/editor-stabilization-cycle`.
Baseline `before-native/tuink` имеет SHA-256
`8925e5a35abef94c645abf9cf4a656d94e2eec0cdbba1be53628b3beec41ad0b`
и matching compiler receipt. Это завершённый результат
[предыдущего цикла](longline-memory-results-20261113.md), включающий изменения
индекса, recovery и окон длинных строк.

`baseline-source.json`, `.diff` и `.zip` фиксируют commit
`4fd2b2bcb12b109680a2c1e5f5bbfe2464167dd8`, dirty checkout и хэши 554 main
Java sources до этого цикла. Runtime совпадал с сохранёнными входами baseline.
`before-jvm/lib` содержит 33 замороженных JAR; before/after manifest учитывает
каждый файл. Изменения в исходниках других завершённых циклов сохраняются.

Финальный `after-native/tuink` имеет SHA-256
`301c3b878459daab85de55a52313a6008c0e292e8392633e47d0da7a7e835602`.
Его receipt фиксирует тот же commit, dirty=true и source tree SHA-256
`87ea9157317e795276976bec4b25e8cc093fee5553213052291290f1b1d0dc4a`.
`final-build-source.json/.diff/.zip` сохраняют входы перед компиляцией;
`after-native-provenance.json` подтверждает совпадение всех 33 JAR
`after-jvm/lib` с classpath native-сборки. Из JAR относительно before изменён
только `tui-0.20.0.jar`. SDK — Oracle GraalVM 25.0.4, O3, Serial GC,
compatibility target, два compiler threads и итоговый compiler heap 1536 MiB.
Используется ML-inferred PGO; профиль от обучающего запуска не подаётся.

`*-execution.json`, общие `*.log` и `*.jsonl` сохраняют argv, exit,
потребление памяти, исходное состояние и результаты memory guards.
Новые JVM/native-прогоны выполняются последовательно; swap для scopes запрещён.

## Владение и команды просмотра

Регрессия `admittedCapturedSearchHandlesWindowCommandsWithoutAnOpeningOwner`
до исправления завершилась `NullPointerException`: готовая вкладка с ранним
поиском оставалась `openingActive`, а обработчик меню обращался к уже
освобождённому `openingUi.view`. Сохранены `admitted-search-repro.log`, `.json`
и `.xml`. Неуспешный исходный запуск отделён от последующих успешных проверок.

Настоящее открытие теперь требует живого request. Сохранённое поисковое
представление имеет единый ReadyDocument binding и собственное идемпотентное
закрытие. Его query, options, captured scope и selected hit сохраняются.
Статус явно показывает готовность файла и просмотр только для чтения.

Общая цель ReadOnlyView объединяет обработку раннего просмотра и Log:
query input, clipboard, pointer, команды, navigation и composition. Follow,
пауза, история и явное отключение остаются у Log. Обычное редактирование
не получает новых политик или состояний. Целевые сценарии проверяют меню,
закрытие поиска до готовности, paste-once, отказ от truncated paste и
изоляцию фокуса. Сам готовый файл не расширяет захваченную область поиска.

Дополнительный сценарий выявил кэширование progress-текста без его геометрии:
после открытия sidebar или resize [Cancel] обрезался до следующего 200 ms
обновления. Начальная гипотеза о недостаточной ширине тестового окна не
подтвердилась; увеличение ширины сохранило ошибку. Ширина теперь входит
в ключ форматирования progress; обычный throttle сохраняется. Сценарии
sidebar/resize проверяют видимую кнопку без ожидания таймера и неизменность
исходника. Неуспешные промежуточные gates сохранены отдельно.

## Устранённая повторная работа

В partial/Log-навигации ключ удерживаемой строки проверяется перед provider
read. UTF-16 length сохраняется вместе с navigator; смена source identity,
decoder/generation, запроса или параметров отзывает пригодность результата.
Отмена освобождает navigator и связанные ссылки.

Внешний наблюдатель сохраняет успешный UNCHANGED cache после изменения только
live editor revision, когда binding, путь, decoder и допустимость document I/O
остались прежними. Сохраняются первоначальные stamp, checkedAt и interval.
Stale Observation, CHANGED, decoded replacement и изменения Frozen generation
прежней защиты не обходят. Force Refresh и проверки Save остаются свежими.
Тесты считают реальные fingerprint opens/bytes и проверяют истечение
первоначального срока, включая внешние изменения с восстановленным mtime.

## Действующие бюджеты CPU и дисковой работы

| Область | Memory / Auto / TIME либо общий предел | Область действия |
| --- | --- | --- |
| Полное хранение ordinary | 4 / 8 / 8 MiB | Дополнительно действует admission по доступной памяти |
| Целевой вес page cache | 32 / 64 / 128 MiB, heap fractions 1/16 / 1/8 / 1/4 | На источник; вес хранения не равен heap/RSS |
| Byte buffer последовательного cursor | 32 / 64 / 256 KiB | Один decoder сохраняет позицию, проверяется отмена |
| Character buffer cursor | 4096 / 16384 / 65536 UTF-16 units | На активный cursor |
| Detached page cache | 2 pages | Отделён от интерактивного рабочего набора |
| Search | Debounce 150 ms, separate count/navigation workers, progress 256 lines | Work budget 8000000 является вычислительным allowance, не MiB или ms |
| Preview | 32 Mi UTF-16 units, 256 entries и одна допустимая oversized line | Один актуальный viewport batch; новый план отменяет прежний кооперативно |
| External observer | Metadata 1 s, full check 5 s–30 min, latest queued request | Adaptive interval учитывает размер и duration×20; force обходит freshness |
| Log | Tail default 250 ms, history catch-up 500 ms | Tail и history имеют собственных владельцев, сохранение incremental progress |
| Recovery | 1 checkpoint/cleanup in flight, 2 s между попытками | Round-robin документов; finalization ждёт настоящий исход публикации |

DocumentIoController имеет один worker и одну logical pending operation
на экземпляр. Его executor использует LinkedBlockingQueue, а cleanup
подаётся отдельно: это не строгий предел длины executor queue одной задачей.
Общего process-wide лимита CPU, MiB/s, device IOPS или числа scan workers
в существующем профиле нет. Локальные workers не задают универсальную
гарантию справедливости всех подсистем или максимального времени read.

Для этого цикла сохраняется текущий профиль без нового общего rate limiter:
первый шаг убирает подтверждённые дублирующие чтения без дополнительного кэша.
Первичная обязательная SHA остаётся источником конкуренции на одном CPU;
ниже отдельно показаны первые команды и команды после её завершения.
Эти данные не обосновывают численный MiB/s для старого диска или общий
планировщик: замедление проверки могло бы увеличить возраст внешней проверки,
а выигрыш такого ограничения здесь не проверен. В StorageOperation
не добавляются sleep или rate limiting; обязательные
Save/recovery и начатая публикация сохраняют прежнюю семантику. Политика
ожидания не вмешивается в adaptive SHA interval и срок checkedAt.

## Методика сравнения

Основная native-пара использует CPU 0 и terminal 24×120. Runner запускался
в scope MemoryMax 768 MiB, MemoryHigh 640 MiB, MemorySwapMax 0, но tmux
переместил редактор в соседнюю D-Bus scope. Поэтому 768 MiB нельзя выдавать
за подтверждённый лимит самого редактора. Эти результаты сохраняются как
сопоставимая пара с одним CPU; отдельная пара с реальным лимитом 384 MiB
описана ниже с доказательством членства каждого редакторского PID.
Long-line и search cases запускаются
с `-Xmx1024m`; TIME задаётся явно для search 100/1000 MiB. Render сохраняет
свой протокол 42×140, 600 events и три repeats. Компиляционные входы
архивированы; бинарник и измерительные harness проверяются по хэшам,
receipt сверяется с executable. Итоговая редактура документации выполнялась
после сборки и не изменяет замороженные Java/harness входы.

Корпуса: ordinary 100 MiB со строками 256 KiB, Log 100 MiB со строками
8 MiB, ordinary search 100/1000 MiB, Log search 100 MiB со строками 1 MiB,
три независимые вкладки по 100 MiB и control/Undo/discard/crash-restore
на 100 MiB. Проверяются действительный exec, исходный SHA/identity, полные
counts, видимая подсветка, нормальный выход и результат восстановления.

ResourceMonitor теперь сохраняет process I/O snapshots и их дельты на
границах фаз как `sampled_process_io_*`. Long-line probe дополнительно
сохраняет свои точные операционные snapshots. Missing/reset counters
остаются null. `rchar/syscr` отражают логическое чтение и вызовы, а
`read_bytes/write_bytes` — учёт ядра; число read не является device IOPS.
Запись search metrics включена в счётчики диагностических search cases.

На этой машине storage — NVMe. В делегированной user cgroup доступны
cpu/memory/pids; io controller не делегирован. Поэтому общий I/O cap
через io.max не применяется. Один CPU и memory pressure дают ограниченную
слабую среду, но не заменяют испытание любого старого HDD. Корпуса читаются
для SHA и могут прогреть page cache; глобальный сброс кэша не выполняется.

## JVM проба повторных чтений

[`StabilizationIoProbe.java`](StabilizationIoProbe.java) компилируется один раз
против before JAR и запускается тем же bytecode с обеими версиями. Она
использует настоящий file-backed storage в TIME и реальную EditorDocumentSession.
Для observer выполняются worker SHA, Input+Undo до poll, periodic tick внутри
старого interval, затем отдельные force и expiry controls. Управляемое время
меняет только freshness policy; wall/CPU измеряются реальными часами.

Навигация выполняет по 16 Next/Previous одной immutable строки с точным
UTF-16 oracle. Warm cache и намеренное освобождение provider cache — разные
сценарии; освобождение происходит вне таймеров. Последний сценарий показывает
цену повторной материализации при вытеснении и не подменяет обычный warm run.
Full count изолирован debounce. Сохраняются process/worker CPU, allocations,
provider reads/decoded bytes и /proc IO, исходник проверяется по SHA/identity.

Оба JVM-прогона завершились exit=0 с одинаковым SHA корпуса, неизменными
bytes/identity/mtime и точными hit/scope oracles. Java 25.0.4, SerialGC,
ActiveProcessorCount=1, CPU 0, heap 1024 MiB. Каждый режим выполнен одним
процессом: это диагностическое сравнение, не latency distribution.

| JVM-фаза | Wall before, ms | Wall after, ms | Worker CPU before, ms | Worker CPU after, ms | Логическое чтение before → after, B |
| --- | ---: | ---: | ---: | ---: | ---: |
| Periodic SHA после Input+Undo | 134,56 | 4,91 | 84,22 | 0,19 | 104888352 → 9563 |
| Force SHA control | 86,11 | 146,23 | 82,65 | 82,58 | 104865484 → 104885542 |
| Expired SHA control | 82,96 | 82,67 | 82,75 | 81,95 | 104865484 → 104865470 |
| 16 warm Next | 2,18 | 8,70 | 0,80 | 1,20 | 7883 → 7869 |
| 16 warm Previous | 3,80 | 1,59 | 0,48 | 0,51 | 9360 → 9346 |

Periodic after-Undo `syscr` — 12821 → 14. Полное чтение 100 MiB исчезло,
а малый остаток относится к probe/runtime metadata. Force и expiry продолжают
читать все исходные байты; их wall смешанный при практически одинаковом
worker CPU. Warm Next в одном cold-process вызове медленнее: уменьшение
provider calls само по себе не доказывает ускорение каждого тёплого вызова.

Навигатор в warm Next/Previous раньше делал по 16 provider readLine, после —
ноль. При сохранённой странице provider и раньше обслуживал их из памяти.
Отдельная диагностика 32 команд с provider eviction дала:

| После намеренного provider eviction | Before | After |
| --- | ---: | ---: |
| Provider full-line reads | 32 | 0 |
| Provider page-read bytes | 268435872 | 0 |
| Сумма wall команд, ms | 1710,07 | 24,05 |
| Worker CPU, ms | 1173,12 | 1,59 |
| Worker allocated bytes, MiB | 1040,040 | 0,0076 |

Eviction выполняется только helper вне таймеров; в production принудительное
очищение кэша и GC не добавлены. Эта таблица подтверждает устранение повторной
материализации при вытеснении, а не обычные native задержки. Приёмочные тесты
проверяют первоначальный срок cache, force, смену binding/decoder, Frozen
generation и невозможность публикации устаревшего CHANGED.

Отдельные `jvm-before/after-strace` сохраняют read/pread/write/open/stat
accounting всего external-сценария, включая загрузку JVM и проверочные SHA.
Трассировка не участвует в основной таблице времени и не является замером
физического накопителя.

Трассировка external-сценария дала read 56864 → 44064, то есть на 12800
вызовов меньше — один проход 100 MiB блоками 8 KiB. Сумма stat-family
осталась 612 → 612, write — 1614 → 1614. Это отдельный запуск со strace,
а не источник основных latency-значений.

## Native-пара и первые команды

`native_matrix.py before|after` выполняет по восемь групп. Время в таблицах —
wall фазы harness, включая терминальный транспорт и подтверждение результата.
Одна пара не является распределением задержек; значения округлены до 0,01 ms.
Каждый обычный запуск завершился exit=0; intentional crash выделен отдельно.
Исходные SHA, identity, link и executable receipts проверены.

| Сценарий / фаза | Before, ms | After, ms |
| --- | ---: | ---: |
| Log 8 MiB line, первый End | 126,80 | 133,86 |
| Log 8 MiB line, первый Home | 49,25 | 47,83 |
| Ordinary search 100 MiB TIME, dense | 1020,09 | 893,48 |
| Ordinary search 100 MiB TIME, missing | 1012,96 | 1037,57 |
| Ordinary search 100 MiB TIME, rare | 1048,24 | 1114,80 |
| Log search 100 MiB TIME, dense | 862,21 | 801,61 |
| Log search 100 MiB TIME, missing | 920,19 | 835,17 |
| Log search 100 MiB TIME, rare | 893,55 | 833,44 |
| Ordinary search 1000 MiB TIME, dense | 13544,50 | 12308,83 |
| Ordinary search 1000 MiB TIME, missing | 8601,63 | 7891,43 |
| Ordinary search 1000 MiB TIME, rare | 8718,37 | 8126,04 |
| Три вкладки по 100 MiB, all-tabs count | 2967,67 | 2856,08 |

Точные dense/missing/rare counts, все видимые подсвеченные символы и
cancel/clear проверены harness. All-tabs count — 273678087; это меньше
Integer.MAX_VALUE, поэтому этот прогон не доказывает границу int.
Process HWM ordinary search 1000 MiB — 90,96 → 90,81 MiB, Log search —
107,89 → 110,45 MiB, three-tabs — 100,39 → 100,40 MiB.

Обычная навигация сразу после открытия оказалась медленнее в after. Повтор
в обратном порядке after→before сохранил этот сигнал. Замеры не отбрасываются:

| Ordinary 256 KiB line | Основная пара before → after, ms | Обратная пара before → after, ms | После одинакового ожидания SHA, ms |
| --- | ---: | ---: | ---: |
| Первый PgDn | 143,58 → 209,06 | 123,71 → 263,87 | 146,77 → 126,79 |
| Повторный PgUp | 96,37 → 128,53 | 84,89 → 153,42 | 93,31 → 95,47 |
| Повторный PgDn | 77,55 → 130,17 | 77,05 → 153,11 | 80,67 → 80,03 |
| Input | 70,45 → 104,42 | 77,18 → 126,24 | 66,31 → 63,59 |
| Undo | 68,35 → 74,84 | 51,59 → 98,23 | 62,88 → 66,09 |

В первых двух парах ранние команды after накладываются на первоначальную
обязательную SHA: cold PgDn читает 24,85/28,35 MB вместо 5,51 MB, тысячи
дополнительных read имеют шаг 8 KiB. В before эта работа преимущественно
попала в последующий idle. Суммарный sampled rchar основных процессов —
281,22 → 285,48 MB; это не дополнительный полный проход на 100 MiB.

Диагностический `settled_ordinary_probe.py` добавляет обоим бинарникам
одинаковые 2,5 s observe после готовности, не меняя production scheduling.
В этой паре SHA уже накладывается на opening и в before. За ожидание прочитано
98,11 → 93,20 MB. Затем cold PgDn имеет одинаковые 5505048 B / 25 syscr,
warm PgUp/PgDn — 3145752 B / 15 syscr; CPU соответствующих фаз близок.
Следовательно, изолированное удвоение цены самой навигации не воспроизвелось,
но общая конкуренция initial SHA с первыми командами остаётся. Диагностическое
ожидание не исправляет пользовательский отклик и не заменяет первые две пары.
Нельзя заявлять отсутствие замедления сразу после открытия или гарантированное
ускорение обычного редактирования.

Дополнительный исторический контроль — тот же baseline executable 8925…
в `build/performance/longline-memory-cycle`: `paired-after-ordinary-262144`
ранее дал cold PgDn 249,36 ms / 27172888 B / 2671 syscr, а его
`reverse-after-ordinary-262144` — 142,97 ms / 5505048 B / 25 syscr.
Следовательно, эта конкуренция существовала до текущих изменений. Это
историческое объяснение, а не замена новой пары и не доказательство равенства
распределений. Статически точки запуска observer и его внутренний 8 KiB
read/digest loop не изменились; новый reuse применяется после полного SHA.

Render, 600 events × 3 repeats, 42×140; p95 внутреннего response:

| Сценарий | Before, ms | After, ms |
| --- | ---: | ---: |
| Down | 1,56 | 1,09 |
| Shift+Down | 1,44 | 1,51 |
| Mouse drag | 2,13 | 2,24 |

Эти profiler checkpoints не являются полным распределением end-to-end input.
Цена отдельных кадров смешанная, универсальное ускорение не заявляется.

## Реальное ограничение памяти и живые переходы

`resource_scope_probe.py` запускался внутри MemoryMax 384 MiB,
MemoryHigh 352 MiB, MemorySwapMax 0. Только у частного tmux сервера отключён
DBUS_SESSION_BUS_ADDRESS, чтобы дочерние процессы оставались в этой scope.
В `memory384-before/after/memberships.json` для обеих сторон observed_outside
пуст, valid=true. Дополнительно все три PID из case/pid.json сверены
с observed_inside: Log 8 MiB, search 1000 MiB TIME и three-tabs 100 MiB.
Не только runner, но и редакторы действительно ограничены общей памятью,
включая учитываемый scope file cache.

| Показатель / фаза | Before | After |
| --- | ---: | ---: |
| Общий memory.peak, MiB | 352,74 | 352,73 |
| memory.events high | 34764 | 34788 |
| memory.events max / oom / oom_kill | 0 / 0 / 0 | 0 / 0 / 0 |
| memory.swap.peak, B | 0 | 0 |
| Log process HWM, MiB | 112,35 | 116,89 |
| Search 1000 MiB process HWM, MiB | 90,49 | 90,89 |
| Three-tabs process HWM, MiB | 91,26 | 91,20 |
| Log первый End, ms | 115,16 | 114,94 |
| Search dense 1000 MiB, ms | 12739,69 | 13314,70 |
| Search missing 1000 MiB, ms | 8474,13 | 8496,91 |
| Search rare 1000 MiB, ms | 8480,80 | 8697,83 |
| Three-tabs all count, ms | 2598,20 | 2738,00 |

Стабильность под давлением памяти проверена; общий выигрыш RAM не доказан.
В частности, после idle Log RSS вырос 106,42 → 116,67 MiB. Cache pressure
порождает реальные read_bytes, но NVMe и kernel accounting не заменяют
испытание старого HDD. I/O quota или гарантированная device latency здесь
не проверялись. Итоговый профиль сохраняет прежние численные бюджеты;
новый глобальный scheduler, rate limiter и дисковый cache не вводятся.

`after-live-log1000` подтвердил 8/8 append updates во время подготовки,
backlog 10000 строк, просмотр середины, resume и явное отключение Log
до ordinary EOF 10495773 строк. Writer ledger и фактические SHA/bytes/newlines
совпали, источник сохранил identity/link, выход — 0. CPU 0 запрошен; этот
старый harness не сохраняет observed affinity, поэтому отдельного
доказательства affinity для этого case нет.

`after-captured-ready-menu1000` открыл файл 1048576001 B, удержал query `a`
и fixed scope 219601 B после статуса «Файл готов», F1 и Esc. Сохранённый
requestId=1/count=190969 заменился requestId=2, полной областью 1048576001 B
и count=912261037 только по явному F5. Exit=0, executable receipt,
observed CPU [0] и source proofs пройдены. Native oracle проверяет query
и область. JVM-тест отдельно проверяет точный selected hit при открытии
и закрытии меню после admission; native-проверка выбранный hit не фиксирует.

## Save, recovery и общий gate

Обе native recovery-группы проверяют control, Input+Undo, discard и crash
после опубликованного checkpoint с последующим restore и Save As в независимый файл.
Только предусмотренный crash завершён SIGKILL; restore и прочие процессы
выходят нормально. Восстановленный результат совпадает побайтно, исходник
не меняется. Публикация checkpoint ожидалась 1896,92 → 1932,36 ms,
restore — 1930,96 → 1976,64 ms, Save As — 1476,58 → 1504,03 ms.
Это сопоставимые функциональные контроли, а не доказательство ускорения записи.
Harness проверяет опубликованные metadata и generation file после SIGKILL
процесса. В этом пути записи нет force/fsync; устойчивость при отключении
питания этим сценарием не доказывается.

Финальный `final-build` завершился exit=0 за 389,64 s: `check`,
`:app:perfHarnessTest`, `:app:installDist`,
`:app:verifyDistributionDocumentation`, `:app:nativeCompile`.
XML результатов: 5214 tests, 0 failures/errors/skipped; из них TUI — 2480.
Native compiler peak RSS — 2,24 GB, guard не сработал, OOM не наблюдался.
UP-TO-DATE результаты учитываются штатно; clean-пересборка не заявляется.
Промежуточные неуспешные gates и исходный NPE оставлены рядом с финальным
успехом, не подменены им. После итоговой правки документации отдельный
`final-docs` также завершился exit=0: installDist и проверка всех трёх
пакетов документации, pinned links и exact notice bytes. Native-компиляция
при этом не повторялась.

Независимый `final-acceptance.json` принимает целостность результатов:
26 native result groups, 45 execution receipts, 4 JVM results, 2 render summaries
и обе реальные memory384 scopes. Итог — accepted_with_performance_limitations,
errors=[]; `final-review-validation.json` отдельно фиксирует неизменность
37 компиляционных/harness файлов и проверенные локальные ссылки.

## Воспроизведение

Полные argv, manifests и источники вспомогательных wrapper сохранены в корне
артефактов. Для нового запуска нужны новые output-каталоги. Пример JVM-пары
(снаружи также применяется описанный memory guard):

```bash
sdk=.local/toolchains/oracle-graalvm-25.0.4/graalvm-jdk-25.0.4+7.1
artifacts=build/performance/editor-stabilization-cycle
"$sdk/bin/javac" -J-Xmx256m -J-XX:ActiveProcessorCount=1 \
  -cp "$artifacts/before-jvm/lib/*" -d "$artifacts/probe-classes" \
  verification/performance/StabilizationIoProbe.java
taskset -c 0 "$sdk/bin/java" -Xmx1024m -XX:+UseSerialGC \
  -XX:ActiveProcessorCount=1 \
  -cp "$artifacts/probe-classes:$artifacts/after-jvm/lib/*" \
  dev.tuink.tui.StabilizationIoProbe NEW_OUTPUT \
  build/performance/memory-followup/final-log-end8m/corpus.txt all
```

Основная matrix: `python3 -B "$artifacts/native_matrix.py" before|after`
под последовательным runner guard. Для доказуемого memory cap:

```bash
systemd-run --user --scope --quiet \
  -p MemoryMax=384M -p MemoryHigh=352M -p MemorySwapMax=0 \
  python3 verification/performance/resource_scope_probe.py NEW_OUTPUT -- \
  python3 -B "$artifacts/weak_matrix.py" after NEW_OUTPUT
```

Before запускается отдельно с `before` и своим NEW_OUTPUT. Корпуса,
настройки и harness hashes должны совпадать; wrapper и native/JVM receipt
проверяются отдельно. Глобальный drop_caches, принудительный GC и остановка
чужих процессов не применялись.
