# CPU полной загрузки и recovery: проверка 13.11.2026

Состояние: CPU-профиль, оптимизация индекса и изменения recovery реализованы;
общий gate, native-сборка и сопоставимые JVM/native проверки пройдены.
В заключительном последовательном повторе ASCII 1000 MiB main-thread CPU
полного открытия — 2,244 вместо 2,980 s; native readiness — 9,510 вместо
11,369 s. Выход после Undo — 130 вместо 5858 ms; проверено восстановление
после контролируемого падения с точным SHA сохранённого текста.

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
не производились. Сопоставимое измерение после уменьшения bookkeeping
приведено в заключительном повторе ниже.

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

## Recovery: причина лишней полной работы

Путь записи проходит через `RecoveryAutosaveManager` → portable
`RecoveryCoordinator` → owner-capture `PreparedCheckpoint` → worker
materialization → `RecoveryStore`. Для дискового документа сохраняются
неизменяемые blobs и небольшой manifest; resident-документы используют
прежний текстовый format 8. В обоих случаях metadata определяет
авторитетную опубликованную версию recovery.

В baseline `tick` возвращался при любом незавершённом writer до проверки
актуального dirty-состояния. Поэтому Edit → Undo до исходного содержимого
не останавливал начатую полную запись уже ненужного снимка. `finish` ждал
этого writer даже при подтверждённом discard. При неожиданном завершении
dirty-документ дополнительно materialize/save выполнялся безусловно,
включая уже успешно записанную неизменённую версию.

### Исходное native-наблюдение 1000 MiB

`native-recovery-before1000/result.json` использует сохранённый F2
`cb12e6ce…43e16ce`, CPU 0, `-Xmx512m`, изолированные настройки и корпус
ASCII **1 048 576 000 B** с SHA `daf2eb28…1d8bf2` из таблицы выше.
Размер подтверждён исходным и итоговым source proof; значение по умолчанию
`size_mib=100` в arguments не заменяет размер переданного fixture.
Harness ожидает фактического начала recovery blob (`--undo-trigger started`),
затем выполняет действие и двухсекундное наблюдение перед выходом.

| Baseline-сценарий | Последний ввод выхода → exit, s | Результат |
| --- | ---: | --- |
| Edit → начатый recovery → Undo до исходного текста → выход | 6,728 | Штатный exit=0, исходный файл неизменён, recovery payload удалён |
| Edit → начатый recovery → подтверждённый discard при выходе | 6,229 | Штатный exit=0, исходный файл неизменён, recovery payload удалён |

Это по одному наблюдению, а не распределение задержек. Таймер начинается
при вводе команды выхода после отдельной idle-фазы; он не измеряет весь
интервал от Undo. В Undo-сцене за две секунды после восстановления исходного
текста `.blob-*.tmp` вырос примерно с 9,3 до 172,5 MB: writer продолжал
работать над отменённой правкой. Итоговая очистка не устраняла стоимость
предшествующей полной записи. Остался только нулевой `.namespace.lock`;
это служебный sidecar, а не восстановимый draft. После exit process I/O
уже недоступен; показатели до exit не объявляются полным объёмом записи.

Итоговые after-native значения и финальная пара JVM-probe приведены ниже.
Эта первоначальная очередь сохранена отдельно от заключительного повтора.

### Отмена и граница публикации

Один `StorageOperation` теперь проходит через cancellable overloads
`PreparedCheckpoint.materialize` и `RecoveryPersistence.save` до реального
`RecoveryStore`. Поставщик проверяет отмену во время подготовки blobs,
при ограниченном чтении старого legacy-снимка и записи нового текста.
Для format 8 и segmented format 9 используется тот же атомарный fence
непосредственно перед публикацией metadata.

Владелец запрашивает отмену ненужной подготовки, когда документ стал clean,
при явном удалении/discard и при подтверждённом выходе. Неожиданное завершение
может отменить устаревшую подготовку перед сохранением актуальной правки;
самая новая dirty-версия продолжает требовать надёжного checkpoint.
Удаление и release не гоняются с незавершённым writer.

Если отмена выигрывает до старта worker, CAS снимает захват с выполнения
и завершает receipt без ожидания host executor. При этом очищается ссылка
на `PreparedCheckpoint`: оставшийся в host queue отменённый `Runnable`
не должен удерживать старый immutable disk root. Неизменяемый
`checkpointKind` сохраняет классификацию операции для collect/cleanup
после освобождения capture. Ссылка очищается **только** победителем queued
CAS; активный worker сохраняет владение своим capture. Scheduling не менялся.

Если публикация metadata уже выиграла fence, отмена не объявляется успешной.
Coordinator ждёт реального результата и лишь затем выполняет разрешённую
очистку. Ошибка после попытки rename не означает, что публикации не было:
payload и blobs, на которые metadata могла начать ссылаться, сохраняются.
Удачная отмена подготовки не выдаётся за новый committed checkpoint.
Прерванная новая подготовка не заменяет прежний подтверждённый checkpoint;
его последующая очистка по-прежнему требует clean-состояния или разрешённого discard.

Порты без cancellable persistence overload сохраняют консервативное поведение:
default adapter проходит fence до вызова прежнего `save`. Для такого host
отмена не обещает прерывания уже начавшегося непрозрачного сохранения.
Shared fence остаётся portable API без файловой системы. Architecture rule
допускает только `StorageOperation` и его `Phase`, сохраняя запрет зависимости
coordinator от providers, остальных storage-классов и `java.nio.file`.

### Переиспользование committed checkpoint

Неожиданный `finish(false)` пропускает повторную запись только при одновременно
выполненных условиях: checkpoint подтверждён, revision совпадает, нет явного
запроса нового checkpoint и совпадает непустой `checkpointIdentity`.
Для живого представления token содержит `viewId`, caret, selection anchor
и viewport. Перемещение курсора или изменение выделения/прокрутки требует
финального checkpoint даже при неизменённом тексте.

Frozen-представление не имеет изменяемого viewport; его generation и смена
live/frozen владельца отражаются в revision. Поэтому новый внешний baseline
при том же сохранённом тексте нельзя поглотить прежним успешным autosave.
Token остаётся маленьким и не удерживает source. Участники без контракта
`checkpointIdentity` сохраняют обязательный финальный capture.
Неуспешная или неопределённая публикация не даёт права пропустить повторную
попытку как будто новая версия уже подтверждена.

### Регрессионные гарантии и диагностический probe

Добавлены и уточнены следующие проверки; результат финального общего gate
будет приведён после его завершения:

- [RecoveryCancellationTest](../../libs/editor/session/src/test/java/dev/tuink/editor/session/recovery/RecoveryCancellationTest.java):
  Undo до clean перед стартом и во время подготовки, отсутствие повторной
  материализации при позднем запуске отменённого queued task после `finish`,
  сохранение следующей актуальной правки, view-only checkpoint, retry после
  ошибки и сбор реального результата при проигрыше отмены publication fence.
- [RecoveryCoordinatorTest](../../libs/editor/session/src/test/java/dev/tuink/editor/session/recovery/RecoveryCoordinatorTest.java):
  настоящее engine Undo до исходного содержимого отменяет queued checkpoint;
  explicit discard, PRESERVE, uncertain first publication и защита от позднего
  возрождения удалённого draft сохраняют прежние правила владения.
- [RecoverySaveCancellationTest](../../apps/tuink/terminal-ui/src/test/java/dev/tuink/tui/flow/RecoverySaveCancellationTest.java):
  для format 8 и 9 отмена после text rename, но до metadata, сохраняет прежние
  metadata и текст и удаляет только неопубликованный payload; отмена после
  metadata fence проигрывает, а новый checkpoint остаётся читаемым.
- [RecoveryAutosaveManagerTest](../../apps/tuink/terminal-ui/src/test/java/dev/tuink/tui/RecoveryAutosaveManagerTest.java)
  и [FrozenRecoveryAutosaveManagerTest](../../apps/tuink/terminal-ui/src/test/java/dev/tuink/tui/FrozenRecoveryAutosaveManagerTest.java):
  одинаковые revision/view повторно не записываются; изменённый caret требует
  новой записи; закрытый неизменённый frozen source сохраняет точный raw format,
  а новый external baseline при прежнем тексте обязательно обновляет checkpoint.

[RecoveryCpuProbe.java](RecoveryCpuProbe.java) использует настоящий
`RecoveryStore` и приватный дисковый source. Сценарии — queued Undo,
running Undo с управляемой паузой writer, неизменённый unexpected finish
и view-only изменение перед finish. Probe сохраняет число captures,
materializations, provider reads, save/delete, wall и process CPU;
отдельные `finish_wall_nanos` и `finish_cpu_nanos` охватывают только вызов
`recovery.finish`. После таймера проверяет наличие восстановимого draft и последнюю позицию
курсора. Один helper компилируется против frozen before jars и запускается
с before/after classpath; raw-erased optional overloads сохраняют dispatch
к новому cancellable API при работе с after jars. Финальные raw-пары
проверены по идентичному helper, corpus и frozen jars. Эти JVM-диагностики
не подменяют native exit latency, RSS или доказательство crash recovery.

Полные `wall_nanos` и `cpu_nanos` включают первоначальный autosave, а не только
финализацию. Сцены идут в одном JVM-процессе; отменённые before/after проходы
выполняют разную работу и оставляют разный JIT-прогрев к следующей сцене.
Поэтому total wall `unchanged-finish` не доказывает ускорения или замедления
самого неизменённого `finish`: первый полноценный capture after может оказаться
менее прогретым. Сокращение saves с двух до одного подтверждает устранение
повторной записи; стоимость финализации оценивается отдельными finish-метриками
на паре с одинаковой версией helper. Process CPU имеет системную дискретность,
поэтому нулевое значение короткого интервала не означает отсутствия работы.

Исправление не задаёт постоянного времени выхода: ещё нужен реальный outcome
публикации, если она уже началась; блокирующий provider прекращает подготовку
на ближайшей доступной cooperative-проверке. Публикация новой необходимой
dirty-версии и её надёжное восстановление остаются обязательной работой.

## Итоговые артефакты и проверки

`after-jvm/lib` и `after-jvm/manifest.json` фиксируют итоговые runtime jars.
`after-native/tuink` с matching `.build.json` имеет SHA-256
`ff4a716586862cf2608a4791dc31fcb4154ab1d8c37bf43a906b1965cd1f1ff2`.
Receipt: 13.11.2026 08:22:19 UTC, checkout `4fd2b2bcb`, dirty=true,
tree SHA `141e64264219151e7660c18c4ae8c6d07b4420f24f73a29796f581d94a76d503`.
Oracle GraalVM 25.0.4, glibc, O3, Serial GC, compatibility target;
обучающий PGO-профиль не используется. Исходники runtime/tests сохранены
в `final-source.zip`, список и hashes — `final-source.json`; перед измерениями
подтверждена их неизменность. После сборки менялись отчёт и диагностический
helper с отдельным таймером finish, а не runtime итогового бинарника.

`final-check-native.log/.json/.jsonl`: один последовательный запуск
`check :app:perfHarnessTest :app:installDist :app:nativeCompile` — PASS,
exit=0, 6m48s, 110 задач (19 executed, 91 up-to-date). Native-компиляция —
3m48s. В том числе прошли все 2453 TUI-теста, архитектурные ограничения,
storage/session regressions и 72 проверки log/search/recovery harness.
После обновления планов и отчёта отдельно прошёл
`:app:verifyDistributionDocumentation`: 14 s, пять executed tasks,
все три payload, local links и notice bytes проверены (`final-docs.log`).

Gradle использовал один worker без parallel tasks; native compiler — два
потока и heap 1536 MiB. Общая cgroup имела max=3584 MiB, high=3072 MiB,
swap=0. Максимум наблюдённого memory.current — 3071,94 MiB;
high events=96, max/oom/oom_kill/oom_group_kill=0. Это память сборочной группы,
включая file cache, а не RAM редактора. Счётчик oom_kill исходного application
scope сохранился 4; новых событий в измеряемой группе не было.

Промежуточные неуспешные прогоны сохранены:

- `targeted-tests.log`: старый тест требовал повторного identical frozen save.
  Текст/формат уже совпадали; ожидание обновлено до одного committed checkpoint,
  отдельно добавлена проверка новой frozen generation/baseline.
- `full-check.log`: architecture allowlist ещё не учитывал общий portable
  StorageOperation. Допущены только этот тип и Phase, filesystem-запрет сохранён.
- `full-check-r2.log`: большой nested recovery round-trip превысил исходные
  60 s при high=1536 MiB (89107 high events, без OOM). Заключительный gate
  прошёл с большим бюджетом; deadline и assertions теста не ослаблялись.
- `native-recovery-before100`: Restore был отправлен до готовности открытия.
  Исправленный oracle ждёт одновременно готовый документ и prompt. Повтор
  `native-recovery-before100-r2` успешен; ранний прогон не служит сравнением.

## Сопоставимые результаты CPU загрузки

Первая after-очередь сохранила `loading-after-ascii1000-profile`,
`loading-after-unicode100-profile` и `loading-after-ascii1000-timing`.
JFR full-open main CPU: ASCII 2,760/2,318/2,074 s;
Unicode 0,713/0,391/0,351 s. Полный canonical SHA и baseline source proof
совпали во всех проходах. Однако контрольные copy/SHA/decode тогда тоже
стали быстрее без изменения их кода: нагрузка workstation менялась.
Первоначальное сравнение нельзя целиком приписать оптимизации индекса.

Поэтому заключительные `loading-paired-before-ascii1000-timing` и
`loading-paired-after-ascii1000-timing` выполнены непосредственно друг за другом
без JFR. Протокол, CPU 0, SDK, heap, corpus и количество повторов прежние.
Ниже медиана трёх повторов внутри каждого JVM-процесса, секунды.

| Фаза, ASCII 1000 MiB | Main CPU before → after | Wall before → after |
| --- | ---: | ---: |
| Полное открытие | 2,980 → 2,244 | 3,794 → 2,805 |
| Copy-only control | 0,566 → 0,549 | 0,580 → 0,553 |
| SHA-only control | 0,830 → 0,793 | 0,830 → 0,842 |
| Decode-only control | 0,214 → 0,231 | 0,390 → 0,428 |
| Index-only | 1,698 → 1,056 | 1,830 → 1,064 |

Полный open process CPU — 3,790 → 2,810 s; index-only — 1,820 → 1,070 s.
Main CPU полного открытия ниже примерно на 25%, индекса — на 38%.
Контрольные CPU-проходы в этом повторе ближе друг к другу; decode немного
дороже. Это подтверждает полезность изменения при сохранённом содержимом,
но не изолирует вклад кода от всех аппаратных/системных факторов.
В каждом full-open порядок main CPU был 3,753/2,980/2,596 s до и
2,680/2,244/2,131 s после; прогрев и JIT по-прежнему видимы.

## Итоговая JVM-проба recovery

`recovery-before100-final` и `recovery-after100-final` используют один заново
скомпилированный helper с отдельными finish-таймерами, CPU 0, Serial GC,
heap 512 MiB и source 100 MiB / 1048579 строк. Все exit=0; после таймеров
проверены отсутствие clean drafts и актуальный cursor dirty draft.

| Сценарий | Full wall before → after, ms | Provider reads before → after | Save calls before → after |
| --- | ---: | ---: | ---: |
| Undo до старта writer | 2138,612 → 13,339 | 1048580 → 0 | 1 → 0 |
| Undo во время подготовки | 1858,376 → 39,648 | 1048580 → 3 | 1 → 1 |

Save call в running-after не означает публикацию: отменённая подготовка
не оставила восстановимого clean draft. Отдельный finish running Undo —
1852,171 → 4,454 ms. Для committed unchanged checkpoint finish —
13,775 → 0,091 ms, saves 2 → 1; при view-only изменении сохраняются два
необходимых save и актуальный cursor, finish 5,933 → 4,819 ms.
Полный unchanged сценарий занял 799,734 → 2265,038 ms: после отмены ранних
проходов after выполняет свой первый полноценный capture менее прогретым.
Это не скрытое ускорение всего autosave, а устранение его повторной финализации.
Предыдущие probe-каталоги сохранены, но эта таблица использует только final-пару.

## Итоговые native opening, Undo и выход

[loading_recovery_benchmark.py](loading_recovery_benchmark.py) сохраняет полный
source fingerprint, symlink/file identity, matching binary receipt, affinity,
экраны, CPU/RSS/IO по фазам, inventory recovery и normal-exit receipt.
Первоначальные `native-recovery-before1000`/`native-recovery-after1000`
показали opening 12,532 → 9,243 s и Undo-exit 6728 → 130 ms.
Для окончательных чисел после замеченного изменения нагрузки выполнена
новая последовательная пара `native-recovery-paired-before1000` /
`native-recovery-paired-after1000` на тех же exact bytes:

| ASCII 1000 MiB, native CPU 0 / Xmx512m | Before | After |
| --- | ---: | ---: |
| Полная editable readiness, Undo-сцена, s | 11,369 | 9,510 |
| То же, discard-сцена, s | 11,215 | 9,505 |
| Ctrl+Q → normal exit после Undo, ms | 5857,901 | 129,998 |
| Ctrl+Q → normal exit с dirty draft/discard, ms | 5702,907 | 212,204 |
| Запись за 2 s после Undo, process write_bytes | 195952640 | 0 |
| Recovery bytes в конце этих 2 s | 205193229 | 0 |
| VmHWM Undo-сцены, MiB | 87,16 | 90,07 |

Все четыре случая outcome=ok, normal exit=0, source/link proof и hashes
неизменны. В dirty-discard сцене подготовка ещё нужна до явного Ctrl+Q;
после подтверждённого выхода восстановимых draft metadata нет.
Выход стал быстрее без заявления о снижении пика RAM: он немного вырос.

Нулевой recovery export не равен нулевому CPU всего процесса. After Undo
за 2 s остались 1,58 CPU s и чтение 250191872 B, но wchar/write_bytes=0.
Это согласуется с первоначальным полным SHA-проходом ExternalFileObserver:
control 100 MiB без правок также читает весь файл, а SHA-reader использует
8192-byte chunks. Это вывод по коду и IO, не thread-stack атрибуция всей CPU.
Двухсекундный интервал захватывает первоначальную внешнюю проверку;
последующие полные проверки имеют адаптивный интервал, а не постоянный full
scan каждую секунду. Эти проверки данных не удалялись ради измерения.

`native-recovery-before100-r2` и `native-recovery-after100` проверили control,
Undo, discard и intentional crash после durable checkpoint. После SIGKILL
только собственного процесса второй запуск восстановил draft и сохранил его
в независимый Save As: bytes/SHA в точности равны TOKEN+source. Restore/save
заняли 2,637/1,660 s до и 1,945/1,471 s после. Restore-процессы штатно вышли
с code=0; намеренный SIGKILL не выдаётся за normal exit.

## Контроль обычного интерфейса

Render perfCheck-протокол: Down, Shift+Down и mouse drag, по 600 событий
и три повтора, CPU 0, один SDK и terminal. Сохранены оба summary и receipts;
все сценарии прошли. Значения mean/p95 total frame, ms, и mean queue, s:

| Сценарий | Total mean before → after | Total p95 before → after | Queue before → after |
| --- | ---: | ---: | ---: |
| Down | 1,209 → 0,989 | 1,946 → 1,643 | 2,175 → 1,804 |
| Shift+Down | 1,314 → 1,005 | 2,215 → 1,801 | 2,178 → 1,799 |
| Mouse drag | 1,272 → 1,035 | 2,412 → 2,155 | 2,093 → 1,807 |

В этой паре нет роста среднего времени или очереди. Она не изолирует эффект
recovery от изменения внешней нагрузки и не доказывает общее ускорение renderer.

## Ограничения выводов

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

Для строгого сравнения предпочтителен последовательный протокол заключительной
пары: сначала before `timing`, сразу затем after `timing`, с тем же исходным
файлом и новыми output directories. Следите также за контрольными copy/SHA/decode;
совпадение имени CPU само по себе не фиксирует частоту, температуру или фон.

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

Для recovery тот же протокол компиляции против before API сохраняет optional
overloads нового API при запуске с after jars:

```bash
"$TUINK_SDK/bin/javac" -cp "$TUINK_CYCLE/before-jvm/lib/*" \
  -d "$TUINK_REPEAT/probe-classes" verification/performance/RecoveryCpuProbe.java
env XDG_CACHE_HOME="$TUINK_REPEAT/cache" taskset -c 0 "$TUINK_SDK/bin/java" \
  -Xmx512m -XX:+UseSerialGC -XX:ActiveProcessorCount=1 -cp "$TUINK_PROBE_CP" \
  dev.tuink.tui.flow.RecoveryCpuProbe "$TUINK_REPEAT/recovery-before100" \
  "$TUINK_CYCLE/fixtures/ascii-100MiB.txt"

python3 -B verification/performance/loading_recovery_benchmark.py \
  --binary "$TUINK_CYCLE/before-native/tuink" \
  --output-root "$TUINK_REPEAT/native-before1000" \
  --fixture "$TUINK_CYCLE/fixtures/ascii-1000MiB.txt" \
  --scenarios undo,discard --undo-trigger started --hold-seconds 2 \
  --native-arg=-Xmx512m --cpu 0 --timeout 180
```

After меняет только jars/binary и новые output paths. Для crash recovery
используются fixture 100 MiB и `--scenarios control,undo,discard,crash-restore`.
`--fixture` определяет реальный размер; `--size-mib` — лишь параметр генератора
при отсутствии готового файла. Все source fixtures, private homes, receipts,
сырые samples и неуспешные диагностические попытки сохранены; очистка общих
данных пользователя не выполнялась.
