# Приёмка Notes в TUI — 13.11.2026

Выполнен этап Notes из раздела 5 архитектурного плана. Весь план 01 остаётся
открытым: далее Git для просмотра, Desktop, операции записи Git и отдельная
ветка LSP. Реализация Notes не добавляет второй реестр документов, plugin host,
дисковый каталог, дополнительный watcher или глобальный scheduler.

## Проверенный результат

- Vault format 1, ручное назначение папки и автоматическое включение, отдельные
  состояния Files/Search и Notes/Search, группы, иерархические теги и сортировка.
- Свойства, Favorite/Trash/Restore и ссылки на вложения через обычный Source;
  создание без перезаписи, общая файловая история и guarded permanent delete.
- Приоритет live Source, его появление/закрытие, Undo/Redo, Save, восстановление,
  смена binding, внешнее обновление и принятые файловые receipts.
- Literal Unicode search с регистрами, TITLE в вычисленном названии и BODY в
  полных координатах Source. Переход проверяет captured version до admission
  и диапазон после открытия; собственный disk→live переход не отменяет действие.
- Изменение ещё не разобранного заголовка отзывает полноту немедленно. История
  первой изменённой строки сохраняет доказательство даже при header→body edits.
  Посторонняя правка тела исключённой заметки не вызывает перепоиск/перечитывание.
- Dirty live Save, Save As, Save из Preview и close/quit Save подготавливают
  `modified` один раз на intent, отдельной Undo-правкой до начала I/O. Clean Save
  сохраняет дату. Ошибка/отмена оставляет черновик; invalid/unsupported YAML
  сохраняется raw с видимым предупреждением. Завершённая подготовка не удерживает
  текстовый snapshot закрытой заметки.
- Notes Preview скрывает frontmatter без сдвига UTF-16/строк. Frozen Save/Save As
  сохраняют полный raw snapshot и даты без скрытого Source.
- Поздний Files receipt сохраняет binding/draft/recovery после смены папки или
  Files→Notes→Files, не забирая новый picker, focus или вкладку.

## Gates

На одном зафиксированном состоянии выполнено:

```sh
./gradlew --no-daemon --no-parallel --max-workers=1 --console=plain -Ppgo \
  check :app:distZip :app:installDist :app:perfHarnessTest :app:uiHarnessTest
```

Результат: **5405 JUnit-тестов, 0 failures/errors/skipped**. Неизменённые
модули использовали допустимые Gradle `UP-TO-DATE`; затронутые проверки
повторно исполнены. Пройдены архитектурные границы, Native runtime lock graphs,
dependency verification, документация и внешний Notes consumer на Java 17.
JVM ZIP и install layout собраны. Область этой приёмки — JVM; native binary
этим запуском не пересобирался.

Реальный PTY gate на собранных JAR:

```sh
python3 -B verification/ui/run.py --java /path/to/java25 \
  --classpath 'apps/tuink/launcher/build/install/tuink/lib/*' \
  notes folder-explorer project-search tool-palettes picker-navigation tabs history
```

Все **7 сценариев прошли**. Notes использует два отдельных процесса и private
profiles. Проверены decoded YAML title-only hit→body start, dirty BODY search
без записи, Save из Preview с точными BOM/CRLF/unknown YAML bytes, отдельный
Undo даты, создание `(2)` без изменения занятого файла и равенство начальных
дат, сохранность другого draft и возврат к тому же обычному корню.

## Ресурсы и воспроизведение

Сборки выполнялись последовательно в отдельном cgroup: `MemoryMax=2560M`,
`MemoryHigh=2048M`, `MemorySwapMax=0`. Финальный полный gate: пик около
2098 МиБ, `oom=0`, `oom_kill=0`, swap этого cgroup — 0. PTY gate: пик
189 МиБ, без OOM и swap. Порог `MemoryHigh` применял мягкое ограничение;
параметры JVM, объёмы memory probes и их deadlines не уменьшались.

Каталог ограничен 20 000 записями, глубиной 64, 32 МиБ на файл, 512 МиБ на
обход и весом metadata 4 Ми единиц. Frontmatter ограничен 64 Ки UTF-16,
иерархия тега — 64 уровнями. Search хранит до 8 МиБ результатов, по умолчанию
до 10 000 совпадений. Изменившиеся size/key/mtime закрытой заметки отвергаются
на существующем stat до открытия потока; полный SHA/after guard сохранён.
Принятая ошибка чтения не запускает бесконечные retry и не блокирует поиск
остальных заметок: выдача явно PARTIAL, повторная попытка — по новой ревизии
или явному Refresh. Это проверки ограничений, не замер ускорения старого HDD.

Точные source archives, hashes, команды, cgroup samples, XML summary и terminal
captures текущего запуска находятся в игнорируемом `build/verification/notes-v1/`:
`gate-source-v4.*`, `final-check-v4.*`, `junit-results.json`, `pty-final.*`,
`pty-final/run-jrvt44dz/result.json` и `notes-manifest.json` в том же PTY run.
Source hashes не менялись во время полного gate. После него менялась только
документация; её обновлённый payload проверяется и упаковывается отдельно.

Ограничения YAML и канонического пути vault перечислены в
[руководстве](../../docs/notes.md). Старые схемы конфигурации не мигрируются.
