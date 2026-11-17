# CPU полной загрузки и recovery: проверка 13.11.2026

Состояние: исходный CPU-профиль полной загрузки сохранён; изменение индекса
реализовано и прошло сфокусированные storage-проверки. Сопоставимые after-замеры,
итоговые native-проверки и общий gate **ожидаются**. Этот рабочий отчёт пока
не подтверждает завершение всего цикла или величину ускорения.

Цикл закрывает оставшиеся вопросы этапа 8
[плана ресурсов](../../docs/file-loading-and-resource-optimization-plan.md):
стоимость копирования, SHA-256, строгого декодирования и индексирования
при первоначальном открытии, а также полную recovery-работу после отменённых
правок и при завершении приложения. Раннее редактирование в объём не входит.
Это продолжение [предыдущего цикла RAM и длинных строк](memory-followup-results-20261113.md);
его исторические результаты сохраняются отдельно.

## Исходная версия и артефакты

До изменений зафиксирован чистый checkout
`4fd2b2bcb12b109680a2c1e5f5bbfe2464167dd8`; `baseline-git.json` содержит
этот commit и пустой `git status`. Корневой каталог измерений —
`build/performance/loading-recovery-cycle`.

- `before-jvm/lib`: замороженные 33 runtime jars; `before-jvm/manifest.json`
  содержит SHA-256 каждого файла. Один и тот же helper используется с выбранным
  before/after classpath; baseline jars последующей сборкой не заменяются.
- `before-native/tuink` и соседний receipt: сохранённый финальный F2 предыдущего
  цикла, SHA-256 `cb12e6cea23165e0da4e93c8b50ce3d855923e9e5d43f0aa57591f72e43e16ce`.
  Его receipt и исходный архив описаны в предыдущем отчёте; это не утверждение
  о новой native-сборке из чистого checkout 4fd.
- `fixtures.json`: точные bytes/SHA корпусов; файлы остаются в `fixtures`.
- `loading-before-ascii1000-profile`, `loading-before-unicode100-profile`:
  `result.json`, `cpu.jfr`; для ASCII также экспорт `samples.json` и небольшой
  `stack-summary.json` с фазами, методами и исходными строками.
- `loading-before-ascii1000-timing`: отдельный запуск без JFR; он не подменяется
  значениями диагностического профиля.

| Корпус | Bytes | SHA-256 |
| --- | ---: | --- |
| ASCII 100 MiB | 104857600 | `cfb5eb03854fadf49394dd531eca342c7d10640d1606d3c77fc3a74339b38ead` |
| ASCII 1000 MiB | 1048576000 | `daf2eb28f768ed667027dd1ee94dce87e01c344129b41ae5aca8d3f8a01d8bf2` |
| Unicode 100 MiB | 104857600 | `8d8f09c4fafa65854dd5bc7946dc10fa787f926eb9160636e1997cf9dab4112a` |
| Длинные строки, 100 MiB | 104857600 | `41e94e72c98b73505f0fffd39af117370af1d08433c19546fd9ed0383baa92f2` |

## Методика CPU загрузки

[LoadingCpuProbe.java](LoadingCpuProbe.java) вызывает реальный
`resource.storage().load(...)` с `ResourceMode.AUTO`, `DETECT` и включённым
ранним просмотром. В `full-open` входят ограниченные начало/хвост, выбор
resident/paged политики, захват независимого снимка с SHA-256, строгий decoder,
полный sparse index и подготовка первых/последних страниц. Это время
поставщика хранения; owner admission, первый экран и отклик терминала
измеряются другими native-сценариями.

У постраничного пути `CopyingInput` читает original, одновременно обновляет
SHA-256 и пишет private snapshot. `InputStreamReader` проверяет кодировку
с `CodingErrorAction.REPORT`; `PagedTextIndex` считает точные исходные byte
offsets, UTF-16 units, CR/LF/CRLF и страницы. Готовые неизменяемые префиксы
публикуются по ходу индексации. При поздней ошибке UTF-8 в DETECT сохраняются
все исходные bytes и выполняется допустимый fallback по frozen snapshot;
явная кодировка и BOM не получают такого ослабления проверки.

Изолированные диагностические фазы выполняются отдельными полными проходами:

| Фаза | Что входит |
| --- | --- |
| `copy-only` | Чтение source и запись нового файла chunks по 64 KiB; побайтовый SHA результата проверяется после таймера |
| `sha-only` | Чтение source chunks по 64 KiB и настоящий SHA-256 |
| `decode-only` | Строгое декодирование в буфер 8192 UTF-16 units без построения индекса |
| `index-only` | Настоящий `PagedTextIndex.scan`: чтение, decoder и полный sparse index без захвата второго снимка и SHA |

Эти значения **неаддитивны**: `index-only` уже включает decoder и чтение,
`copy-only` и `sha-only` заново читают файл, а full-open совмещает работу.
Их сумма или разность не задаёт точную долю функции в полном открытии.
Число прочитанных bytes не является физическим I/O накопителя.

Java `25.0.4+7-LTS-jvmci-b01`, `-Xmx512m -XX:+UseSerialGC
-XX:ActiveProcessorCount=1`, процесс закреплён за CPU 0. Для каждого набора
выполняются **три повтора в одном JVM-процессе**, без отдельного прогрева.
Сначала идут три full-open, затем три набора copy/hash/decode/index.
JIT и загрузка классов особенно заметны в первых full-open; это не три
независимых запуска приложения и не распределение пользовательской задержки.
Перед диагностическим интервалом вызывается `System.gc()`; он исключён
из измеряемой фазы и не добавлялся в production.

Thread CPU и allocation counters относятся к вызывающему main thread.
Process CPU включает JIT, GC и другие потоки; он берётся из
`ProcessHandle.info().totalCpuDuration()` с системной дискретностью.
Wall включает ожидание CPU и I/O. На одном CPU округлённый process CPU
может слегка превышать wall; показатели не следует трактовать как точность
до последнего наносекундного разряда JSON. Heap, allocations, process RSS
и память cgroup — разные величины; этот JVM-probe не измеряет native RSS.

`profile` включает JFR `ExecutionSample` и `NativeMethodSample` с периодом
10 ms, `FileRead`/`FileWrite` с threshold 0 и события `tuink.LoadingCpuPhase`.
JFR меняет стоимость выполнения. `timing` использует тот же helper без записи;
результаты двух режимов приведены раздельно. Создание корпуса, исходный SHA
и проверки содержимого могут прогреть page cache. Состояние кэша ОС не
фиксируется; здесь нет измерений холодного диска.

До таймеров независимый строгий decoder вычисляет canonical UTF-8 SHA
с нормализацией CR/LF/CRLF. После каждого full-open **весь** полученный cursor
проверяется по этому SHA, количеству логических строк и UTF-16 units.
Проверяются выбранная charset, полный baseline SHA/bytes, а в конце —
неизменность input bytes/SHA/file identity/mtime. Эти проходы вне таймера.
ASCII 1000 MiB содержит 10485763 логические строки и 1038090238 units
без разделителей; Unicode 100 MiB — 2496612 строк и 54925437 units.
Все три baseline-набора завершились с `outcome=ok` и штатным exit=0.

## Исходные результаты JVM

Полное открытие; все значения в секундах, повторы перечислены по порядку.

| Набор baseline | Повтор | Main thread CPU | Process CPU | Wall |
| --- | ---: | ---: | ---: | ---: |
| ASCII 1000 MiB, JFR | 1 | 4,456 | 6,000 | 6,024 |
| ASCII 1000 MiB, JFR | 2 | 3,771 | 4,870 | 4,891 |
| ASCII 1000 MiB, JFR | 3 | 3,097 | 3,300 | 3,320 |
| ASCII 1000 MiB, без JFR | 1 | 4,899 | 6,470 | 6,497 |
| ASCII 1000 MiB, без JFR | 2 | 4,427 | 6,390 | 6,406 |
| ASCII 1000 MiB, без JFR | 3 | 3,728 | 3,850 | 3,876 |
| Unicode 100 MiB, JFR | 1 | 1,134 | 2,270 | 2,268 |
| Unicode 100 MiB, JFR | 2 | 0,799 | 1,620 | 1,625 |
| Unicode 100 MiB, JFR | 3 | 0,507 | 1,020 | 1,033 |

Изолированные диагностические проходы: ниже медиана трёх значений, секунды.
JSON сохраняет каждый образец; медианы относятся только к этим трём
повторам и не устраняют JIT, нагрузку workstation или различия прогретости.

| Набор | Фаза | Main thread CPU | Wall |
| --- | --- | ---: | ---: |
| ASCII 1000 MiB, JFR | copy-only | 0,912 | 0,926 |
| ASCII 1000 MiB, JFR | sha-only | 0,943 | 0,951 |
| ASCII 1000 MiB, JFR | decode-only | 0,338 | 0,497 |
| ASCII 1000 MiB, JFR | index-only | 1,914 | 2,121 |
| ASCII 1000 MiB, без JFR | copy-only | 1,081 | 1,133 |
| ASCII 1000 MiB, без JFR | sha-only | 1,086 | 1,110 |
| ASCII 1000 MiB, без JFR | decode-only | 0,415 | 0,638 |
| ASCII 1000 MiB, без JFR | index-only | 2,316 | 2,452 |
| Unicode 100 MiB, JFR | copy-only | 0,114 | 0,234 |
| Unicode 100 MiB, JFR | sha-only | 0,109 | 0,126 |
| Unicode 100 MiB, JFR | decode-only | 0,167 | 0,178 |
| Unicode 100 MiB, JFR | index-only | 0,277 | 0,281 |

### Какой участок подтверждён стековым профилем

В ASCII JFR взяты только main-thread samples внутри событий соответствующих
фаз. В трёх full-open — 1119 samples, в трёх index-only — 589.

| Верхний frame | Full-open samples | Index-only samples |
| --- | ---: | ---: |
| `PagedTextIndex.scan` | 340 | 370 |
| `PagedTextIndex$Builder.character` | 215 | 104 |
| `UnixFileDispatcherImpl.write0` | 200 | 0 |
| `CopyingInput.read`, исходная строка 926 (`digest.update`) | 139 | 0 |
| `UnixFileDispatcherImpl.read0` | 103 | 71 |

В `Builder.character` 213 из 215 full-open samples относятся к строке 157 —
обновлению line units и проверке лимита. В `scan` 273 из 340 samples относятся
к исходной строке 91, посимвольному циклу. Это подтверждает цену повторного
bookkeeping индекса; дополнительную поддержку даёт отдельный index-only CPU.
JIT может сворачивать SHA intrinsic в вызывающий `CopyingInput.read`.
Sample counts, особенно native samples, не являются точными процентами CPU,
времени диска или аддитивным разложением всей загрузки.

## Изменения и проверки storage

`PagedTextIndex` теперь обновляет общее число units, длину строки и её лимит
один раз для непрерывной decoded-порции между CR/LF. UTF-8 byte widths
по-прежнему учитываются точно для каждого code unit, включая high/low
surrogate с шириной 4/0 bytes. Для UTF-16 и поддерживаемых однобайтовых
кодировок byte length получается из длины порции. Pending CR сохраняется
между decoder buffers; CRLF остаётся одним разделителем.

Размер decoder buffer и cancellation-проверка на его границе не расширены.
Снимок, SHA-256, строгая проверка кодировки, fallback, sparse page thresholds,
бюджеты памяти и контракты готовых неизменяемых диапазонов сохранены.
Оптимизация SHA или замена надёжного захвата более слабой проверкой
не производились; выигрыш byte-processing после уменьшения bookkeeping
требует сопоставимого after-измерения.

Добавлены регрессии `PagedFileTextTest`:

- Точные sparse page offsets и ready-prefix boundaries для UTF-8, UTF-16LE/BE,
  CRLF и supplementary scalar на границе decoded buffer 8192 units.
- Точный и превышенный лимит строки, в том числе с surrogate pair и разными
  разделителями; отмена, поступившая во время read.

В выполненном targeted-запуске прошли `PagedFileTextTest` (11),
`ProgressiveDocumentStorageTest` (13) и `ByteIndexedLineSourceTest` (2).
Это storage-подтверждения; результат общего gate приводится отдельно после
его завершения. Native CPU, первый экран, отмена opening и recovery не
подменяются этими JVM-тестами.

## Ожидаемые результаты и ограничения

**Pending:** сопоставимые after JVM profile/timing, итоговые native opening,
recovery после отменённых правок и выход, общий verification gate.
Итоговые SHA/receipts after-артефактов и их числа должны быть добавлены
после завершения очереди. До этого baseline не доказывает ускорение.

Все тяжёлые Gradle/JVM/native-фазы выполняются последовательно. Один
workstation и три повтора внутри JVM не дают распределения задержек,
изолированной оценки каждого изменения или гарантии для всех CPU и дисков.
Текущий профиль проверяет UTF-8 ASCII/Unicode; correctness других кодировок,
ошибок и fallback проверяется отдельными storage-регрессиями, но их скорость
в этих таблицах не измерена. Длинная строка по-прежнему может требовать
значительного рабочего набора или отказа по admission limit.

## Воспроизведение CPU-probe

Используйте Java 25 и одинаковые frozen jars, CPU/heap/GC в обеих половинах.
Если before jars отсутствуют, baseline восстанавливается в отдельном checkout
`4fd2b2bcb` с `./gradlew :app:installDist`; новый комплект jars нужно снова
зафиксировать manifest, а не считать автоматически побайтно совпавшим.
Helper компилируется один раз против before jars и запускается без изменения
байткода с выбранным before/after classpath.

Ниже тот же argv-протокол, что у сохранённых baseline-запусков, с новыми
output/cache путями. `TUINK_REPEAT` должен обозначать новый каталог;
существующие исходные результаты не перезаписываются.

```bash
TUINK_SDK="$PWD/.local/toolchains/oracle-graalvm-25.0.4/graalvm-jdk-25.0.4+7.1"
TUINK_CYCLE="$PWD/build/performance/loading-recovery-cycle"
TUINK_REPEAT="$TUINK_CYCLE/repeat-loading-cpu"
mkdir -p "$TUINK_REPEAT/probe-classes"
"$TUINK_SDK/bin/javac" -cp "$TUINK_CYCLE/before-jvm/lib/*" \
  -d "$TUINK_REPEAT/probe-classes" verification/performance/LoadingCpuProbe.java
TUINK_PROBE_CP="$TUINK_REPEAT/probe-classes:$TUINK_CYCLE/before-jvm/lib/*"

env XDG_CACHE_HOME="$TUINK_REPEAT/cache" taskset -c 0 "$TUINK_SDK/bin/java" \
  -Xmx512m -XX:+UseSerialGC -XX:ActiveProcessorCount=1 -cp "$TUINK_PROBE_CP" \
  dev.tuink.storage.jvm.LoadingCpuProbe "$TUINK_REPEAT/ascii1000-profile" \
  "$TUINK_CYCLE/fixtures/ascii-1000MiB.txt" DETECT UTF-8 3 profile

env XDG_CACHE_HOME="$TUINK_REPEAT/cache" taskset -c 0 "$TUINK_SDK/bin/java" \
  -Xmx512m -XX:+UseSerialGC -XX:ActiveProcessorCount=1 -cp "$TUINK_PROBE_CP" \
  dev.tuink.storage.jvm.LoadingCpuProbe "$TUINK_REPEAT/unicode100-profile" \
  "$TUINK_CYCLE/fixtures/unicode-100MiB.txt" DETECT UTF-8 3 profile

env XDG_CACHE_HOME="$TUINK_REPEAT/cache" taskset -c 0 "$TUINK_SDK/bin/java" \
  -Xmx512m -XX:+UseSerialGC -XX:ActiveProcessorCount=1 -cp "$TUINK_PROBE_CP" \
  dev.tuink.storage.jvm.LoadingCpuProbe "$TUINK_REPEAT/ascii1000-timing" \
  "$TUINK_CYCLE/fixtures/ascii-1000MiB.txt" DETECT UTF-8 3 timing

"$TUINK_SDK/bin/jfr" print --json \
  --events tuink.LoadingCpuPhase,jdk.ExecutionSample,jdk.NativeMethodSample \
  "$TUINK_REPEAT/ascii1000-profile/cpu.jfr" > "$TUINK_REPEAT/ascii1000-samples.json"
```

After использует тот же helper и arguments с выбранным `after-jvm/lib/*`
в classpath и новым output directory. Нужно сверить manifest/runtime source,
Java/flags, SHA/bytes входа, число строк, полный canonical SHA и `outcome=ok`.
Ошибка oracle, timeout, неполный результат или нештатный exit не объявляются
успешным замером. Raw JSON/JFR и frozen binaries сохраняются под каталогом
измерений; они не входят в Git.
