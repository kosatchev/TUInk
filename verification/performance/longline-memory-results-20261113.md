# Длинные строки и память: проверка 13.11.2026

Состояние: изменения viewport-cache и потокового окна реализованы; общий
`check`, `perfHarnessTest`, `installDist`, повторная native-сборка и основная
native-матрица пройдены. В последовательной Log-паре первый Home занял
47,17 вместо 1160,49 ms, RSS после idle — 106,06 вместо 186,65 MiB.
JVM подтвердил устранение лишних полных чтений и аллокаций. Обычные задержки
смешанные: PgUp медленнее в основных парах, после отдельного settling-контроля
94,66 → 100,05 ms. Универсальное отсутствие latency-регрессий не подтверждено.

Цикл продолжает [проверку CPU загрузки и recovery](loading-cpu-and-recovery-results-20261113.md)
и разбирает оставшуюся задержку Home на строках 8 MiB, полные чтения строк
при горизонтальном просмотре и память после возврата в начало. Раннее
редактирование в объём не входит.

## Baseline и артефакты

Корень измерений — `build/performance/longline-memory-cycle`.
Baseline этого цикла уже содержит предыдущие изменения загрузки и recovery.
Он зафиксирован до новых изменений длинных строк:

- `before-native/tuink`: FF4, SHA-256
  `ff4a716586862cf2608a4791dc31fcb4154ab1d8c37bf43a906b1965cd1f1ff2`.
  Receipt `before-native/tuink.build.json` соответствует binary hash;
  source commit — `4fd2b2bcb12b109680a2c1e5f5bbfe2464167dd8`, `dirty=true`,
  source tree SHA — `141e64264219151e7660c18c4ae8c6d07b4420f24f73a29796f581d94a76d503`.
  Это сохранённый результат предыдущего цикла, **не исторический F2**.
- `baseline-source.json`: checkout/status и SHA runtime sources на границе
  этого цикла. Dirty checkout явно учитывается; один commit не описывает
  все измеренные изменения.
- `before-jvm/lib` и `after-jvm/lib`: по 33 замороженных runtime jars;
  соседние `manifest.json` содержат SHA каждого файла. Между manifest
  изменился `tui-0.20.0.jar`; storage/session jars относятся к одной базе.
- `preview-home-{before,after}-{profile,timing}`: JSON реального provider/cache,
  в режиме `profile` также `cpu.jfr`. Для before профиль экспортирован
  в `samples.json`, разбор сохранён в `analysis-summary.json`.
- `after-native/tuink` и receipt: SHA-256
  `8925e5a35abef94c645abf9cf4a656d94e2eec0cdbba1be53628b3beec41ad0b`.
  `final-native-provenance.json` фиксирует source commit `4fd2b2bcb12b109680a2c1e5f5bbfe2464167dd8`,
  `dirty=true`, tree SHA `29235163bff4752e302d9e587e91ac210748ef7d70158a91af4c6819807648b6`;
  receipt создан `2026-11-13T09:47:55.444223325Z`.
- `*-execution.json`/`*.jsonl`: фактические argv, exit и результаты guard.
  `native-source.*` относятся к первому, невалидному native build attempt;
  `native-repeat-source.json`, `.diff`, `.zip` фиксируют входы успешного
  повтора. `native-repeat.log`/`.json` сохраняют его результат.
- `final-acceptance.json`: сводка 18 native scenarios, source proofs,
  matching receipts, normal exit=0 и отсутствие guard failures. Runtime/test
  Java и 33 frozen jars сверены с native receipt; SHA отдельных ignored
  diagnostic wrappers сохранены в `diagnostic_scripts`.

| Корпус | Bytes | Логические строки | SHA-256 |
| --- | ---: | ---: | --- |
| Log, строки 8 MiB | 104857601 | 81 | `38618efabde070bab1c08b69317e0e249d79875bad7be5e95bde1afa12d55b23` |
| Ordinary control, строки 256 KiB | 104857601 | 468 | `6e2e6c3b7d68480a29acd6f31ef02fef2272b21e6c6ce39bc34fff3577bb84f1` |

Оба корпуса содержат уникальные маркеры начала и настоящего конца каждой
длинной строки. Повторно используются неизменяемые fixtures предыдущего
цикла; проверка SHA и чтение для проверки могут прогреть page cache.

## Что подтвердил профиль

End уже читал потоковый suffix только для строки, в которой выполнялась
команда. После перехода к её концу глобальная горизонтальная позиция
передавалась остальным видимым строкам. На позиции около 8 MiB старый
prefix budget переключал их на полное `readLine` с построением geometry.
Немедленный Home заставал этот batch занятым и ждал ненужную дальнюю работу.

В `immediate-home-0` before JFR: 986,25 ms wall, 514,33 ms worker CPU,
пять полных чтений, 42026112 возвращённых UTF-16 units и 172218920 B
worker allocations. В 80 worker CPU samples видны `PagedFileText.decodePage`,
`encodedBytes`, `readLine`/`streamingPage`, `LineGeometry.visible`/`remember`
и grapheme traversal. Это подтверждает чтение, материализацию текста
и подготовку geometry, а не только ожидание терминала.

В 195 allocation samples этой фазы sampled weight — 172209568 B;
168786024 B приходится на `byte[]`. Крупнейшие allocation frames:
`String.substring` — 85276944 B, `Arrays.copyOfRange` — 42077984 B,
`PagedFileText.decodePage` — 33658744 B. Sampled weights показывают
давление аллокаций; это не точные размеры удерживаемого object graph.
Точные worker allocation counters приведены отдельно.

End тоже создавал лишние временные копии: каждый ASCII chunk копировался
целиком перед отбрасыванием старых частей suffix. Ограниченное удержание
окна само по себе не ограничивало общий объём временных аллокаций.

## Изменения

Runtime изменения ограничены
[`PreviewReadCache.java`](../../apps/tuink/terminal-ui/src/main/java/dev/tuink/tui/PreviewReadCache.java)
и [`EndLineWindow.java`](../../apps/tuink/terminal-ui/src/main/java/dev/tuink/tui/EndLineWindow.java).

- Изменение плана viewport кооперативно отменяет устаревший batch через
  `StorageOperation.requestCancellation()`. Активный worker остаётся занят
  до фактического завершения; результат отменённой работы отбрасывается,
  затем готовится актуальное окно. Повтор одного плана не отменяет сам себя.
  Именно замена viewport не вызывает thread interrupt или `Future.cancel(true)`
  для общей file source; существующий shutdown/close путь здесь не переопределён.
- Дальняя горизонтальная позиция каждой видимой строки готовится через
  потоковый `readViewport`. Ранние chunks участвуют в точных координатах,
  а опубликованный retained text содержит окно завершённых graphemes.
  Незавершённая grapheme временно переносится между chunks во время чтения.
  Чтение останавливается после доказанного покрытия правой границы.
- `sourceOffset` и visual column остаются абсолютными. `sourceLength=-1`
  сохраняется до настоящего EOF; середина строки не объявляется её концом.
  Соседние горизонтальные позиции используют подготовленное окно.
  Переход влево за retained origin запрашивает предшествующий текст.
- Линейный ASCII End копирует suffix с overscan 1024 units вместо полного
  chunk. Полные offset/column totals сохраняются; последняя pending unit
  остаётся для grapheme, которую может продолжить следующий chunk.
  После Unicode или таба с нелинейной шириной этот shortcut не применяется.
- Сохраняется текущий canonical fallback для слишком большой grapheme,
  неподдержанного потокового источника и поиска, которому нужен полный
  контекст. Search horizon и full-line режим не получают усечённую строку
  под видом полной.

Storage, размеры sparse index, decoder, SHA, snapshot, Undo и recovery
в этом цикле не изменялись. Закрытие или усыпление вкладок не использовалось.
`System.gc()` есть только в диагностическом helper вне таймеров; в production
принудительный GC не добавлен.

## Методика JVM

[`PreviewHomeProbe.java`](PreviewHomeProbe.java) использует настоящий
`JvmDocumentStorage`, file-backed source и `PreviewReadCache`. После полной
загрузки provider rebuildable caches освобождаются вне viewport-таймеров.
Один cache и worker обслуживают 20 строк, начиная с zero-based строки 1;
ширина — 108 колонок. После начального head выполняются два End/Home цикла.
End подтверждается до готовности дальнего viewport остальных строк;
перед Home такой viewport намеренно ставится в работу.

Java `25.0.4+7-LTS-jvmci-b01`, `-Xmx1024m -XX:+UseSerialGC
-XX:ActiveProcessorCount=1`, affinity CPU 0. Для before/after выполняются
по одному отдельному процессу `profile` и `timing`; это не распределение
задержек и не серия независимых cold-disk опытов. JFR меняет стоимость
работы, поэтому режимы приведены раздельно. Начальные вызовы включают JIT
и загрузку классов. `settled-home` содержит намеренное ожидание около 250 ms.

Wall — время helper до готовой geometry, без терминального transport.
Worker CPU/allocations относятся к document-IO потокам; завершившиеся
потоки в counters не входят. Process CPU включает остальные потоки и имеет
системную дискретность; округлённый ноль не означает отсутствие работы.
Provider counters считают вызовы API и декодированные UTF-16 units,
а не физическое чтение диска. Во время timed phase heap содержит мусор.

После settling, **до canonical validation**, диагностический GC измеряет
heap с живыми cache и provider. Затем вне таймеров End geometry целевой
строки `FIRST` и Home geometry всех 20 видимых строк сверяются с canonical
полными строками по glyphs и координатам.
После закрытия cache, освобождения provider caches и ещё одного GC
фиксируется финальный heap. Canonical validation успевает загрузить другие
классы и создать другие долгоживущие объекты: разность live/closed heap
не является точным размером retained graph. В обоих режимах обеих версий
`outcome=ok`, exit=0, исходный SHA/bytes/file identity/mtime сохранены.

## JVM без JFR

Wall и worker CPU — ms; allocations — MiB, `1 MiB = 1048576 B`.

| Фаза | Wall before | Wall after | Worker CPU before | Worker CPU after | Alloc before | Alloc after |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Initial head | 89,47 | 68,60 | 23,91 | 16,38 | 2,410 | 2,329 |
| End 0 | 375,11 | 434,56 | 173,57 | 196,49 | 16,452 | 2,432 |
| Immediate Home 0 | 1033,29 | 8,98 | 535,38 | 0,67 | 164,241 | 0,132 |
| End 1 | 212,14 | 100,74 | 99,27 | 46,15 | 16,399 | 2,379 |
| Immediate Home 1 | 277,59 | 3,68 | 146,47 | 0,43 | 66,495 | 0,132 |

Process CPU before → after: Home 0 — 1030 → 10 ms, Home 1 — 280 → 0 ms;
End 0 — 380 → 430 ms, End 1 — 210 → 110 ms. Первый End в этом одном timing
запуске стал медленнее; универсальное ускорение End по нему не утверждается.
Подтверждено уменьшение его transient allocations при сохранённом проходе
до настоящего EOF.

## JVM с JFR

| Фаза | Wall before, ms | Wall after, ms | Worker CPU before, ms | Worker CPU after, ms | Alloc before, MiB | Alloc after, MiB |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Initial head | 92,38 | 86,48 | 20,74 | 19,58 | 2,405 | 2,325 |
| End 0 | 448,03 | 378,69 | 203,84 | 165,26 | 16,439 | 2,440 |
| Immediate Home 0 | 986,25 | 7,70 | 514,33 | 0,50 | 164,241 | 0,132 |
| End 1 | 175,80 | 111,70 | 78,35 | 51,80 | 16,395 | 2,379 |
| Immediate Home 1 | 281,26 | 2,49 | 135,37 | 0,32 | 66,495 | 0,132 |

Следующие provider counts совпали в `profile` и `timing`.

| Фаза | Full reads before → after | Prefix reads before → after | Returned UTF-16 units before → after |
| --- | ---: | ---: | ---: |
| Initial head | 0 → 0 | 20 → 20 | 107977 → 107977 |
| End 0 | 0 → 0 | 0 → 0 | 8388607 → 8388607 |
| Home 0 | 5 → 0 | 17 → 1 | 42026112 → 8300 |
| End 1 | 0 → 0 | 0 → 0 | 8388607 → 8388607 |
| Home 1 | 2 → 0 | 17 → 1 | 16860291 → 8300 |

Каждый End открыл один chunk cursor до EOF в обеих версиях. В этих after
запусках более быстрое возвращение Home не сопровождается фоновым полным
чтением: в 250 ms фазы `settled-home` worker CPU/allocations и все provider
deltas равны нулю; после неё worker не занят.

## Удерживаемая память JVM

| Режим | Показатель после settling | Before | After |
| --- | --- | ---: | ---: |
| Без JFR | Cache retained UTF-16 units | 25248898 | 107977 |
| Без JFR | Live heap после GC, MiB | 70,329 | 4,095 |
| Без JFR | Provider streaming cache, B | 67140288 | 27080 |
| Без JFR | Closed/released heap после validation и GC, MiB | 5,440 | 5,826 |
| JFR | Cache retained UTF-16 units | 25248898 | 107977 |
| JFR | Live heap после GC, MiB | 71,056 | 4,992 |
| JFR | Provider streaming cache, B | 67140288 | 27080 |
| JFR | Closed/released heap после validation и GC, MiB | 8,021 | 6,920 |

Interactive provider cache — 0 B, index — 296 B и cache limit — 268454240 B
во всех четырёх запусках. Provider cache bytes — расчётные бюджетные веса,
а не измеренный heap: для страницы `weight = 4096 + units*8 + lines*256`.
Их нельзя складывать с live heap как независимые физические аллокации.
Retained source count остаётся 1 в этом опыте с одним неизменным source;
удержание прежних log revisions при append/churn здесь не проверяется.
До изменения удерживались полные длинные строки в cache и rebuildable
pages provider, после — окна.
Это наблюдаемые удерживаемые данные, а не доказательство утечки: ресурсы
предусмотренно живут вместе с открытым документом.

Низкий live JVM heap не определяет native RSS. SerialGC может оставлять
освобождённые chunks и committed heap у процесса; RSS также включает code,
stacks и native allocations. Утечку нельзя объявлять по одному residual RSS,
а уменьшение RAM приложения нельзя выводить только из JVM allocation counts.

## Native: последовательная Log-пара

[`long_line_operations_probe.py`](long_line_operations_probe.py) подтверждает
реальный native exec и affinity CPU 0, PTY 24×120, `-Xmx1024m`. В log режиме
перед командами проверяется открытие всей истории; End подтверждается
уникальным настоящим tail marker нужной логической строки, Home — её началом.
Numeric caret status в read-only поверхности отсутствует и не подменяется
выдуманными координатами. Cold/warm означают первый/повторный вызов.
Отклик считается от отправки input до подтверждённого экрана; final RSS
снят после 2 s idle. Sampling — 20 ms, CPU tick — 10 ms.

Основное сравнение — `paired-before-log-8388608` и
`paired-after-log-8388608`, выполненные подряд в таком порядке с одинаковыми
fixture, harness, CPU и heap budget. `native-matrix.json` — exit=0,
162,77 s, guard отсутствует. Matrix включает четыре long-line cases,
отдельный GC diagnostic, search ordinary/log, follow и render. Успешный
exit подтверждает сценарные oracles, но не отсутствие замедления.

| Native Log 8 MiB | FF4 before | After |
| --- | ---: | ---: |
| Full history ready, ms | 1298,26 | 1282,38 |
| First End acknowledgment, ms | 159,41 | 116,11 |
| First Home acknowledgment, ms | 1160,49 | 47,17 |
| Repeated End acknowledgment, ms | 126,07 | 86,39 |
| Repeated Home acknowledgment, ms | 188,49 | 49,85 |
| Peak process VmHWM, MiB | 224,86 | 107,57 |
| RSS after final 2 s idle, MiB | 186,65 | 106,06 |

VmHWM — накопительный high-water mark ядра, а не максимум только редких
RSS samples. Обе версии открыли всю историю, показали настоящий tail
нужной строки, вернулись в её начало и завершились штатно с exit=0.
Source bytes/SHA/identity и link сохранены.

Process I/O deltas по фазам, bytes:

| Фаза Log | `rchar` before | `rchar` after | `write_bytes` before | `write_bytes` after |
| --- | ---: | ---: | ---: | ---: |
| Opening full history | 233273223 | 233928270 | 104861696 | 104861696 |
| First End | 16777312 | 8978528 | 0 | 0 |
| First Home | 34210003 | 327731 | 0 | 0 |
| Repeated End | 8388672 | 8781840 | 0 | 0 |
| Repeated Home | 655443 | 458851 | 0 | 0 |
| Четыре navigation-команды, сумма | 60031430 | 18546950 | 0 | 0 |

У repeated End `rchar` вырос на 393168 B, около 4,7%; уменьшение чтения
не утверждается для каждой отдельной команды. Суммарный navigation `rchar`
уменьшился примерно на 69%, process CPU — 1,54 → 0,19 s. Navigation
`read_bytes` равен 0 в обеих версиях; opening — 327680 → 0 B.
Это process accounting прогретого опыта: `rchar` включает page-cache
и terminal reads, а `read_bytes`/`write_bytes` не являются bandwidth диска.
Opening `write_bytes` одинаков: в него входит snapshot; записи не переносились
на Home и не исключались из надёжного открытия.

Ранний `before-log8m-1024` сохраняется отдельно: first Home 1343,14 ms,
VmHWM 195,01 MiB, idle RSS 195,00 MiB. Это успешный ранний baseline,
но его числа не подставляются вместо последовательной before-пары выше.
Аналогично ранний `before-ordinary256k-1024` не заменяет paired control.

`before-log8m` с `-Xmx512m` не открыл полную историю из-за working-memory
budget и завершился с `outcome=failed`. Он сохранён как неуспешный опыт,
но не участвует в сопоставлении задержек. Успешные before/after должны иметь
одинаковый 1024 MiB budget; ограничение admission не обходится.

## Ordinary control: обе последовательности

Первая пара — `paired-before/after-ordinary-262144`; обратный контроль —
`reverse-after/before-ordinary-262144`, где after запускался первым.
Первое существенное ухудшение PgDn/чтений сохранено в таблицах; обратная
пара его не воспроизвела. При этом PgUp медленнее в обеих последовательностях.

| Ordinary 256 KiB | Первая before | Первая after | Reverse before | Reverse after |
| --- | ---: | ---: | ---: | ---: |
| Opening, ms | 1272,58 | 1241,00 | 1197,10 | 1175,81 |
| First PgDn acknowledgment, ms | 158,93 | 249,36 | 142,19 | 142,97 |
| Repeated PgUp acknowledgment, ms | 97,69 | 140,43 | 93,92 | 114,35 |
| Repeated PgDn acknowledgment, ms | 96,14 | 139,46 | 79,94 | 79,33 |
| Line End acknowledgment, ms | 16,83 | 13,28 | 14,08 | 10,40 |
| Line Home acknowledgment, ms | 13,40 | 13,54 | 10,84 | 10,81 |
| Edit acknowledgment, ms | 67,74 | 95,77 | 68,46 | 66,27 |
| Undo acknowledgment, ms | 64,31 | 85,52 | 65,65 | 67,72 |
| After Undo PgDn acknowledgment, ms | 76,92 | 131,32 | 75,46 | 78,28 |
| Peak process VmHWM, MiB | 125,25 | 127,32 | 130,24 | 126,34 |
| RSS after final 2 s idle, MiB | 110,90 | 100,78 | 109,26 | 108,74 |

| Ordinary phase, `rchar` B / `syscr` calls | Первая before | Первая after | Reverse before | Reverse after |
| --- | ---: | ---: | ---: | ---: |
| First PgDn | 5505016 / 24 | 27172888 / 2671 | 5505048 / 25 | 5505048 / 25 |
| Repeated PgUp | 3145752 / 15 | 15540248 / 1529 | 3145752 / 15 | 3145752 / 16 |
| Repeated PgDn | 3145784 / 16 | 15999000 / 1585 | 3145752 / 15 | 3145752 / 15 |
| Line End | 35 / 2 | 1327139 / 164 | 35 / 2 | 35 / 2 |
| Line Home | 35 / 2 | 1204259 / 149 | 35 / 2 | 35 / 2 |

Opening `write_bytes` — 104861696 B во всех четырёх cases; у перечисленных
navigation phases — 0 B. В обратной паре PgUp имеет одинаковый `rchar`,
но process CPU before → after 0,07 → 0,09 s. Оставшуюся задержку нельзя
списать только на лишние чтения. По этим двум парам общий вывод
«ordinary без регрессий» неверен.

Во всех четырёх cases oracles подтвердили позиции, End/Home, Edit/Undo,
подсветку после прокрутки, неизменность source и штатный выход. В первой
паре regex prefix highlight wall — 42,17 → 18,96 ms; wildcard —
27,24 → 28,04 ms. Эти небольшие отдельные timings не заменяют навигационный
контроль и не доказывают устойчивую разницу.

Read-only анализ пути fully-ready ordinary показывает, что он уже вышел
из `OpeningPreviewView`/`PreviewReadCache` и использует `prepareComposition`.
Прежний [`ExternalFileObserver.fingerprint`](../../apps/tuink/terminal-ui/src/main/java/dev/tuink/tui/ExternalFileObserver.java)
читает полный SHA-256 буфером 8192 B в фоновом `tuink-external-file` worker;
opening oracle не ждёт его завершения. Излишки `rchar` первой after-пары
в нескольких фазах кратны 8192 B с соответствующим ростом read calls.
Overlap этого SHA — сильная гипотеза о причине process-wide I/O, но
профиля стека того прогона нет: это inference, а не доказанная атрибуция.

Дополнительные `gc-before/after-ordinary-262144` завершились exit=0:

| Ordinary GC diagnostic | Before | After |
| --- | ---: | ---: |
| Repeated PgUp acknowledgment, ms | 92,52 | 152,66 |
| PgUp `rchar`, B | 3145752 | 14753816 |
| Runtime allocated object bytes, MiB | 283,37 | 305,77 |
| Collections, count | 5 | 6 |
| Runtime GC time за весь сценарий, ms | 23 | 31 |

Это отдельная диагностическая последовательность с GC logging, не замена
основным timing cases. Чтения after снова перекрывают PgUp; GC accounting
сам по себе не объясняет всю добавку около 60 ms.

Последняя диагностическая пара `settled-before/after-ordinary-262144`
использует отдельную ignored обёртку `settled_ordinary_probe.py`: после
`top` добавлены 2 s `diagnostic-background-settle` и per-thread I/O snapshots
до/после каждой фазы. Runtime и основной immutable harness не изменялись.
Оба cases завершились exit=0 без guard. Эти 2 s не входят в latency команд;
методика отличается от немедленных команд основных пар и не обещает такие
же задержки сразу после открытия.

| Settled ordinary diagnostic | Before | After |
| --- | ---: | ---: |
| Settle phase process `rchar`, B | 104857601 | 84508673 |
| First PgDn acknowledgment, ms | 157,04 | 123,63 |
| Repeated PgUp acknowledgment, ms | 94,66 | 100,05 |
| Repeated PgDn acknowledgment, ms | 96,84 | 99,62 |
| PgUp document-IO `rchar`, B | 3145716 | 3145716 |
| PgUp document-IO `syscr`, calls | 13 | 13 |

В новом after diagnostic во время settling существующий
`tuink-external-file` worker, видимый Linux как `k-external-file`, выполнил
84426753 B `rchar` и 10308 read calls. Источник большой фоновой read-нагрузки
в этом диагностическом запуске подтверждён напрямую per-thread counters.
Это усиливает SHA-overlap гипотезу для прежних process-wide выбросов,
но не превращает её в измеренный стек тех старых запусков.

После settling PgUp читает одинаковый объём в document-IO worker;
разница process `rchar` — только 32 B ancillary I/O. Разница PgUp latency
сократилась до 5,39 ms, но не исчезла; у PgDn направление зависит от
конкретной команды. Отдельные повторы не доказывают ни универсального
ускорения ordinary, ни идентичности его задержек.

## Native GC diagnostic

`before-log8m-1024-gc` и `after-log8m-gc` — отдельные запуски
PrintGC/VerboseGC/PrintGCSummary; это не paired timing sample.
Исходные строки сохранены в `case/native-stderr.log`.

| Runtime GC accounting | Ранний before | After |
| --- | ---: | ---: |
| Allocated object bytes, MiB | 326,27 | 132,14 |
| Allocated chunk bytes, MiB | 328,49 | 133,49 |
| Collected object bytes, MiB | 192,42 | 64,11 |
| Complete / incremental collections | 4 / 2 | 1 / 1 |
| Reported GC time, ms | 61 | 8 |
| Peak process VmHWM, MiB | 225,68 | 113,34 |
| Final idle RSS, MiB | 187,48 | 113,34 |

`Allocated object bytes: 132.14M` означает объём байтов, **не количество
объектов**. Единицы проверены по локальному SDK `svm.jar`:
`GCImpl$PrintGCSummaryOperation` форматирует эти byte counters через
`rational` с делителем 1048576 и суффиксом `M`.
Это runtime accounting аллокаций, не retained graph и не JVM ThreadMXBean.

После последней after collection лог показывает heap 33,49 MiB и free
chunks 10,50 MiB; ранний before — 104,99 и 19,00 MiB. Это точки последней
collection, не heap после финального idle: после них явный GC не вызывался.
RSS не следует вычитать из этих величин для точного разложения памяти.
Summary `Run time` также не заменяет полное wall время harness.
В after GC diagnostic first Home — 47,11 ms, repeated Home — 49,74 ms;
логирование влияет на выполнение и не смешивается с основной таблицей.

## Search и follow proofs на after

Search выполнялся после readiness, fixed scope, 100 MiB, `-Xmx1024m`,
CPU 0, с требованием подсветить все видимые совпадения. Это новые after
контрольные запуски, а не paired before/after оценка скорости поиска.

| Search metric | Ordinary, строки 100 B | Log, строки 1 MiB |
| --- | ---: | ---: |
| First dense highlight, ms | 10,04 | 10,99 |
| Highlighted / visible dense cells | 1566 / 1566 | 1616 / 1616 |
| Dense complete count, ms | 969,90 | 848,04 |
| Dense count | 91226029 | 103807741 |
| Scanned UTF-16 units | 103809022 | 104857498 |
| Scroll during active count, ms | 13,05 | 26,22 |
| Rare next visible result, ms | 26,18 | 5,72 |
| RSS after clear + 2 s idle, MiB | 71,69 | 87,81 |
| Peak process VmHWM, MiB | 87,22 | 100,57 |

Dense metrics совпадают с counts корпусов; missing query завершилась с 0,
rare EOF query — с 1 и показанным найденным текстом. После unchanged query
2 s coverage/request metrics не изменились. Оба процесса завершились exit=0;
bytes/SHA/identity/link source сохранены. Полные SHA разных search fixtures
сохранены в соответствующих `after-search-*/result.json`; эти fixtures
отличаются от основного long-line corpus.

У ordinary перед Esc наблюдался активный count; после закрытия последний
receipt остался incomplete на 69493161 units и больше не продвинулся
после clear. Receipt имеет `cancelled=false`: отдельное cancelled-событие
этот oracle не доказывает. В Log `active_count_observed=false`, count уже
завершился; этот запуск не подтверждает прерывание работающего Log count.
Закрытие UI заняло около 506 ms, включая обработку Esc и transport.

`after-log-follow-1000` использует начальный source 1048576001 B,
8 внешних append и backlog 10000 строк, refresh 250 ms:

| Follow metric | After |
| --- | ---: |
| First tail while preparing, ms | 58,33 |
| Append acknowledgment p50 / p95, ms | 258,05 / 261,77 |
| Resume tail, ms | 4,65 |
| History request → first head, ms | 7189,25 |
| Backlog tail acknowledgment / history catchup, ms | 29,19 / 527,76 |
| Backlog middle search, ms | 8200,23 |
| Disable Log → ordinary EOF, ms | 6740,65 |
| Final RSS / process VmHWM, MiB | 85,42 / 97,48 |

Все 8 updates пересекались с подготовкой; проверены пауза/возврат к хвосту,
backlog middle и переход к ordinary EOF с 10495773 строками. Final source
равен initial плюс только зарегистрированные writer appends: expected/actual
SHA `ea3c1e022dfccd90839d4e22191d5b7e4211dc9c684c4a952c772a4004d2c02d`,
1048806172 B, 10495772 newline; identity/link сохранены, exit=0,
swap peak 0. Это конечный сценарий append, а не длительный churn/soak test.

## Render control

`paired-render-before/after`: одинаковые fixture/settings SHA, terminal
42×140, CPU 0, 600 input events и 3 repeats на сценарий. Таблица — profiler
`total`, ms, по 60 checkpoints на сценарий во всех повторах, а не latency
каждого из 1800 событий. P99 на такой выборке не задаёт стабильный tail.

| Сценарий | Mean before | Mean after | P95 before | P95 after | P99 before | P99 after |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Down, первая пара | 0,960 | 0,906 | 1,640 | 1,130 | 1,697 | 1,688 |
| Shift Down, первая пара | 1,006 | 0,967 | 1,712 | 1,168 | 1,855 | 1,739 |
| Mouse drag, первая пара | 0,964 | 1,113 | 2,050 | 2,127 | 2,224 | 3,500 |
| Mouse drag, reverse control | 1,081 | 0,953 | 2,360 | 2,061 | 4,117 | 2,701 |

В первой mouse-паре mean вырос примерно на 15,5%, поэтому выполнен
`reverse-render-mouse-after/before`, также 3 repeats. В обратном порядке
направление изменилось. В этих контрольных повторах нет устойчивого
направления разницы mouse render; универсальное отсутствие регрессий
из них не следует. Profiler mean retained-cache counters и mean reused rows
в первой паре совпадают. Поле summary `Queue mean` — время отправки всего
потока 600 inputs, около 1,81–1,82 s, не ожидание отдельной клавиши в очереди.

## Проверки и границы результата

Focused gate прошёл: `:tui:test` с `*PreviewReadCache*`, `*EndLineWindow*`,
`*OpeningPreview*`, `*LogTailView*`, затем `:app:installDist`; exit=0.
Затем прошли общий `check`, `:app:perfHarnessTest` и `:app:installDist`:
5192 JVM tests, 0 failures. Лог — `final-check-native.log`.
Новые navigation tests сравнивают все строки с canonical geometry при
разной длине, Unicode, emoji/ZWJ, combining marks, tabs и пустой строке;
проверяют неизвестный EOF, абсолютные selection offsets, повторный viewport,
сдвиг окна, кооперативную отмену без interrupt и закрытие cursor. Отдельно
проверены canonical fallback oversized grapheme и полный search context.

Первый объединённый вызов завершился с exit=1 на native receipt проверке:
во время компиляции появился этот report, изменился source tree, и задача
отказалась записывать receipt (`Native build inputs changed during compilation`).
Этот native результат невалиден и в измерениях не используется; успешные
Java gates до него не подменяются утверждением об exit=0 всего вызова.
Повторный `:app:nativeCompile` прошёл за 237,60 s (3 min 57 s), exit=0,
guard отсутствует; `native-repeat.log`/`.json` и соответствующий receipt
сохранены. After binary SHA и frozen source приведены выше.

Основная native-матрица, обратные ordinary/render controls, GC и settled
диагностика и сценарные проверки завершены. Целевые Home/RAM изменения
подтверждены JVM и native. Общие тесты и native build пройдены; обычные
задержки смешанные, и после settling они не идентичны. Это не абсолютный
PASS latency и не доказательство неизменной нагрузки на физический накопитель.
Сводный `final-acceptance.json` имеет `outcome=ok`, 18 сценариев и
`source_and_runtime_hashes_unchanged=true`; это проверка целостности
артефактов и сценарных oracles с указанными ограничениями latency.
Финальный `:app:verifyDistributionDocumentation` прошёл за 14 s, exit=0:
проверены все три distribution payloads, pinned links и точные notice bytes.
Лог и guard — `final-docs.log`/`.json`; `git diff --check` также прошёл.

JVM показывает устранение ненужных полных чтений и резкое снижение аллокаций
в данном сценарии. Дальний viewport всё ещё сканирует до нужной колонки,
а End — до EOF; bounded retained text не означает O(1) CPU или disk reads.
Нет измерения холодного диска, device bandwidth, серии машин или долгого
append/churn workload. Source decoding/SHA/Undo/recovery не ослаблялись;
provider cache policy не менялась и не очищается после каждого кадра.

## Воспроизведение

Использовать свободные output directories: helper не перезаписывает
существующий результат. Before jars и binary сохраняются до новой сборки;
из нового checkout без этих замороженных входов before не воспроизводится.
Тяжёлые команды выполнять последовательно, с принятыми в репозитории
memory guards. Пути ниже относительны корню репозитория.

```bash
LONG_LINE_JAVA_ROOT=.local/toolchains/oracle-graalvm-25.0.4/graalvm-jdk-25.0.4+7.1
LONG_LINE_RUN=build/performance/longline-memory-cycle
mkdir -p "$LONG_LINE_RUN/repeat-probe-classes"
"$LONG_LINE_JAVA_ROOT/bin/javac" \
  -cp "$LONG_LINE_RUN/before-jvm/lib/*" \
  -d "$LONG_LINE_RUN/repeat-probe-classes" \
  verification/performance/PreviewHomeProbe.java
taskset -c 0 "$LONG_LINE_JAVA_ROOT/bin/java" \
  -Xmx1024m -XX:+UseSerialGC -XX:ActiveProcessorCount=1 \
  -cp "$LONG_LINE_RUN/repeat-probe-classes:$LONG_LINE_RUN/before-jvm/lib/*" \
  dev.tuink.tui.PreviewHomeProbe "$LONG_LINE_RUN/repeat-before-timing" \
  build/performance/memory-followup/final-log-end8m/corpus.txt timing
```

Для after заменить classpath на `after-jvm/lib/*` и output на новый
`repeat-after-timing`; для JFR заменить последний argument на `profile`
с отдельным output. Аргументы исходных четырёх запусков сохранены
в соответствующих `*-execution.json`.

```bash
python3 -B verification/performance/long_line_operations_probe.py \
  --binary build/performance/longline-memory-cycle/before-native/tuink \
  --output-root build/performance/longline-memory-cycle/repeat-before-log8m \
  --fixture build/performance/memory-followup/final-log-end8m/corpus.txt \
  --mode log --size-mib 100 --line-bytes 8388608 \
  --native-arg=-Xmx1024m --cpu 0 --timeout 180 --hold-seconds 2
```

Для ordinary control использовать fixture `final-ordinary-ops/corpus.txt`,
`--mode ordinary --line-bytes 262144` и новый output. Для диагностического
GC log добавить `--native-stderr-log --native-arg=-XX:+PrintGC
--native-arg=-XX:+VerboseGC --native-arg=-XX:+PrintGCSummary`; такой запуск
сохранять отдельно от timing.
