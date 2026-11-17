# RAM и длинные строки: следующий цикл, 13.11.2026

Состояние: четыре направления реализованы; общий JVM/harness gate и все
12 native cases итогового F2 пройдены на одном executable. Промежуточный
F1 сохранён отдельно; его удорожание Edit/Undo исправлено. В matched
ordinary-сцене повторный PgDn — 95,2 вместо 184,9 ms, VmHWM — 126,99
вместо 142,25 MiB. JVM render-plan allocations ниже примерно в 4,6 раза.
Residual RSS и первый read-only Home улучшились не во всех сценах;
эти ограничения и исходные измерения приведены ниже.

Это продолжение [RAM/CPU R1–R2](memory-cpu-results-20261113.md).
Исторические результаты того отчёта сохранены. В этом цикле исходная версия —
финальный R2, а не R5 и не промежуточный R1. Бинарник
`build/performance/memory-cycle/after-r2/tuink` и его receipt сохранены.
SHA-256:

```text
010766bed69e333751c7ab5067de02a689ab0fc018f5953e8142bb82b63d3674
```

Задачи этого цикла: выяснить происхождение RSS после очистки поиска,
уменьшить задержку прокрутки обычного документа с длинными строками,
проверить цену End и конечных regex/glob в видимой области и повторить
финальную native-матрицу на одном итоговом бинарнике.

## Промежуточная сборка F1

Follow-up F1 сохранён в `build/performance/memory-followup/after-r1/tuink`
с matching `.build.json`. SHA-256:

```text
80483ebf481895a2787469cd3fb55942dad9a984a808a4a0d4ca40d34830a28f
```

Receipt от 13.11.2026 06:21:10 UTC указывает checkout
`7ce51ece491f85b794b19a5a8fcf7ec330e4a129`, dirty=true и source tree SHA
`3a9a93510369ecbaecf44d873a66cb2947d25c6cc3c1cdab39a2c7b5736dfebd`.
`native-build-source-r1.json/.zip` сохраняют 39 изменённых файлов с совпавшими
hashes. Чистый checkout 7ce без этих изменений не воспроизводит бинарник.
Последующее заполнение отчёта его receipt и source archive не меняет.

Oracle GraalVM 25.0.4, glibc, Serial GC, `-O3`, compatibility target,
без PGO. Builder использовал effective heap 1536 MiB; 418 снимков
`native-scope.jsonl` подтверждают отдельную cgroup с max=3584 MiB,
high=3072 MiB и swap=0. Scope peak — 2825,48 MiB;
high/max/oom/oom_kill/oom_group_kill остались нулевыми.
Это память всей сборочной cgroup, не RSS редактора.

`full-check-r2.log`: `check :app:perfHarnessTest :app:installDist` — PASS,
3m39s, 103 задачи (38 executed, 65 up-to-date). Первая полная попытка
`full-check-r1.log` остановилась на отсутствующем module mapping нового
`RegexPrefixHorizon` в architecture test. Исправлена точная принадлежность
к search-text; архитектурное правило не ослаблено. Успешный повтор сохранён
отдельно. Матрица F1 использует именно этот executable.

## Сборка F2

F2 сохранён в `build/performance/memory-followup/after-r2/tuink`
с hash-matched `.build.json`. SHA-256:

```text
cb12e6cea23165e0da4e93c8b50ce3d855923e9e5d43f0aa57591f72e43e16ce
```

Receipt от 13.11.2026 06:46:08 UTC: checkout `7ce51ece491f85b794b19a5a8fcf7ec330e4a129`,
dirty=true, source tree
`276427517d38533bc5e4d90412af974450fd6a40bc11b8a3bbf9c1d11e25c75b`.
`native-build-source-r2.json/.zip` сохраняют 39 файлов с совпавшими hashes.
SDK, glibc, O3/Serial GC/compatibility и отсутствие PGO прежние.
Guarded builder scope peak — 2939,86 MiB, high/max/oom/oom_kill/oom_group_kill=0,
swap=0; сырые snapshots — `native-scope-r2.jsonl`.

`full-check-r3.log`: `check :app:perfHarnessTest :app:installDist` — PASS,
2m58s, 103 задачи (17 executed, 86 up-to-date).
Заключительный `check :app:perfHarnessTest` после исправления sampler также
прошёл: 27 s, 100 задач (10 executed, 90 up-to-date), `final-check.log`.
F2 переиспользует owner-known метрики неизменённых строк и уже завершённую
initial metric изменённой строки, сохраняя immutable capture и revision fences.
Regression test подтверждает 20 прежних метрик и одну заменённую;
новая CPU/geometry preparation остаётся в worker.
Runtime-изменения сохранены коммитами `7d53e8c67`, `7de482746` и
`3df694deb`. Они содержат проверенный код F2; source archive и receipt
сохраняют фактическое dirty-состояние до этих коммитов.

## Условия и доказательства

Все тяжёлые JVM/Gradle/native-фазы выполняются последовательно. Обычные
timing-прогоны используют один закреплённый CPU и выполняются отдельно от
эксперимента с жёстким cgroup memory cap. Профиль и кэш редактора приватны
для случая. Терминал поиска и длинных строк — 24×120, вставки и live Log — 24×80.
Создание корпуса и последовательное чтение для SHA могут прогреть page cache;
это не измерения холодного диска.

Артефакты сохраняются под `build/performance/memory-followup`.
Каждый native result должен подтвердить SHA бинарника и matching build receipt,
фактический native exec, affinity, исходные bytes/SHA и идентичность файла,
сохранность source link и штатный exit=0 после команды завершения.
Исходный архив, source digest, receipts, сырые samples, события поиска и
screens сохраняются вместе с результатами. Корпуса не удаляются.

Linux `/proc` даёт RSS, VmHWM, CPU и swap процесса. Использованный heap,
объём аллокаций, RSS и память всей cgroup — разные величины. В диагностических
прогонах с GC/frame logging timing приводится отдельно; эти флаги не входят
в обычную пару сравнения.

У [search harness](search_resource_benchmark.py) добавлен opt-in
`--native-arg=VALUE`: повторение передаёт editor/runtime flags сразу после
executable; итоговые argv, receipt и hashes сохраняются. Для первого
baseline profile использован замороженный harness с SHA-256:

```text
2718c79403b6b73e2a591c936382f0339cdb5d4a88aa44b79a0468aa39abb9fe
```

Затем добавлен `--native-stderr-log`: stderr направляется в новый
`case/native-stderr.log`, stdout остаётся в PTY. Дочерний процесс открывает
только этот фиксированный путь с `O_EXCL|O_NOFOLLOW`, mode 0600; существующий
файл или symlink не перезаписывается. Без флага launch сохраняет прежний
протокол. Это позволяет включить GC diagnostics, не повреждая screen oracle.
Новый search harness SHA —
`0d645676c2232916855c14ef41b98196cf7549d4c4545bc51930068967fe72a5`,
shared PTY SHA —
`d6c7d6e2b2334ccc54bd61784e09bab454d13cefd31041ffec3aa8eeefc6e5ba`.

Pure-проверки: 20 search-тестов и 3 stderr/exec-теста успешно.
Последние запускают только маленький Python child, проверяют stdout,
отдельный stderr, exit=0 и отказ перезаписывать file/symlink.
Это проверка протокола, не native-производительности.

## Завершённая диагностика baseline

`baseline-long256k-profile/result.json`: R2, ordinary 100 MiB + 1 B,
строки по 256 KiB, native CPU 0, точные counts, unchanged source/link и
normal exit=0. Отдельный `baseline-long256k-frames.log` содержит frame profile.
Полный dense count занял 0,880 s, PgDn во время count — 196,6 ms,
видимый EOF Next — 193,4 ms, VmHWM — 119,68 MiB.
Это одиночный диагностический запуск с profiler; его нельзя подменять
обычным timing baseline или исторической таблицей R2.

`baseline-rss100-isolated` — успешная диагностика R2 со stderr isolation,
GC/frame logging и пятисекундным hold. RSS idle — 70,19 MiB,
после clear — 85,03 MiB. Native GC log фиксирует одну Full GC:
48,00→1,50 MiB, free chunks 32,00 MiB, allocated object bytes 92,75 MiB.
Frame samples показывают used heap примерно 7–49 MiB; в последней записи
38 273 024 B, `retained_cache_bytes=743360`. Frame/GC heap не равен RSS,
и этот одиночный прогон сам по себе не устанавливает происхождение всей
остаточной resident memory.

`trial-maxfree8-rss100` меняет runtime `MaxHeapFree` на 8 MiB, без frame
profiler. После первого allocation-triggered GC RSS в конце missing-query
ниже: 50,15 вместо 72,81 MiB. Но после следующих запросов и clear он снова
достиг 86,30 MiB против 85,03 MiB baseline. Единственный trial с другими
diagnostic flags не доказывает улучшение итогового residual RSS. Освобождение
free chunks после GC и момент следующей сборки — разные части поведения.
Full GC pause в trial — 8,66 ms против 4,52 ms baseline. Runtime-флаг
этого trial не принят как production-оптимизация; принудительный GC в
production не добавлен.

Предшествующий `baseline-rss100` остановлен как невалидная диагностика:
GC stderr попадал в PTY и нарушал display/screen oracle. В логе сохранён
KeyboardInterrupt; успешного result.json нет. Он не включается в timing
или утверждения о штатном завершении.

### Обычный документ: исправленная ошибка oracle

Первый `baseline-ordinary-ops` завершился **failed**, exit=143 после cleanup.
Это ошибка нового измерительного oracle, а не установленная регрессия продукта.
После Undo видимая notification занимает строку: body уменьшается с 20 до
19 строк. PgDn корректно переместил caret с `Ln 2` на `Ln 21`, первый
видимый источник — строка 20 (`R0000000018`). Oracle ошибочно требовал
прежний cold target `Ln 22` / строка 21 и дождался timeout 45 s.
Regex/glob-фазы ещё не были начаты; этот случай не показывает отказ поиска.

Новый oracle вычисляет ожидаемые caret и первую numbered source row по
**текущей** высоте body, проверяет оба значения и уникальный исходный marker.
Pure-тесты покрывают 20- и 19-строчный body; новый oracle отдельно проверен
на сохранённых реальных `undo.txt` и `failed.txt` этого случая.
Первые завершённые фазы остаются диагностическими данными failed run:

| Ordinary, 100 MiB, строки 256 KiB | Wall фазы, ms | Input → подтверждённый экран, ms |
| --- | ---: | ---: |
| Первый PgDn | 209,5 | 209,2 |
| Повторный PgDn | 195,6 | 195,3 |
| End, полный `Col 262144` и настоящий tail | 13,2 | 12,9 |
| Home | 12,6 | 12,4 |
| Edit / Undo | 76,9 / 68,7 | 76,5 / 68,5 |

Корпус — 104 857 601 B, SHA
`6e2e6c3b7d68480a29acd6f31ef02fef2272b21e6c6ce39bc34fff3577bb84f1`.
Source bytes/identity, link, binary/harness hashes и native CPU 0 подтверждены;
штатного завершения всего probe здесь нет. Отдельный успешный повтор
`baseline-ordinary-ops-r2` с исправленным oracle приведён в финальной паре ниже.

### Log: 8 MiB в одной строке

`baseline-log-end8m` — **ok**, native CPU 0, normal exit=0,
source/link/hash proofs сохранены. Файл 100 MiB + 1 B, 12 полных длинных
строк и дополнительные короткие строки. Полная история — 81 строка.
Оба End показали уникальный настоящий tail исходной строки 2;
оба Home вернули её head. Numeric Ln/Col для этого read-only view отсутствует.

| Log, строки 8 MiB | Wall фазы, ms | Input → подтверждённый body, ms |
| --- | ---: | ---: |
| Первый End | 178,5 | 178,0 |
| Первый Home | 1120,4 | 1120,1 |
| Повторный End | 129,3 | 128,9 |
| Повторный Home | 630,1 | 629,8 |

VmHWM — 267,80 MiB; RSS после последнего Home/двухсекундного idle —
174,02 MiB. Corpus SHA:
`38618efabde070bab1c08b69317e0e249d79875bad7be5e95bde1afa12d55b23`.
Это полная успешная baseline-сцена End/Home; поиска и правок в ней нет.

## JVM: аллокации построителя render plan

[RenderPlanAllocationProbe.java](RenderPlanAllocationProbe.java) изолирует
построение плана для фиксированного ASCII model 20×80 внутри терминала 22×100.
Viewport и query постоянны; меняется только status count. На каждом кадре
проверяются полный видимый текст и число spans; план уходит в volatile field.
Есть empty-query control и dense `a` с 1600 видимыми spans. После 500 warmup
кадров измерены отдельные интервалы 500 и 1000 кадров. Ни файловых чтений,
ни CellBuffer rasterization, widgets, терминального I/O или native UI в
измеряемом участке нет.

Java 25.0.4, `-Xmx256m -XX:+UseSerialGC -XX:ActiveProcessorCount=1`,
одинаковый JFR profile. Аллокации берутся из current-thread counter;
forced GC до/после интервала исключён из byte/CPU measurement. Это
component diagnostic с JFR, не полное приложение и не native RSS/latency.

Before использует frozen baseline jars. В after изолированно перекомпилирован
только текущий `RenderPlanBuilder` против **тех же** jars и того же probe;
зависимости и прочие production-классы остаются frozen. Артефакты:
`render-allocation-before.json/.jfr`,
`render-allocation-after-isolated.json/.jfr`,
`render-allocation-isolated-source.json`. Зафиксированы SHA builder
`295e53ae59697cd52260ec2b5b36988a2253caf4219788718326732773bd8ef9`
и probe `ff6407e01927157ee42952047e4c3f6e67e15609816aa522796f1398142bf0f6`.

| 1000 кадров | Before, B/frame | Isolated after, B/frame | CPU before → after, ms |
| --- | ---: | ---: | ---: |
| Empty query | 22 256 | 18 148 | 37,29 → 34,93 |
| Dense `a`, 1600 spans | 147 600 | 32 080 | 53,34 → 31,91 |

Dense allocation за кадр ниже примерно в 4,6 раза; checksum и полные
видимые spans совпадают. После forced GC абсолютный heap остаётся около
6 MiB в обеих версиях. Эти результаты показывают снижение временных
объектов, а не уменьшение native RSS на тот же объём.

JFR before выделяет `clipSpans` (25,22%), lambda в `RenderPlanBuilder`
(19,78%) и `ArrayList.grow` (15,66%) в sampled allocation pressure.
Это веса JFR-выборки, не точные доли всех allocated bytes или retained heap.
В рабочем варианте добавлено ограниченное повторное использование clipped
spans; их удержание входит в существующий per-tab memory allowance.
CellBuffer не переиспользуется. Итоговая native-матрица должна отдельно
установить влияние всего изменения на RSS и отклик.

После полного `installDist` повторён тот же probe с полным текущим набором
33 jars; frozen копия — `after-jvm/lib`, hashes — `after-jvm/manifest.json`.
Этот full-JVM control относится к F1; он не выдаётся за измерение F2.
`render-allocation-after-full.json` подтверждает dense 32 080 B/frame
и empty 18 003 B/frame на 1000 кадрах с теми же checksum/span checks.
В этом запуске JFR выключен: CPU dense 32,87 ms и empty 29,55 ms служат
отдельным after-only контролем, а не matched сравнением с JFR before.
Первый `render-allocation-after-full.log` содержит AssertionError preflight
из-за ошибочного пути к jars и не является измерением. Успешный повтор
сохранён как `render-allocation-after-full-r2.log` и указанный JSON.

## Границы изменений рабочего варианта

Обычный unwrapped viewport подготавливает холодные страницы и полные точные
метрики одним worker batch вместо отдельного owner/worker ожидания для каждой
строки. Batch ограничен 128 строками и целевыми 8 Mi UTF-16 units; отдельная
очень большая строка сохраняет полный canonical путь. Модель не заменяется
prefix, точные Unicode width/caret и edit/Undo остаются прежними. Полная
генерация wrapped row starts этим изменением не перенесена с owner.

Для read-only End без активного запроса добавлен portable chunk cursor;
файловая реализация остаётся в storage-jvm. Worker проходит **всю** строку
для точной геометрии, удерживая unfinished grapheme до 64 Ki UTF-16 units
и suffix до 256 Ki units. Значит ограничен объём удерживаемого текста,
а не асимптотическое время End. Используются canonical grapheme boundaries,
source offsets и tab columns. Oversized grapheme и неподдерживаемый путь
возвращаются к точной полной строке; поиск на suffix тоже требует полного
canonical текста. Native Log-сцена без поиска проверяет именно этот путь.

Конечные regex и glob без `*`, для которых доказан ограниченный lookahead,
могут подсвечивать видимый prefix без чтения всей длинной строки. Примеры —
regex `a.a`, `[a-z]{1,3}` и glob `a?a`. Начальный `^` сохраняет исходный
нулевой origin. Конечный `$`, lookarounds/backrefs, неизвестные конструкции,
неограниченные повторения и glob `*` остаются на полном пути с прежними
work limits. Полный count/navigation не сокращается до prefix.

Временные spans render plan переиспользуются в ограниченном per-tab cache;
их удержание входит в прежний allowance. Preview cache удаляет source roots,
которые больше не входят в текущий available head/tail/viewport. Это pruning
устаревших ссылок внутри вкладки: открытые вкладки сохраняют собственные
документы и кэши. Измеренный масштаб RSS приведён в отдельных F1/F2 таблицах ниже.

## Завершённые native-сравнения F1

### Ordinary: полный viewport, edit/Undo и конечные patterns

`baseline-ordinary-ops-r2` и `after-ordinary-ops` оба **ok**, native CPU 0,
normal exit=0, одинаковый corpus SHA `6e2e6c3b…bb84f1`, точные source/link
proofs. Обе половины используют исправленный probe SHA `74a54b75…253920`.
Задержки ниже — input send до подтверждённого body/status/style, ms;
они включают терминальную доставку и screen parsing.

| Ordinary 100 MiB, строки 256 KiB | Baseline R2 | Follow-up F1 |
| --- | ---: | ---: |
| Первый / повторный PgDn | 214,1 / 184,9 | 122,3 / 131,6 |
| Повторный PgUp | 190,2 | 131,2 |
| PgDn после Undo, current-height oracle | 257,4 | 221,1 |
| End: точный полный столбец + tail | 13,0 | 10,6 |
| Home | 12,9 | 10,8 |
| Edit / Undo | 71,1 / 68,1 | 94,6 / 90,9 |
| Regex `a.a`: field / все видимые highlights | 40,8 / 49,9 | 39,3 / 48,8 |
| Regex: PgDn | 321,6 | 270,7 |
| Glob `a?a`: field / все видимые highlights | 13,4 / 22,2 | 14,5 / 24,1 |
| Glob: PgDn | 147,2 | 113,2 |
| VmHWM, MiB | 142,25 | 134,81 |
| RSS после final idle, MiB | 113,21 | 123,93 |

Все 1632 regex- и 1734 glob-visible cells подсвечены в обеих версиях;
после scroll подсветка проверена снова. Полный count в этих pattern-фазах
не требуется и не объявляется завершённым. Прокрутка быстрее в этих парах,
но edit/Undo и residual RSS выше, а сам ввод finite patterns почти прежний.
Одиночная пара не определяет устойчивость этих различий.

Удорожание Edit/Undo стало основанием для F2: batch после изменения одной
строки повторно строил метрики всех 21 строк и ещё раз меняющуюся строку
после initial geometry preparation. F2 сохраняет fences и immutable capture,
и переиспользует уже известные неизменённые метрики и initial
completed metric. Числа F1 сохранены отдельно от повтора F2.

### Read-only Log: настоящий конец строки 8 MiB

`after-log-end8m` также **ok**, CPU 0, source/link/hash proofs и exit=0.
Тот же corpus SHA `38618efa…d55b23`, полная история 81 строка,
End/Home подтверждены настоящими tail/head исходной строки 2.
Log-ветвь протокола осталась прежней; baseline имеет исходный probe SHA
`88dc76b6…ba130`, after — SHA `74a54b75…253920` после исправления только
ordinary post-Undo oracle и его диагностических mode phases.

| Log, строки 8 MiB | Baseline R2 | Follow-up F1 |
| --- | ---: | ---: |
| Первый End, ms | 178,0 | 134,1 |
| Первый Home, ms | 1120,1 | 1058,5 |
| Повторный End, ms | 128,9 | 107,3 |
| Повторный Home, ms | 629,8 | 153,7 |
| VmHWM, MiB | 267,80 | 197,75 |
| RSS после final idle, MiB | 174,02 | 194,85 |

Пик и повторный Home ниже, но первый Home всё ещё около секунды,
а residual RSS выше. Streaming End ограничивает удерживаемый suffix;
он не обещает постоянное время и не устраняет прочую геометрию viewport.

### Полный поиск и остаточный RSS

Matched long-line frame profile и short-line GC/frame diagnostics завершены
на обоих executable с теми же corpus/режимами. Их flags перечислены в argv;
это отдельные диагностики, не обычные timing cases.

| Диагностика | Baseline R2 | Follow-up F1 |
| --- | ---: | ---: |
| Ordinary 256 KiB: dense count 104 590 273, s | 0,880 | 0,886 |
| Pending PgDn / видимый EOF Next, ms | 196,6 / 193,4 | 171,4 / 111,8 |
| VmHWM / RSS после clear, MiB | 119,68 / 89,25 | 112,56 / 90,64 |
| ASCII short 100 MiB: dense count 91 226 029, s | 0,909 | 0,849 |
| Short: allocated object bytes, MiB из GC log | 92,75 | 78,76 |
| Short: Full GC pause, ms | 4,52 | 3,26 |
| Short: RSS после clear, MiB | 85,03 | 72,57 |

В обоих short diagnostics одна allocation-triggered GC дала 48→1,5 MiB
и 32 MiB free chunks. Последний frame used heap — 38 273 024→27 262 976 B,
`retained_cache_bytes=743360` в обеих версиях. Уменьшилась цена временных
объектов, но фиксированный cache counter не объясняет весь RSS. Контроль
`MaxHeapFree=8 MiB` выше не принят в production. Ни одна из этих сцен
не доказывает отсутствие утечек.

Обычные cases без GC/frame flags, уже завершённые на follow-up F1:

| Полный поиск | ASCII 1000 MiB | Unicode 100 MiB |
| --- | ---: | ---: |
| Dense count | 912 261 037 | 45 088 725 |
| Dense / absent / rare count, s | 11,334 / 7,651 / 7,472 | 1,211 / 1,268 / 1,276 |
| Field / все видимые highlights, ms | 5,4 / 8,1 | 7,4 / 10,6 |
| Pending PgDn / видимый EOF Next, ms | 8,8 / 24,6 | 7,0 / 28,4 |
| VmHWM / RSS после clear, MiB | 89,84 / 84,91 | 81,20 / 79,13 |

Оба outcome=ok, полный scope=scanned, absent=0, rare=1, все видимые
совпадения подсвечены; native CPU 0, исходные bytes/SHA/link и exit=0
подтверждены. После clear за 2 s CPU — 0,00/0,01 s соответственно.
Это after-only проверки полного поиска; свежего matched baseline для них
в этом цикле нет.

### Независимые вкладки, paste и live Log

`after-multi-3x1000`: три отдельных disk files по 1 048 576 001 B,
разные inode и open paths, source proofs каждого файла совпали.
Active-only count 912 261 037 — 14,138 s; All tabs **2 736 783 111** —
28,241 s, CPU 28,22 s, scope=scanned=3 114 270 714 UTF-16 units.
Поле/все active highlights — 5,2/7,8 ms; все 1566 cells после переключения
All tabs подсвечены, pending PgDn — 5,0 ms. Новый `aa` count был активен
до Esc; UI close — 506,1 ms, worker cancel receipt unavailable, CPU за
следующие 2 s — 0,00 s. Это не вымышленное точное worker-cancel время.
VmHWM — 101,02 MiB; outcome=ok, native CPU 0, normal exit=0.

| Paste 1 048 576 B в собственный scratch | ASCII | Unicode `λ😀é` |
| --- | ---: | ---: |
| UTF-16 units payload | 1 048 576 | 524 300 |
| Подтверждённый Col | 1 048 580 | 524 304 |
| Paste → cursor status, ms | 242,7 | 314,3 |
| Save → точные bytes/SHA, ms | 11,2 | 14,6 |
| VmHWM, MiB | 57,17 | 54,12 |

Оба paste outcome=ok, native exec и exit=0; seed/payload не изменены,
сохранённый scratch — ровно 1 048 584 B с ожидаемым SHA. Это bulk input,
не скорость поиска или pure decoder throughput.

`after-log-follow1000`: outcome=ok, первый tail 51,8 ms, все восемь append
перекрыли подготовку. При refresh=250 ms append p50/p95 — 254,6/270,4 ms.
Закреплённый history viewport пережил append; возврат к tail — 4,5 ms.
Запрос полной истории → видимый полный head — 7,804 s (10,184 s от запуска).
Для backlog 10 000 строк: tail acknowledgment 32,3 ms, full-history catchup
529,4 ms, поиск middle marker — 7,191 s. Disable Log → ordinary EOF —
6,242 s. VmHWM — 98,16 MiB, swap=0, exit=0; итоговый source SHA/size
после всех append совпал с writer ledger. Быстрый tail не скрывает цену
подготовки полной истории или перехода в обычный документ.

### Отдельный memory cap 384 MiB

`after-cgroup384/search`: outcome=ok, native CPU 0, normal exit=0,
полные counts для 1000 MiB: dense 912 261 037 — 14,116 s,
absent 0 — 8,700 s, rare 1 — 9,130 s. Поле/все highlights —
7,5/11,4 ms, pending PgDn — 5,6 ms, EOF Next — 24,8 ms.
VmHWM процесса — 89,90 MiB; source/link proofs совпали.

`memberships.json` подтверждает PID 2695114 внутри заданного scope,
outside/unobserved editors отсутствуют. Все 499 cgroup snapshots сохранены:
peak всей группы — 402 653 184 B (384 MiB), memory.events max=33910,
high/oom/oom_kill/oom_group_kill=0, swap peak=0. Лимит действительно
вызывал reclaim pressure; это успешный тест под cap, а не отсутствие
давления и не 384 MiB RSS редактора. Обычные timing cases выше выполнялись
без этого жёсткого cap.

### Полный count 10 000 MiB на F1

`after-10000MiB`: outcome=ok, native CPU 0, normal exit=0.
Файл **10 485 760 001 B** подготовлен полностью за 108,770 s.
Полный dense count **9 122 611 117** — 153,312 s, CPU 153,29 s;
scope=scanned=10 380 902 398 UTF-16 units, complete=true, cancelled=false.
Поле/все visible highlights — 5,4/8,2 ms, PgDn при pending count — 5,0 ms.
VmHWM — 93,13 MiB, RSS после clear — 47,13 MiB; за 2 s после clear
CPU 0,01 s, swap=0. Corpus SHA
`927c4c0e6e41ab350971847ad4791ae0936fbe127fb65824c05afe32348193b4`,
bytes/identity/link после запуска совпали. Здесь измерен полный dense count;
другие queries на 10 000 MiB не запускались.

`matrix-status.json`: все 12 F1 tasks в done, active=null. Это завершение
промежуточной очереди F1; успешная полнота/count/source proof не отменяет
измеренного удорожания Edit/Undo, ради которого потребовалась F2.

## Итоговая версия F2

Все строки этой секции относятся только к executable SHA `cb12e6ce…43e16ce`.
Новые результаты имеют каталоги `final-*`; F1 `after-*` выше сохранены.
`final-matrix-status.json` фиксирует все 12 cases в done, active=null.
У каждого outcome=ok, один binary SHA, native exec, точные source proofs
и normal exit=0; guards не срабатывали. Capped case дополнительно имеет
положительный PID membership proof.

### Длинные строки и исправление Edit/Undo

`final-ordinary-ops` — ok, source SHA `6e2e6c3b…bb84f1`, probe
`74a54b75…253920`, native CPU 0 и normal exit=0. Значения input →
подтверждённый body/status/style, ms, с теми же точными oracles:

| Ordinary 100 MiB, строки 256 KiB | Baseline R2 | F2 |
| --- | ---: | ---: |
| Первый / повторный PgDn | 214,1 / 184,9 | 158,9 / 95,2 |
| Повторный PgUp | 190,2 | 77,4 |
| PgDn после Undo | 257,4 | 145,5 |
| End / Home | 13,0 / 12,9 | 12,1 / 12,0 |
| Edit / Undo | 71,1 / 68,1 | 66,1 / 71,9 |
| Regex: field / все visible highlights | 40,8 / 49,9 | 49,1 / 61,5 |
| Regex: PgDn | 321,6 | 138,3 |
| Glob: field / все visible highlights | 13,4 / 22,2 | 17,4 / 34,5 |
| Glob: PgDn | 147,2 | 60,7 |
| VmHWM / final idle RSS, MiB | 142,25 / 113,21 | 126,99 / 103,14 |

Edit/Undo вернулись близко к baseline после F1 94,6/90,9 ms.
Полные видимые regex/glob highlights и повторная подсветка после scroll
подтверждены. Прокрутка и память этой сцены улучшились; field/highlight
acknowledgment в F2 выше baseline. Эта native-сцена не изолирует конечный
prefix matcher от геометрии обычного документа и не измеряет full pattern count.

`final-log-end8m` — ok, та же полная история и source SHA `38618efa…d55b23`,
настоящие head/tail, native CPU 0, normal exit=0:

| Log, строки 8 MiB | Baseline R2 | F2 |
| --- | ---: | ---: |
| Первый End / Home, ms | 178,0 / 1120,1 | 199,6 / 1243,2 |
| Повторный End / Home, ms | 128,9 / 629,8 | 129,7 / 188,0 |
| VmHWM / final idle RSS, MiB | 267,80 / 174,02 | 194,92 / 194,87 |

Повторный Home и пик памяти ниже; первый End/Home не ускорились,
первый Home остаётся около 1,2 s, residual RSS выше baseline.
Ограниченный suffix End не означает одинаковый эффект для каждого перехода.

### Полные counts и RSS diagnostics

`final-long256k-profile` и `final-rss100-isolated` — ok, точные
dense/absent/rare counts, все visible highlights, source/link proofs и exit=0.

| Диагностика | Baseline R2 | F2 |
| --- | ---: | ---: |
| Ordinary 256 KiB: dense count 104 590 273, s | 0,880 | 1,021 |
| Pending PgDn / EOF Next, ms | 196,6 / 193,4 | 192,3 / 93,6 |
| VmHWM / clear RSS, MiB | 119,68 / 89,25 | 112,20 / 92,31 |
| Short 100 MiB: dense count 91 226 029, s | 0,909 | 1,010 |
| Short: allocated object bytes, MiB из GC log | 92,75 | 84,23 |
| Short: Full GC pause, ms | 4,52 | 3,80 |
| Short: VmHWM / clear RSS, MiB | 88,42 / 85,03 | 87,95 / 75,75 |

F2 не показывает ускорение полного count этих diagnostic-пар. Used heap
последнего short frame — 31 981 568 B; cache counter по-прежнему 743360 B.
RSS короткой сцены ниже, но длинной — выше baseline. В long profile
последний `/proc` sample попал в завершение процесса и содержит нули;
112,20 MiB взят как максимум фактического VmHWM по всем raw samples,
а не из этого последнего sample. Runtime GC policy не менялась.

Обычные F2 cases без profiling flags, оба ok, CPU 0, full scope=scanned,
absent=0, rare=1, точные source/link proofs и exit=0:

| Полный поиск | ASCII 1000 MiB | Unicode 100 MiB |
| --- | ---: | ---: |
| Dense count | 912 261 037 | 45 088 725 |
| Dense / absent / rare count, s | 14,153 / 8,599 / 8,568 | 1,299 / 1,381 / 1,335 |
| Field / все visible highlights, ms | 7,2 / 11,8 | 6,2 / 10,8 |
| Pending PgDn / EOF Next, ms | 9,8 / 24,7 | 6,6 / 27,0 |
| VmHWM / clear RSS, MiB | 90,86 / 85,28 | 82,57 / 80,94 |

За 2 s после clear CPU — 0,00/0,01 s. Это after-only controls F2;
быстрый field/scroll не выдаётся за завершение count до полного scope.

### Независимые вкладки, paste и live Log F2

`final-multi-3x1000` — ok: три независимых source files по 1000 MiB + 1 B
с разными inode, полными unchanged source/link proofs и native exit=0.
Active-only count 912 261 037 — 16,198 s; полный All tabs
**2 736 783 111** — 30,620 s. Все 1392 active / 1566 All tabs видимых
совпадений подсвечены, field/highlight — 6,4/11,0 ms,
pending PgDn — 5,1 ms. Новый `aa` count был активен до отмены:
UI acknowledgment 506,7 ms, worker receipt unavailable; CPU после закрытия
за 2 s — 0,01 s. VmHWM — 102,64 MiB; все три документа оставались открыты.

| Paste 1 MiB, F2 | ASCII | Unicode |
| --- | ---: | ---: |
| Paste → точный UTF-16 cursor, ms | 242,5 | 387,8 |
| Save → точные bytes/SHA, ms | 10,4 | 15,7 |
| VmHWM, MiB | 57,41 | 54,67 |

Оба outcome=ok, payload=1 048 576 B, scratch=1 048 584 B,
подтверждённые Col 1 048 580 / 524 304, seed/payload/hashes неизменны,
native exec и normal exit=0. Эти значения относятся к F2, а не прежней
F1 Unicode-вставке 314,3 ms; ускорение вставки не заявляется.

`final-log-follow1000` — ok, первый tail 57,5 ms, восемь append во время
подготовки; p50/p95 258,9/275,2 ms при refresh 250 ms. Pinned history
сохранён; полная история от запроса head — 8,753 s (11,188 s от запуска).
Backlog 10 000 строк: tail 35,1 ms, catchup 529,4 ms, поиск middle marker
8,163 s. Disable Log → ordinary EOF — 6,574 s. VmHWM — 98,54 MiB,
swap=0; writer ledger совпал с итоговыми bytes/SHA, source link прежний,
native exec и normal exit=0.

### F2 под cap 384 MiB

`final-cgroup384/search` — ok, полный dense count 912 261 037 для 1000 MiB
за 15,863 s; absent/rare — 9,960/9,803 s, правильные counts 0/1.
Поле/все visible highlights — 5,4/8,9 ms, pending PgDn — 5,5 ms,
EOF Next — 29,6 ms. VmHWM процесса 91,20 MiB, clear RSS 83,92 MiB.
Native CPU 0, source SHA/identity/link и normal exit=0 подтверждены.

Membership proof установил PID 2709876 внутри
`tuink-memory-followup-384-r2.scope`, outside/unobserved пусты.
553 snapshots: peak всей cgroup 384 MiB, memory.events max=30710,
high/oom/oom_kill/oom_group_kill=0, swap peak=0. Полный count завершён
при reclaim pressure; peak группы включает file cache и не равен RSS процесса.

### Полный giant count F2

`final-10000MiB` — ok: **10 485 760 001 B**, полная подготовка 129,967 s.
Dense count **9 122 611 117** — 165,586 s, CPU 165,41 s;
complete=true, cancelled=false, scope=scanned=10 380 902 398 UTF-16 units.
Field/все 1566 visible highlights — 5,7/9,6 ms, pending PgDn — 7,1 ms.
VmHWM — 92,69 MiB, clear RSS — 47,02 MiB, CPU за следующие 2 s — 0,00 s,
swap=0. Source SHA `927c4c0e…8193b4`, bytes/identity/link совпали,
native CPU 0 и normal exit=0. Это полный count всего файла; только dense
query измерялся на этом размере. Малая UI latency не подменяет 165,6 s
полного прохода и 130,0 s подготовки.

## Повторяемая матрица

Ниже команды для одного выбранного бинарника. Каждый запуск получает новый
каталог. `FINAL_BINARY` обозначает сохранённый executable с соседним
`.build.json`, `NEW_ROOT` — новый каталог на диске. Запуски выполняются
последовательно; `--remove-fixtures` не применяется.

| Случай | Параметры сверх binary/output-root | Обязательный oracle |
| --- | --- | --- |
| ASCII 10 000 MiB | `--size-mib 10000 --kind ascii --mode ordinary --stage ready --policy fixed --operations dense,scroll,clear --require-all-highlights --cpu 0 --timeout 900 --hold-seconds 2` | Полный dense count 9 122 611 117; scope/scanned всего файла; все видимые подсветки; PgDn при pending count |
| ASCII 1000 MiB | `--size-mib 1000 --policy fixed --operations dense,missing,rare,cancel,clear,scroll --require-all-highlights --cpu 0 --timeout 900 --hold-seconds 2` | Полный dense count 912 261 037; absent=0, rare=1, scroll/cancel/clear |
| Unicode 100 MiB | `--size-mib 100 --kind unicode --mode ordinary --stage ready --policy fixed --operations dense,missing,rare,cancel,clear,scroll --require-all-highlights --cpu 0 --timeout 900 --hold-seconds 2` | Точные dense/absent/rare counts; все видимые подсветки; видимый EOF Next; отмена и RSS после clear |
| Три независимые вкладки | `multi_tab_search_probe.py --size-mib 1000 --tabs 3 --cpu 0 --timeout 900 --hold-seconds 2` | Три разных файла, active-only и полный All tabs count 2 736 783 111; scroll, отмена, source proofs всех вкладок |
| ASCII paste 1 MiB | `native_paste_probe.py --paste-bytes 1048576 --kind ascii --cpu 0 --timeout 180` | Точный UTF-16 cursor; Save до ожидаемых bytes/SHA; normal exit |
| Unicode paste 1 MiB | `native_paste_probe.py --paste-bytes 1048576 --kind unicode --cpu 0 --timeout 180` | Точный UTF-16 cursor с supplementary symbols; Save до ожидаемых bytes/SHA; normal exit |
| Ordinary 256 KiB + frame profile | `--size-mib 100 --line-bytes 262144 --policy fixed --operations dense,missing,rare,cancel,clear,scroll --require-all-highlights --cpu 0 --timeout 900 --hold-seconds 2 --native-arg=--profile-file --native-arg=NEW_PROFILE` | Полный count; pending PgDn; видимый EOF Next; RSS после clear; отдельный profiler log |
| Short 100 MiB + GC/frame diagnostics | `--size-mib 100 --policy fixed --operations dense,missing,rare,cancel,clear,scroll --require-all-highlights --cpu 0 --timeout 900 --hold-seconds 5 --native-stderr-log --native-arg=-XX:+PrintGC --native-arg=-XX:+VerboseGC --native-arg=-XX:+PrintGCSummary --native-arg=--profile-file --native-arg=NEW_PROFILE` | Counts/source/exit и отделённые GC/frame logs; это диагностическая пара |
| Live Log 1000 MiB | `log_follow_benchmark.py --size-mib 1000 --updates 8 --refresh-ms 250 --catchup-lines 10000 --cpu 0 --timeout 900` | Append, pinned head, полная история/backlog, disable Log, source ledger, exit=0 |
| Cap 384 MiB, search 1000 MiB | Wrapper ниже; search `--size-mib 1000 --policy fixed --operations dense,missing,rare,cancel,clear,scroll --require-all-highlights --cpu 0 --timeout 900` | Полные counts; editor membership внутри scope; cgroup events/swap, exit=0 |

В строках без имени скрипта используется `search_resource_benchmark.py`.
Для обычных search/multi-tab установлены `--rss-limit-mib 768
--min-available-mib 2048 --sample-ms 20`; cap-сцена оставляет defaults
1536/2048 MiB, hold=0,5 s, а реальную память ограничивает cgroup.
Paste сохраняет собственные guards 1024/512 MiB, live Log — 1536/2048 MiB.
Для нового самостоятельного повтора следует дополнительно
сохранить host/cgroup preflight, убедиться в достаточном месте под snapshots
и использовать тот же CPU/SDK/compiler contract для обеих половин пары.

Все measured argv сохранены в `matrix-tasks.json` и каждом result.
Для capped case сначала создаётся отдельный scope; повтор использует новое
имя unit и новые каталоги:

```bash
systemd-run --user --scope --unit=tuink-followup-repeat-384 \
  -p MemoryMax=384M -p MemorySwapMax=0 \
  python3 -B verification/performance/resource_scope_probe.py NEW_SCOPE_OUTPUT -- \
  python3 -B verification/performance/search_resource_benchmark.py \
  --binary FINAL_BINARY --output-root NEW_SCOPE_OUTPUT/search \
  --size-mib 1000 --policy fixed \
  --operations dense,missing,rare,cancel,clear,scroll \
  --require-all-highlights --cpu 0 --timeout 900
```

Отдельный focused [long-line probe](long_line_operations_probe.py):

```bash
python3 -B verification/performance/long_line_operations_probe.py \
  --binary FINAL_BINARY --output-root NEW_ROOT \
  --size-mib 100 --line-bytes 262144 --mode ordinary --cpu 0 --timeout 180 \
  --hold-seconds 2 --rss-limit-mib 768 --min-available-mib 2048
```

Он проверяет cold/warm PgDn/PgUp с повторением точных caret/viewport,
End до **полного** столбца строки с одновременным показом уникального
настоящего tail marker и Home, edit/Undo с восстановлением
исходного текста, PgDn после Undo с точными caret/body по текущей высоте,
конечные regex `a.a` и glob
`a?a` со всеми видимыми подсветками, scroll и состояние после закрытия
поиска. Временная правка затрагивает только собственный новый corpus и
отменяется до завершения; disk source должен остаться побайтно прежним.
Pattern-фазы не требуют полного count: видимая подсветка и быстрый scroll
не объявляются доказательством полного поиска.

Режим `--mode log --size-mib 100 --line-bytes 8388608` проверяет полную
историю, затем cold/warm End до уникального **настоящего** tail marker
первой длинной строки и Home к её head marker. Он принимает положительные
и отрицательные номера Log-строк. Numeric Ln/Col в Log отсутствует:
oracle — реальный numbered body row с уникальным marker, не вымышленный
caret status. Поиск и правки в этой Log-сцене не выполняются. Корпус
содержит 64 короткие строки дополнительно, чтобы viewport мог поставить
длинную строку первой даже при 8 MiB на строку. Восемь pure-тестов проверяют
точные bytes/ширину и уникальность tails корпуса, signed Log oracle,
status/mode acknowledgments и отказы до запуска процесса. Отдельно проверен
случай, когда numeric caret опубликован раньше подготовки viewport:
такой экран ещё не подтверждает End. Первые baseline использовали SHA
`88dc76b6ac1c89de1775b9517f5c7d7c720606f3f8c895f6983602b24b0ba130`;
после исправления post-Undo geometry oracle заморожен SHA
`74a54b7552550fea93b5dd5f8b87810edae1088fb22534a71a6364d498253920`.

## Исправление sampler после измерений

Обе native-матрицы завершились до следующей правки harness. В последнем
`final-long256k-profile` sample были RSS/HWM=0, Threads=1, примерно за
3 ms до supervisor exit receipt. Предыдущие samples сохраняли VmHWM
112,203125 MiB. Причина в отдельных чтениях `/proc/exe`, `stat` и `status`:
после проверки native exec процесс может завершать освобождение address
space, а `status` уже не содержать VmRSS/VmHWM. Прежний `values.get(..., 0)`
превращал отсутствие поля в синтетический нулевой показатель.

Теперь sample без **любого** из VmRSS/VmHWM пропускается с возвратом последнего
полного sample. Явно присутствующие нули остаются допустимыми, CPU ticks,
RSS/host guards и native exec check не меняются. Pure regression tests
воспроизводят полноценный sample, каждое отсутствующее поле/оба поля при
exit и явно нулевые values. Все 22 search harness tests прошли.

Post-measurement harness SHA:
`1513579f19e2d792e774813d64df4a8fb4c568a21c8e016f55f2604708ecae39`.
Raw results, samples и их записанные hashes **не переписаны**: F1/F2
использовали прежний SHA `0d645676…72a5`. Таблицы VmHWM этого отчёта
берут максимум фактических kernel high-water values по samples/phase receipts.
Новая правка улучшает будущую отчётность, не поведение или числа F2.

## Ограничения выводов

F2 прошёл полную функциональную/resource матрицу. Matched ordinary viewport
показывает более быстрые scroll и меньшие peak/residual RSS; Edit/Undo близки
к baseline после исправления F1. Однако full count в diagnostic-парах,
finite-pattern field/highlight acknowledgment и первый Log End/Home не
ускорились. У Log 8 MiB ниже пик и повторный Home, но residual RSS выше;
у short 100 MiB clear RSS ниже, у ordinary 256 KiB — выше baseline.
Это одиночные прогоны на workstation, не распределение задержек, не
изолированная оценка каждого изменения и не доказательство отсутствия утечек.
Неограниченные regex,
конечный `$`, lookarounds и glob со `*` требуют отдельного полного контракта;
проверка конечных prefix patterns не распространяется на них.
