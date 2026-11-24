# Приёмка G2.2: ветки, tracking, Switch и локальные теги

Шаг G2.2 выполнен целиком. Контрольная точка M2 остаётся открытой до G2.3–G2.4.
Исходный HEAD — `356e8098df36fd8b3ded321d65e2eae437d84581`.
Незакоммиченная работа G2.0–G2.1 сохранена; коммиты проекта и Push не выполнялись.
Исходный снимок 106 изменённых/новых файлов, diff и архив находятся в
`/tmp/tuink-branches-20261121-pgbk4aax/before.json`, `before.diff`, `before.tar.gz`.
Полные манифесты, команды и exit codes находятся в том же каталоге.

## Выполненные сценарии

| Часть | Результат и независимая проверка |
|---|---|
| G2.2.1 | New branch создаёт локальную ветку от показанного OID без переключения по умолчанию; Switch after creation — отдельный выбор. Rename переносит конфигурацию и reflog. Delete проверяет слияние с HEAD; Force delete требует отдельной галочки. OID, config, индекс и рабочие байты проверены системным Git. |
| G2.2.2 | Создание локальной tracking-ветки из remote-tracking ref, Set/Clear upstream и локально известные ↑/↓. Проверены bare remote, два клона, точный OID и `branch.*.remote/merge`. Внешний Fetch сдвигает ref и отзывает старое действие; приложение не выполняет Fetch или серверное удаление неявно. |
| G2.2.3 | Switch согласует dirty-документы через Save / Save copy / Cancel. Save copy использует обычный Save As и меняет привязку документа на копию. Проверены отказ Git, успешное сохранение непересекающейся правки, Undo, неактивный Source, frozen Markdown Preview, появление/исчезновение пути и Notes vault. Подмена `.git` связанного worktree не приводит к записи в другой worktree. |
| G2.2.4 | Lightweight и Annotated, аннотация, точный commit OID, обновление графа и Tag details на общем текстовом представлении. Проверены дубликат, сдвинувшийся ref и сохранность серверного тега при локальном Delete. Настроенный signing наследуется Native Git: отказ тестового signer не обходится. |

F8 → Branch and tag actions фиксирует выбранную ветку, тег или коммит;
для Source используется текущий HEAD. Enter продолжает раскрывать граф.
Actions for selection → Tag details открывает доступные для поиска и копирования
данные тега. Dropdown, TextField, TextArea, CheckButton, focus и scrollbar
используют существующие компоненты tuiframe.

Записи проходят через общий owner операции и очередь по физическому common Git
directory. Создание/удаление/переименование refs используют Git-транзакции с
ожидаемыми OID и `--no-deref`: внешняя подмена символическим ref не удаляет
постороннюю ветку. Конфигурация публикуется под `config.lock`; чужой lock
сохраняется. Для Switch фиксируется также индекс. После Stop/ошибки читается
фактический исход; остановка не считается откатом.

После Switch обновляются документы и live/frozen Preview, Files, Notes discovery,
история и состояния поиска/Diff. Ответы до записи отзываются. Старые Diff сохраняют
свой текст и помечаются устаревшими. Изменение доступности Continue больше не
повторяет отложенный запрос фокуса: после выбора Force фокус остаётся на галочке,
Tab переводит его на подтверждение.

## Проверки и артефакты

Инструменты: Oracle GraalVM 25.0.4+7.1, системный Git 2.43.0, Python 3.
Итоговый общий запуск — exit 0, неизменность рабочего дерева между началом и
окончанием подтверждена в `release-verification-result.json`:

```sh
./gradlew --offline --no-daemon --no-parallel --max-workers=1 \
  -Dorg.gradle.java.installations.paths=<pinned GraalVM> \
  check :app:uiHarnessTest :app:installDist :app:nativeDist \
  -Pmusl=false -Ppgo=false -PnativeMarch=compatibility
```

- 6023 JVM-теста, 0 failures/errors/skipped; Git JVM — 139, TUI — 2968.
  Сводка `jvm-tests-final.json`; portable API проверен внешним Java 17 consumer.
  Результаты UP-TO-DATE использованы для неизменённых модулей.
- 61 тест Python-обвязки PTY, exit 0.
- 20 настоящих JVM PTY-сценариев, exit 0, `failed: []`:
  `pty-release/run-t_ez7089/result.json`; 137 текстовых снимков и terminal logs.
  Неизменяемый classpath: `tested-jvm/lib`, hashes — `tested-jvm/manifest.json`.
- Native glibc: `build/native-dist/glibc/tuink`; `-O3`, compatibility CPU,
  два потока, heap компилятора 3 ГиБ. Обучаемый PGO выключен; vendor ML-inferred
  оптимизация остаётся стандартной настройкой GraalVM.
- Native PTY: `git-refs`, `git-switch`, `git-batch`; все exit 0.
  Снимки, логи, SHA256 и независимые Git-манифесты — `native-smoke/result.json`
  и соседние файлы. SHA256 бинарника: `36840caea5ee5dbe93ed1f311dd77161a159c4e3ae219184aa6293ea63d9dce2`.

JVM PTY-фикстуры: `/tmp/tuink-ui-hrwmji27`.
Системный Git подтвердил в `git-refs-manifest.json`: HEAD
`96f08f9dc59d9bd5cbbb047cbeca7f2536031a34`, локальные main/tracking,
только v-light, одинаковые `TEXT_MAIN\n` на диске и в индексе.
В `git-switch-manifest.json` зафиксированы возврат на main и исходные байты.
Эти OID принадлежат тестовым репозиториям, а не проекту TUInk.

Промежуточные прогоны сохраняются отдельно. В них исправлены ожидания текста
Capabilities и проверка фокуса; прерывания Gradle/Native перед исправлениями
были намеренными. Для приёмки использован итоговый успешный запуск. Счётчики
`oom`/`oom_kill` актуального cgroup не увеличились.

## Границы

- Базовые функции сохраняют Git 2.31+. Новые действия над refs требуют Git 2.36+
  из-за NUL-safe `worktree list -z`; на старом Git показана явная причина и запись
  запрещена. Проверка границы использует обёртку, эмулирующую вывод версии 2.31; рабочие операции проверены настоящим Git 2.43.
- Rename/Delete занятой ветки требуют сначала переключиться в занимающем её
  worktree, включая текущий. Обычный Delete проверяет слияние именно с HEAD.
- Rename, Switch и source-ref leases при создании тега требуют files ref storage.
  Reflog Rename ограничен 4 МиБ; при невозможности завершить перенос сохраняется
  резервный файл с путём в диагностике. Конфигурация ограничена 1 МиБ;
  просмотр аннотации — 1 МиБ UTF-8; новая аннотация — 64 КиБ.
- Switch использует обычный Git без force/merge/auto-stash и без рекурсивного
  обновления submodule. При отказе сохраняются фактические диск/индекс/HEAD,
  текст и Undo согласуются с этим исходом.
- Проверка подписи, серверные операции, фрагменты Stage и исправление коммитов
  относятся к следующим шагам; наличие аннотации не означает проверку подписи.

Следующий шаг — [G2.3: фрагменты и восстановление](../../docs/git-implementation-checklist.md).

Размер native: 62130440 байт. Итоговый gate: 1353.1 с; native-фикстуры: `/tmp/tuink-native-branches-58bsg2hz`.
