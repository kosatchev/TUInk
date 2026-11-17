# RAM, CPU и повторная навигация поиска, 13.11.2026

Состояние: четыре направления оптимизации реализованы; общий
`check :app:perfHarnessTest :app:installDist` и финальная native-очередь R2 пройдены.
Matched JVM-профили и шесть native before/after R1 пар сохранены отдельно.
На финальном R2 полный dense count 1000 MiB — 14,351 s против baseline 30,018 s,
редкий EOF count — 8,448 вместо 30,542 s, повторный видимый Next — 28,0 ms
вместо 33,015 s. Пик Log со строками 1 MiB — 100,86 вместо 251,48 MiB;
пики коротких строк почти прежние. Регрессия pinned history viewport,
обнаруженная в live Log R1, исправлена и проверена native-повтором R2.
Аллокации JVM, heap после GC и native RSS показаны раздельно.

Это следующий цикл после [Log и поиска](log-search-results-20261113.md).
В предыдущем отчёте R5 был итоговой версией, здесь он служит исходной:
runtime commit `c5d816113`, checkout `f06773410` изменял затем только
документацию и измерительные скрипты. Это не сравнение с исходной версией
`0e2de36a3` из старой таблицы.

## Цель и условия

Снизить цену уже работающих функций: пики RAM и количество временных объектов,
повторный проход ради Next/Previous, стоимость длинных строк и полного count.
Отклик поля, видимая подсветка, прокрутка, отмена и полнота результатов
проверяются отдельно от скорости полного прохода.

Каждая вкладка сохраняет свой документ и состояние. Экономия за счёт закрытия
или усыпления вкладок не применяется. Файловые декодеры остаются в storage-jvm,
общие контракты — в portable API, matcher/navigation — в search-text/engine,
планирование чтения и видимый кэш — в TUI. Renderer не выполняет файловый I/O.

Исходный native glibc-бинарник сохранён в
`build/performance/memory-cycle/before/tuink` с `tuink.build.json`:

```text
267e8f58c6d8e82ff98ddb11e19a3f85b381e37c1308e446ec9d65f685eb6610
```

Это тот же R5, который измерен в предыдущем отчёте: Oracle GraalVM 25.0.4,
Serial GC, `-O3`, compatibility target, без PGO. Старые JVM jar сохранены
в `before-jvm/lib`, их hashes — в `before-jvm/manifest.json`.
Новые JVM jars сохранены в `after-jvm/lib`, hashes — в `after-jvm/manifest.json`.
Первый after native-бинарник (R1) сохранён в
`build/performance/memory-cycle/after/tuink` с receipt. SHA-256:

```text
d303485db4a3cd4cbda06aac3a87c886d2a2a430191377cf68b007e12f145d5a
```

Сборка завершилась 13.11.2026 04:32:06 UTC. Receipt честно указывает checkout
`f06773410bf425e3625c126af5606c53042d21ef`, `dirty=true` и tree SHA
`dfce510be1316c202e7312fea91dcf51a5a71b91d4749ad28ef5b4d7838a321a`:
это рабочее дерево с новыми изменениями, а не чистая baseline-версия f067.
`native-build-source.json` и `.zip` фиксируют общее исходное состояние при сборке;
каждый result отдельно хранит SHA/receipt использованного бинарника.
Позднее обновление отчёта бинарник не меняет.

R2 с исправлением live Log сохранён в `after-r2/tuink` с receipt,
построен 13.11.2026 05:11:48 UTC. SHA-256:
`010766bed69e333751c7ab5067de02a689ab0fc018f5953e8142bb82b63d3674`.
Checkout тот же `f06773410`, dirty=true; tree SHA
`bed67a9f5d4b11d95e69531f071903af6841774a37cf1a8eaa6fe346966aa057`.
`native-build-source-r2.json`/`.zip` сохраняют 37 изменённых файлов при сборке.
461 снимок `native-scope-r2.jsonl`: peak scope 2883,52 MiB,
high/max/oom/oom_kill/oom_group_kill=0, swap=0; лог `native-build-r2.log`.

Основной native-протокол использует один закреплённый логический CPU,
изолированный профиль, одинаковый терминал и новый выходной каталог.
Последовательность запусков не эмулирует старый процессор: на слабом сервере
абсолютные сроки могут быть больше. Прогретость page cache не фиксируется;
слово «холодный» к этим корпусам не применяется.

### Давление памяти на host

Во время этого цикла счётчик `oom_kill` общего application scope вырос
с 3 до 4. Kernel journal за 13.11.2026 03:59:24 UTC (08:59:24 local)
зафиксировал жертвой Godot PID 2632596 с RSS около 1,18 GiB.
Это был системный OOM; его нельзя скрывать за успешным exit исследуемых процессов.
Успешные повторные Gradle gates и matched JVM-профили завершились штатно;
ранний failed gate с abort/timeouts описан отдельно ниже. Это не означает
отсутствия воздействия общей нагрузки на workstation.
Из одного сообщения kernel нельзя изолировать вклад каждого процесса в давление памяти.

Последующие тяжёлые фазы выполняются последовательно. Для native builder
использованы heap 1536 MiB и отдельная cgroup с `memory.max=3758096384`
(3584 MiB), `memory.high=3221225472` (3072 MiB), `memory.swap.max=0`.
`native-scope.jsonl` содержит 579 снимков до, во время и после сборки:
scope peak — 2 854 490 112 B, около 2722,3 MiB; high/max/oom/oom_kill/oom_group_kill
остались нулевыми, swap не использовался. Native build прошёл за 4m48,97s,
с time exit=0 и max RSS 2 210 824 KiB. Последнее число не является суммарным
пиком cgroup или RAM редактора. Лог — `native-build-r1.log`.

## 1. Что показал реальный профиль RAM

[StorageAllocationProbe.java](StorageAllocationProbe.java) использует настоящий
PagedFileText и его приватный дисковый снимок. Это отличается от старого
[SearchAllocationProbe.java](SearchAllocationProbe.java), который измерял
matcher на управляемом виртуальном источнике без файлового декодирования.

JVM-профиль: Java 25.0.4+7-LTS-jvmci-b01, `-Xmx512m`,
`-XX:+UseSerialGC -XX:ActiveProcessorCount=1`, процесс закреплён за CPU 0.
Каждая фаза получает текущий thread allocation counter и CPU time.
До/после вызывается System.gc; `heap_used_after_gc` включает provider-кэши,
удерживаемый viewport, runtime и JFR. Это абсолютный used heap после запроса GC,
не точный retained graph одного объекта.

Сумма аллокаций за проход может существенно превышать одновременно занятую RAM.
Например, 605 MiB выделений не означают 605 MiB RSS. CPU/wall с активным JFR
служат диагностике; окончательная производительность UI проверяется native-прогонами
без тяжёлого профилировщика.

### Короткие строки: 100 MiB + 1 B

Корпус ASCII, строки по 100 B, 1 048 580 логических строк.
Данные: `profile-before-short-r2/result.json` и `allocations.jfr`.
Все счётчики проверены: `a` — 91 226 029, редкий EOF — 1, отсутствующий — 0.
Регистр явно игнорируется, включая буквы маркеров.

| Фаза R5 | Аллокации текущего потока, MiB | CPU, s | Wall, s |
| --- | ---: | ---: | ---: |
| Подготовка provider | 2,56 | 0,745 | 1,418 |
| Удержание 24 строк viewport | 0,09 | 0,002 | 0,002 |
| Полный count `a` | 420,95 | 0,906 | 1,621 |
| Полный count `SEARCH_RARE_EOF` | 605,00 | 1,127 | 1,886 |
| Полный count `NOT_PRESENT_42` | 596,94 | 1,135 | 2,063 |

После GC heap оставался примерно 5,5–5,8 MiB. Проблема коротких строк —
интенсивное создание временных строк/обёрток и scratch на полном проходе,
а не удержание всех 91 миллионов результатов. Перед каждым count
`releaseRebuildableCaches()` освобождает provider-кэш; системный кэш ОС
этим не сбрасывается.

Первый short-профиль с неявным case-sensitive DEFAULT не используется:
его expected count не соответствовал выбранным правилам регистра,
и self-check остановил эксперимент. Сравнение использует отдельный `-r2`.

### Длинные строки: 64 MiB + 1 B

Корпус ASCII, строки по 1 MiB, 68 логических строк.
Данные: `profile-before-long/result.json` и `allocations.jfr`.
Плотный count — 66 059 473, редкий EOF — 1, отсутствующий — 0.

| Фаза R5 | Аллокации текущего потока, MiB | Heap после GC, MiB | CPU, s | Wall, s |
| --- | ---: | ---: | ---: | ---: |
| Подготовка provider | 6,34 | 7,55 | 0,753 | 1,549 |
| Удержание 24 полных строк viewport | 93,55 | 54,82 | 0,178 | 0,356 |
| Полный count `a` | 260,81 | 56,89 | 0,520 | 0,618 |
| Полный count редкого EOF | 260,88 | 56,88 | 0,705 | 0,825 |
| Полный count отсутствующего | 260,82 | 58,95 | 0,616 | 0,646 |
| Освобождённый viewport и provider-кэш | 0,00 | 5,32 | <0,001 | <0,001 |

Viewport удерживал 25 165 800 UTF-16 единиц. Его подготовка скопировала
24 117 225 единиц и создала 23 529 узлов immutable-текста.
После освобождения used heap упал примерно до 5,32 MiB:
это измеренная цена живых ссылок на viewport, не доказательство утечки.

В `jfr view allocation-by-site` ветвь substring занимала 54,77%,
копирование массивов — 41,29% отображённого sampled allocation pressure.
Это веса JFR-выборки по методам, не точные проценты байтов heap или RAM.

### Matched JVM before/after

Повтор использует одну расширенную версию probe с выбранными frozen jars.
`legacy` выполняет прежние `readLine`/`countMatchesLong` и удерживает полные
строки viewport; `cursor` меняет count на cursor + reusable counter, сохраняя
полный viewport; `prefix` дополнительно удерживает только 8192 единицы каждой
строки viewport. В обоих новых режимах count всё равно проверяет **полный файл**.

Данные: `alloc-before-short`, `alloc-after-short`, `alloc-before-long`,
`alloc-after-long`, `alloc-after-legacy-long`, `alloc-after-prefix-long`.
У каждого `result.json` подтверждены правильные dense/rare/absent counts,
одинаковые input bytes, Java и флаги JVM. Это по одному диагностическому запуску,
не распределение задержек и не native-эксперимент.

| Полный count | Аллокации before → cursor, MiB | CPU before → cursor, s | Wall before → cursor, s |
| --- | ---: | ---: | ---: |
| short 100 MiB: `a` | 420,931 → 0,622 | 0,761 → 0,264 | 1,095 → 0,549 |
| short: редкий EOF | 604,996 → 0,412 | 1,025 → 0,431 | 1,693 → 0,868 |
| short: отсутствующий | 593,969 → 0,460 | 1,122 → 0,287 | 1,919 → 0,571 |
| long 64 MiB: `a` | 260,814 → 7,466 | 0,455 → 0,326 | 0,539 → 0,648 |
| long: редкий EOF | 260,883 → 7,236 | 0,675 → 0,259 | 0,770 → 0,472 |
| long: отсутствующий | 260,818 → 7,215 | 0,579 → 0,233 | 0,606 → 0,251 |

При одинаковом полном охвате число временных выделений существенно сократилось;
новые count больше не копировали code units и не создавали узлы immutable-текста.
На длинной строке буфер overflow остаётся заметным, но переиспользуется между строками.
Таблица показывает эффект связки cursor + counter, а не изолированный вклад
каждой из этих двух правок.

CPU снизился во всех шести сценах. Wall плотного long-count при этом вырос
с 0,539 до 0,648 s: улучшение CPU/аллокаций не означает ускорение каждого
единичного наблюдения. JFR, прогрев и файловый I/O требуют отдельной native-проверки.

| 24 строки long viewport | Удерживаемые UTF-16 units | Аллокации, MiB | Heap после GC, MiB | CPU, s | Wall, s |
| --- | ---: | ---: | ---: | ---: | ---: |
| before legacy, полные строки | 25165800 | 93,551 | 54,819 | 0,127 | 0,249 |
| after legacy, полные строки | 25165800 | 93,551 | 54,822 | 0,137 | 0,253 |
| after cursor, полные строки | 25165800 | 93,551 | 54,822 | 0,129 | 0,248 |
| after prefix | 196608 | 3,094 | 7,782 | 0,012 | 0,036 |

Legacy-контроль новой версии сохранил прежнюю цену полного viewport:
выигрыш требует использования prefix-пути. Различие охвата в последней строке
преднамеренное и явно указано; полные результаты поиска от него не урезаются.

## 2. Изменения

| Направление | Решение | Ограничение |
| --- | --- | --- |
| RAM и временные объекты | Полный scan читает borrowed CharSequence; matcher переиспользует scratch. Геометрия использует уже имеющийся flat String. Декорации раннего просмотра удерживают только текущий viewport | Legacy `readLine()` и редактируемый документ сохраняют свои представления; замер matcher не равен RAM всей программы |
| Count → Next/Previous | SearchLineIndex сохраняет первые/последние 32 matching lines на документ; single-hit строка хранит точный UTF-16 span | Неизвестная середина плотного результата остаётся обычным проходом |
| Длинная строка | Optional PrefixLineSource читает нужный префикс в worker; кэш хранит признак complete, увеличивает окно по запросу | End, regex/wildcard, дальняя позиция или сложный grapheme могут потребовать целую строку |
| Полный count | Один TextLineCursor и один LineCounter на job; новые данные не заполняют и не вытесняют UI page cache | Полный поиск остаётся линейным; overflow buffer зависит от максимальной строки |

### Ограниченный индекс навигации

Индекс публикуется после проверки последовательности и полноты count всех
выбранных строк; partial/failure не означают отсутствия совпадений.
На документ хранится до 64 matching lines и single-hit spans — около 0,75 KiB
числовых данных плюс дескрипторы. При большем числе известны края;
непроверенная середина остаётся обычным traversal.
Ключ содержит query/options и source identity/revision/lineCount; weak identity
не удерживает старый root и безопасно возвращает traversal после истечения.
Порядок вкладок и wrap сохраняется. Core-тест rare EOF на 100 000 строк
подтвердил Next/Previous/wrap без повторных provider-read; native UI отдельно
включает owner admission и подготовку видимого участка.

### Prefix вместо полной строки

Начальный prefix — ширина/горизонтальная позиция плюс 8192 UTF-16 units и
look-ahead подсветки. Worker расширяет его до нужной glyph/selection boundary;
неполный prefix не получает ложный конец строки или половину grapheme.
После 1 Mi UTF-16 допускается full-line path; regex/wildcard требуют полного
контекста. Ordinary page-cache admission guard сохраняется: успех Log на
1 MiB-строке не гарантирует обычное редактирование с тем же бюджетом.
Full-line и prefix покрывают одну видимую область, готовя разный объём текста;
это сравнение стоимости просмотра, а не одинакового полного чтения.

R2 добавляет portable hint `residentLineLength` (по умолчанию -1).
PagedFileText сообщает точную длину уже resident-строки без I/O и копирования;
viewer синхронно переиспользует только полные строки ≤8192 units и сохраняет
геометрию при ограниченной проверке равенства. Длинные/неизвестные строки
по-прежнему готовит worker; это исправляет краткую потерю pinned history при append.

### Последовательное чтение и matcher

TextLineCursor возвращает полную логическую строку, действительную до next/close.
Для коротких строк это slice переиспользуемого decoder buffer, без per-line String.
Для строки, пересекающей buffer, overflow выделяется и затем переиспользуется.
Большая единственная строка всё ещё может требовать много памяти.

Default adapters используют immutable pieces/slices, остальные providers —
worker readLine. Cursor закрывает свой reader, сохраняя source для других владельцев.

| Resource mode | Byte buffer | Character buffer |
| --- | ---: | ---: |
| Save memory | 32 KiB | 4 Ki UTF-16 |
| Auto | 64 KiB | 16 Ki UTF-16 |
| Save time | 256 KiB | 64 Ki UTF-16 |

Save time использует больше памяти для более редкого пополнения буферов.
Он не задаёт искусственное ограничение CPU или частоты обновления UI.

LineCounter сохраняет Unicode/case/whole-word и режимы matcher; scratch
переиспользуется, первый span/count сбрасываются, borrowed text не удерживается.
Partial search сохраняет раннюю публикацию до завершения полного count.

## 3. Проверки

После resident-hint исправления общий `check :app:perfHarnessTest :app:installDist`
повторён успешно (`full-check-r3.log`): 3m51s, 103 tasks — 55 executed,
48 up-to-date. Это gate исходного дерева финального R2.
Заключительный `check :app:perfHarnessTest` после оформления изменений также
прошёл: 19 s, 100 tasks — 10 executed и 90 up-to-date (`final-check.log`).

Focused-r2 прошёл: 28 s, 55 tasks. Общий `check :app:perfHarnessTest :app:installDist`
завершился успешно (`full-check-r2.log`): 4m1s, 103 tasks — 25 executed и
78 up-to-date. Пройдены проверки модулей и архитектурных границ, 48 pure
performance tests, 29 render self-tests и подготовка JVM distribution.

Первый full gate имел четыре failures и не объявляется успешным. Исправлены
ожидание асинхронного viewport в Log-тесте и сбор диагностики memory child
через ограниченно читаемый файл; deadlines, heap и assertions не ослаблялись.
Отдельная проверка subprocess-сценариев прошла за 18 s перед полным повтором.

Сценарии включают:

- Точный count/cursor для BOM, UTF-8/UTF-16LE/BE, Windows-1251, CP866 и KOI8-R;
  CR/LF/CRLF, split buffer, пустую последнюю строку, поддиапазоны, cancellation.
- Borrowed view переиспользуется; cursor не наполняет UI cache и закрытие
  не закрывает source. Источник сохраняется живым на срок чтения backing.
- Literal/wildcard/regex, Unicode и whole-word count совпадают с прежним matcher;
  reused scratch не переносит первый результат между строками.
- Навигация: rare EOF, нулевой результат, cap/dense middle, source/revision/
  options invalidation, offset/selection, All tabs, wrap и zero-width regex.
- Prefix/selection/grapheme и корректный fallback; owner не декодирует
  огромную строку через «дешёвый» bootstrap.
- Видимая геометрия использует уже валидированный String без новой полной копии.

## 4. Native-сравнение

Завершены шесть свежих пар R5 → after R1: `1MiB`, `100MiB`, `1000MiB`,
`long256k`, `long1m-log`, `unicode100`. Их `before-*/result.json` и
`after-*/result.json` имеют `outcome=ok`, normal exit=0, правильные полные
counts, неизменённые source/link proofs, native exec и affinity `[0]`.
Guard/monitor errors отсутствуют. Corpus descriptors внутри каждой пары совпадают,
включая bytes и SHA. Старые сравнения с 0e2 не используются как before этого цикла.

Native timing: отправка ввода → подтверждённое поле/стиль/результат.
Терминал 24×120, stage ready, Auto, fixed scope, sample 20 ms.
Процессный CPU имеет разрешение 0,01 s, включает все workers;
RSS и VmHWM не являются данными об аллокациях или retained graph.
Каждая половина пары выполнена один раз; это наблюдения, не p50/p95 и не оценка
разброса. Внешняя нагрузка и состояние page cache не изолированы.

### Ordinary, ASCII, строки по 100 B

Размеры файлов — указанный MiB + 1 B. Полные dense counts:
912 199, 91 226 029 и 912 261 037; редкий EOF — 1, отсутствующий — 0.

| Полный native-сценарий | 1 MiB: R5 → after | 100 MiB: R5 → after | 1000 MiB: R5 → after |
| --- | ---: | ---: | ---: |
| Подготовка целого файла, s | 0,177 → 0,126 | 1,256 → 1,276 | 11,727 → 11,267 |
| Dense `a`, s | 0,030 → 0,021 | 2,989 → 1,679 | 30,018 → 16,377 |
| Новый отсутствующий запрос, s | 0,072 → 0,037 | 2,973 → 1,039 | 34,787 → 8,540 |
| Новый редкий EOF count, s | 0,078 → 0,040 | 2,998 → 0,992 | 30,542 → 8,284 |
| Enter → видимый EOF результат, s | 0,062 → 0,050 | 3,282 → 0,025 | 33,015 → 0,026 |
| VmHWM за сценарий, MiB | 90,63 → 90,70 | 88,43 → 89,33 | 106,55 → 107,28 |

| Native отклик/ресурсы | 1 MiB: R5 → after | 100 MiB: R5 → after | 1000 MiB: R5 → after |
| --- | ---: | ---: | ---: |
| Поле первого символа / все видимые подсветки, ms | 10,5 / 16,4 → 6,5 / 9,8 | 5,7 / 9,2 → 5,4 / 8,7 | 6,8 / 10,5 → 5,4 / 8,1 |
| PgDn → новый текст, ms | 8,6 → 5,8 | 6,4 → 6,6 | 7,1 → 5,1 |
| Dense CPU user+system, s | 0,02 → 0,01 | 2,84 → 1,53 | 30,00 → 16,22 |
| Rare count CPU, s | 0,07 → 0,04 | 2,84 → 0,84 | 30,36 → 8,13 |
| EOF Next CPU, s | 0,06 → 0,03 | 3,29 → 0,00 | 32,98 → 0,00 |
| RSS после clear-наблюдения, MiB | 85,93 → 85,94 | 46,31 → 89,23 | 58,09 → 82,47 |

Перед Enter harness отдельно ждёт готовый owner count (`rare-owner-count-ready`),
а не только final metric worker. Видимый Next на 100/1000 MiB теперь занимает
25,11/25,67 ms и включает owner admission и подготовку viewport.
Ускорение повторной навигации подтверждено поверх завершённого полного count.
Маленький файл всё ещё требует около 50 ms: ограниченный индекс не устраняет
подготовку и перерисовку самого результата.

На 1 MiB count завершился к PgDn и Esc: этот размер не доказывает
прокрутку/отмену активной работы. На 100/1000 MiB count был pending при PgDn
и активен перед Esc. Raw Esc закрывал поле за 506,4 → 503,6 ms и
505,4 → 510,0 ms соответственно; сюда входит legacy escape ambiguity.
Закрытие поля не равно receipt остановки worker: после 1000 MiB after
последняя метрика оставалась incomplete без `cancelled=true`.

За отдельное наблюдение после clear (~0,50 s) CPU составлял 0–0,01 s.
Пики RAM коротких строк практически прежние. Повышенный RSS после clear на
100/1000 MiB сохранён в таблице: снижение временных выделений не означает
немедленного снижения RSS. Причина остатка не установлена native heap-профилем;
называть его точным retained heap или доказанной утечкой нельзя.

### Длинные строки и Unicode

Все три файла — 100 MiB + 1 B. `long256k` — ordinary ASCII со строками
262 144 B; `long1m-log` — Log ASCII со строками 1 048 576 B;
`unicode100` — ordinary UTF-8 со строками 100 B и dense-запросом `λ`.
Полные dense counts: 104 590 273, 103 807 741 и 45 088 725.
В Log завершённый count охватывал все 104 857 601 source bytes, а не ранний хвост.

| Native-сценарий | Ordinary 256 KiB: R5 → after | Log 1 MiB: R5 → after | Unicode: R5 → after |
| --- | ---: | ---: | ---: |
| Подготовка файла, s | 1,907 → 1,418 | 1,675 → 1,444 | 1,104 → 1,119 |
| Dense count, s | 2,588 → 1,566 | 2,560 → 0,811 | 2,979 → 2,011 |
| Новый отсутствующий count, s | 3,024 → 0,992 | 2,964 → 0,879 | 2,623 → 1,357 |
| Новый редкий EOF count, s | 3,128 → 0,932 | 2,916 → 0,914 | 2,929 → 1,219 |
| Enter → видимый EOF, ms | 2873,9 → 160,4 | 5,6 → 5,7 | 2751,4 → 26,6 |
| Dense CPU, s | 2,59 → 1,46 | 2,40 → 0,66 | 2,82 → 1,86 |
| Rare count CPU, s | 2,97 → 0,78 | 2,77 → 0,76 | 2,78 → 1,06 |
| Поле / все видимые подсветки, ms | 5,8 / 9,0 → 6,0 / 9,5 | 5,3 / 8,7 → 6,0 / 10,9 | 6,4 / 10,2 → 6,1 / 9,2 |
| PgDn → новый текст, ms | 304,8 → 303,8 | 577,8 → 36,7 | 6,8 → 6,2 |
| VmHWM, MiB | 153,24 → 110,96 | 251,48 → 101,15 | 84,71 → 88,62 |
| RSS после clear, MiB | 81,22 → 98,01 | 143,85 → 91,66 | 51,96 → 82,80 |

Log 1 MiB показывает основное снижение native RAM: пик уменьшился примерно
на 150 MiB, а подготовка нового viewport — с 577,8 до 36,7 ms.
EOF уже находился в видимом хвосте, поэтому его Next ~6 ms не доказывает
ускорение traversal. Ordinary 256 KiB подтвердил снижение пика примерно на
42 MiB и быстрый повторный EOF, но первый непрогретый viewport на PgDn
по-прежнему требовал ~304 ms. Это открытая задержка данного пути.

Unicode count и навигация ускорились при прежнем полном охвате, но пик вырос
на 3,90 MiB; RSS после clear также выше. У ordinary long256k остаточный RSS
вырос на 16,79 MiB. Первый highlight в Log стал 10,9 вместо 8,7 ms.
Одиночные наблюдения не позволяют объявить статистическую регрессию или её
отсутствие; отрицательные значения сохранены вместе с улучшениями.

### Дополнительные native-контроли after R1

Эти сцены проверяют новую версию отдельно; matched before в данном цикле
для них не выполнен. Их нельзя превращать в численное before/after сравнение
со старыми сценами другого запуска.

`after-multi-3x1000`: три независимых файла по 1000 MiB + 1 B открыты в трёх
живых вкладках. Active-only dense count — 912 261 037 за 16,231 s;
All tabs — **2 736 783 111** за 30,847 s, CPU 30,79 s, все видимые подсветки
совпали с oracle. Checkbox echo — 10,1 ms, PgDn при pending count — 5,0 ms.
VmHWM всего процесса — 115,00 MiB. Новый `aa` был активен перед Esc;
поле закрылось за 507,5 ms. Worker cancellation receipt недоступен,
за последующие 0,50 s CPU был 0,00 s, RSS — 76,72 MiB, метрика не росла.
Normal exit=0 и source proofs каждого независимого файла подтверждены.

`after-memory-1000`: Save memory сохранил полный dense count 912 261 037
за 17,046 s, CPU 16,85 s; редкий EOF — 1 за 9,276 s, видимый Next — 11,5 ms.
Поле/подсветка — 5,6/8,4 ms, PgDn при pending count — 7,3 ms,
VmHWM — 106,59 MiB. Normal exit=0, native CPU0 и source proofs подтверждены.

`after-time-1000`: Save time дал тот же полный dense count за 15,471 s,
CPU 15,45 s; редкий EOF — за 8,778 s, видимый Next — 27,3 ms.
Поле/подсветка — 5,5/8,5 ms, pending PgDn — 5,2 ms, VmHWM — 104,10 MiB.
Это отдельные единичные режимы after, без вывода о статистическом преимуществе
Save time над Auto или Save memory.

`after-preparing-log-fixed` и `after-preparing-log-expanding` начали поиск
во время подготовки 1000 MiB. Начальный scope — 219 601 B, count 190 969
был полным только для этого малого scope, UI явно показывал «частично».
За 8 s unchanged fixed scope остался 219 601 B; expanding вырос до 58 977 301 B
и оставался pending. Ctrl+R за 5,2/12,6 ms создал новые scopes
117 492 501/90 268 501 B соответственно. Поле/все подсветки —
7,0/12,4 и 7,0/12,5 ms. Эти сцены проверяют управление scope,
а не полный count гигабайта. Native exec/CPU0, source proofs и normal exit=0
подтверждены; VmHWM — 99,46/99,50 MiB. После clear за отдельные 8 s
CPU составил 0,02/0,03 s.

`after-log-follow1000` завершился **failed**: при append закреплённый head
viewport потерял marker и показывал placeholders подготовки.
Диагностика: `paused/history screen moved or lost its pinned marker`.
Процесс был принудительно завершён, exit=143; этот запуск не является
успешным follow gate. Артефакты сохранены; исправленный R2 проверен отдельно
ниже. Успех search/count R1 сам по себе не закрывал эту UI-регрессию.

`after-paste1m-ascii` / `after-paste1m-unicode`: payload по 1 048 576 B
вставлен в scratch через bracketed paste, UTF-16 cursor подтверждён за
246,8/344,7 ms; сохранение до точного SHA/размера — 10,6/15,0 ms.
VmHWM — 57,70/54,60 MiB, CPU вставки — 0,24/0,34 s. Терминал здесь 24×80.
Оба result=ok, native exec, normal exit=0; payload/seed unchanged,
сохранённый scratch совпал с ожидаемым побайтно.

`after-cgroup384/search`: ordinary 1000 MiB под `memory.max=402653184`
(384 MiB), `memory.swap.max=0`. Membership proof подтвердил PID редактора
в нужном scope. Полный dense count 912 261 037 — 16,006 s, редкий EOF 1 —
9,481 s; normal exit=0, VmHWM процесса — 99,82 MiB. Все 538 snapshots
сохранены: peak всего scope, включая файловый кэш, достиг 384 MiB,
`memory.events max=33731`, high/oom/oom_kill/oom_group_kill=0, swap peak=0.
Это успешное завершение при срабатывавшем memory.max и reclaim pressure,
не отсутствие давления на лимит и не peak RSS одного редактора.

`after-10000MiB`: ordinary 10 000 MiB + 1 B (10 485 760 001 B)
полностью подготовлен за 113,886 s. Dense count **9 122 611 117** завершён
за 150,867 s, CPU 150,77 s; scanned=scope=10 380 902 398 UTF-16 units.
Поле/все подсветки — 5,1/9,6 ms, PgDn при pending count — 8,5 ms.
VmHWM — 127,75 MiB; после clear RSS — 47,61 MiB, CPU за 0,50 s — 0,00 s.
Outcome=ok, native CPU0, source/link identity и normal exit=0 подтверждены.
Это полный count большого файла; остальные запросы на 10 000 MiB не измерялись.

### Финальный native R2

`r2-status.json` подтверждает завершение очереди. Три search-повтора используют
тот же corpus/scope и harness, но SHA R2; native CPU0, точные полные counts,
source/link identity и normal exit=0 подтверждены. Значения R1 выше не заменены.

| Финальный R2 | Ordinary 1000 MiB | Ordinary 256 KiB, 100 MiB | Log 1 MiB, 100 MiB |
| --- | ---: | ---: | ---: |
| Dense count, s | 14,351 | 1,536 | 0,893 |
| Отсутствующий / редкий count, s | 8,360 / 8,448 | 1,069 / 0,926 | 0,860 / 0,897 |
| Dense / rare CPU, s | 14,33 / 8,30 | 1,48 / 0,77 | 0,74 / 0,75 |
| Поле / все видимые подсветки, ms | 6,1 / 10,8 | 6,7 / 9,6 | 5,3 / 8,8 |
| Pending PgDn / видимый EOF Next, ms | 5,1 / 28,0 | 297,7 / 178,0 | 32,5 / 6,1 |
| VmHWM, MiB | 107,68 | 118,38 | 100,86 |
| RSS после clear, MiB | 82,93 | 94,38 | 91,35 |

R2 ordinary 256 KiB вырос с 110,96 MiB R1 до 118,38 MiB, оставаясь ниже
baseline 153,24 MiB; PgDn около 298 ms остаётся задержкой этого пути.
1/100 MiB short, Unicode, multi-tab, paste и giant в этом цикле проверены
на R1; их числа не выдаются за измерения финального R2.

`after-r2-log-follow1000` — **ok**, normal exit=0: восемь обновлений во время
подготовки, первый хвост 183,8 ms, append p50/p95 — 255,4/260,6 ms.
Закреплённый history viewport пережил append; возврат к хвосту — 4,6 ms.
10 000 backlog lines: tail acknowledgment 31,1 ms, history catchup 36,5 ms,
поиск середины 7,771 s; подтверждение полной истории с видимым head после Home —
9,236 s. Oracle требует total≥initial_newlines+1; это не первый показ preview-строк.
VmHWM — 104,40 MiB, swap=0; source SHA/size после всех append совпал с oracle.
Пройдены также отключение Log и ordinary EOF; failed R1 остаётся в артефактах.

`after-r2-cgroup384/search` — **ok**, полный dense count 912 261 037 за
15,639 s, CPU 15,60 s, поле/подсветка 6,2/9,6 ms, pending PgDn 9,0 ms.
Normal exit=0, native CPU0 и membership внутри scope подтверждены; VmHWM —
101,89 MiB. За 342 snapshots scope достиг 384 MiB, max events=25264,
high/oom/oom_kill/oom_group_kill=0, swap=0; это dense-only контроль R2.

## 5. Воспроизведение

Для самостоятельного повтора нужны Java 25, pinned SDK для native-сборки,
Python и tmux. Режимы памяти/поиска, размеры терминала и CPU должны совпадать
в обеих половинах пары. Используйте новые каталоги, не исходные артефакты отчёта.

Если frozen binaries/jars отсутствуют, baseline восстанавливается checkout
`c5d816113` в отдельном worktree. JVM distribution создаётся через
`./gradlew :app:installDist`, native — по [инструкции сборки](../../docs/building.md#native-toolchain)
с тем же pinned SDK и флагами. Для after R1/R2 нужен соответствующий исходный
tree из `native-build-source.json`/`native-build-source-r2.json` и архивов `.zip`:
checkout `f06773410` без diff его не воспроизводит. Перед независимым повтором
восстановите соответствующие изменения либо используйте commit, включающий их;
сверьте receipt/manifest и запишите SHA заново собранных артефактов.
Runtime R2 зафиксирован: `1915a110a` → `a78032e1e` → `3a67cb747`.

Генератор — [search_resource_benchmark.py](search_resource_benchmark.py).
Короткий корпус: `create_corpus(path, 100 * 1024**2 + 1, 100, 'ascii')`,
длинный: `create_corpus(path, 64 * 1024**2 + 1, 1048576, 'ascii')`.
Descriptors и SHA записаны в `fixtures/corpora.json`.

| JVM fixture | Bytes | SHA-256 |
| --- | ---: | --- |
| short | 104857601 | a6d3c28471b0403eac1eccb0d97bc6c28971e1a438c29117404fdb2563be2248 |
| long | 67108865 | 1e845f15b72d7e448a2737a44784bf330daa8e172f003366da41923c478cc99d |

Для новой версии probe сначала компилируется helper против after jars.
Legacy linkage изолирован, поэтому тот же набор probe classes запускается
с frozen before jars без загрузки новых cursor API:

```bash
TUINK_SDK="$PWD/.local/toolchains/oracle-graalvm-25.0.4/graalvm-jdk-25.0.4+7.1"
"$TUINK_SDK/bin/javac" -cp 'build/performance/memory-cycle/after-jvm/lib/*' \
  -d build/performance/memory-cycle/repeat-probe-classes \
  verification/performance/StorageAllocationProbe.java

taskset -c 0 "$TUINK_SDK/bin/java" -Xmx512m -XX:+UseSerialGC \
  -XX:ActiveProcessorCount=1 \
  -cp 'build/performance/memory-cycle/repeat-probe-classes:build/performance/memory-cycle/before-jvm/lib/*' \
  dev.tuink.storage.jvm.StorageAllocationProbe \
  build/performance/memory-cycle/repeat-before-short \
  build/performance/memory-cycle/fixtures/short.txt 91226029 legacy

taskset -c 0 "$TUINK_SDK/bin/java" -Xmx512m -XX:+UseSerialGC \
  -XX:ActiveProcessorCount=1 \
  -cp 'build/performance/memory-cycle/repeat-probe-classes:build/performance/memory-cycle/after-jvm/lib/*' \
  dev.tuink.storage.jvm.StorageAllocationProbe \
  build/performance/memory-cycle/repeat-after-short \
  build/performance/memory-cycle/fixtures/short.txt 91226029 cursor
```

Для long заменяются NEW_OUTPUT, имя fixture и expected count на 66059473.
Для полного after-legacy контроля выберите `legacy` с after jars;
для prefix viewport — `prefix` с after jars. `cursor`/`prefix` со старыми
before jars не поддерживаются. Три аргумента без имени режима выбирают legacy.

JFR можно посмотреть без нового профилирования:

```bash
"$TUINK_SDK/bin/jfr" view allocation-by-site \
  build/performance/memory-cycle/profile-before-long/allocations.jfr
```

Native-проверка полного поиска и видимого EOF Next выполняется сохранённым
[search harness](search_resource_benchmark.py), например:

```bash
python3 -B verification/performance/search_resource_benchmark.py \
  --binary build/performance/memory-cycle/before/tuink \
  --output-root build/performance/memory-cycle/repeat-before-short100 \
  --size-mib 100 --mode ordinary --stage ready --policy fixed \
  --operations dense,missing,rare,cancel,clear,scroll \
  --require-all-highlights --cpu 0 --timeout 300
```

After повторяет те же arguments с новым binary и output-root.
Отсутствующий запрос здесь вводится впервые: preceding typing не завершает
сцену тем же текстом и не превращает её в повтор готового кэша.
Typing/Backspace следует проверять отдельной сценой.

Каждый native result должен подтвердить SHA/receipt, реальные исходные байты,
неизменённый source, правильный полный count и normal exit=0.
Для Log дополнительно проверяется полный scopeBytes, а не только факт
завершения маленького раннего count. Подсветка требует все видимые совпадения.
Partial/timeout/refusal не объявляются быстрым полным результатом.

Raw result/sample/event JSON, JFR, screens и receipts лежат под
`build/performance/memory-cycle`; эти артефакты не входят в Git.
Корпуса/fixtures — 30 файлов, 25 342 445 154 B (23,60 GiB) — оставлены;
ничего не удалено. Inventory: `cleanup-candidates.json` (dry run only).
Результаты, бинарники, source archives, manifest и proofs сохранены.

## Ограничения выводов

Matched JVM и native-пары подтверждают снижение allocation pressure,
CPU полного count и стоимости повторной навигации. Снижение native RAM
измерено для длинных строк; у коротких строк пики почти прежние,
у Unicode пик и несколько значений RSS после clear выросли.
Прокрутка ordinary 256 KiB остаётся около 298 ms на R2. Регрессия pinned
history R1 исправлена и прошла отдельный native follow R2; подготовка полной
истории по-прежнему может занимать секунды.

Измерения одиночные и выполнялись при внешней конкуренции на workstation.
Они не дают распределения задержек, изолированной оценки каждого изменения,
доказательства отсутствия утечек или гарантии для всех файлов и процессоров.
Partial, timeout и ограниченное наблюдение большого файла не заменяют
правильный завершённый count полного scope.
