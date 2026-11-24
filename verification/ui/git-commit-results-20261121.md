# Приёмка G2.1 и M1: подготовка файлов и Commit

Статус на 2026-11-21: **G2.1 выполнен целиком, M1 пройдена**.
Следующий шаг — G2.2, управление локальными ветками, tracking и тегами.

## Проверенное дерево и окружение

Исходный HEAD рабочего репозитория: `356e8098df36fd8b3ded321d65e2eae437d84581`.
Изменения G2.0 и G2.1 находятся в рабочем дереве; коммиты проекта и push
в ходе этой приёмки не выполнялись. Все приведённые ниже OID созданы
в изолированных временных репозиториях.

Резервная копия исходного дерева, diff и манифест:
`/tmp/tuink-m1-20261121-9a0okjc5/before.tar.gz`, `before.diff`, `before.json`.
Общий каталог доказательств — `/tmp/tuink-m1-20261121-9a0okjc5`.
Для каждого Gradle-прогона сохранены baseline/result JSON с HEAD, status,
хешем полного diff и хешами новых файлов. Итоговые прогоны подтвердили
`checkout_unchanged=true`; счётчики `oom` и `oom_kill` остались нулевыми.

Использован Oracle GraalVM `25.0.4+7.1` из локального toolchain,
Gradle offline, `--no-daemon --no-parallel --max-workers=1` и явный
`org.gradle.java.installations.paths`. Свойства проекта не менялись.

## Реализация и предметные проверки

| Подэтап | Принятый результат |
|---|---|
| G2.1.1 | Stage/Unstage через Actions и Space; новый репозиторий, additions/deletions/rename, staged+unstaged, необычные имена, CRLF, clean filters и executable mode. Unstage меняет индекс, сохраняя диск и Buffer/Undo. |
| G2.1.2 | Сворачиваемые группы и отдельная Unsaved, включая tracked-файл без изменений на диске. Stage all saved changes / Unstage all подтверждают репозиторий и количество файлов; результаты доступны по файлам. |
| G2.1.3 | Commit показывает репозиторий, ветку и состав индекса; Summary и многострочный Description, Tab/Shift+Tab, Enter внутри Description, staged Diff и восстановление того же черновика. Изменение HEAD/индекса требует Refresh. Черновики разных worktree разделены. |
| G2.1.4 | Identity читает Git config и effective author, предлагает Repository/Global и пишет только на Apply. Проверены отмена, неверные значения, оба scope и фактический автор. |
| G2.1.5 | Обычный native Git commit использует индекс, hooks и настроенную подпись. Перечитываются созданный OID и состав; проверены отказ hook, изменение индекса hook, reference-transaction, смена HEAD в post-commit и отказ настроенного signer. Сообщение при отказе сохраняется. |
| G2.1.6 | Пройден M1: изменить → Save → Diff → Stage → Commit, обратный Unstage, dirty choices, batch, Cyan/Mono, узкий терминал, resize, grey/disabled меню и ‹ Back. Проверены JVM и настоящий native glibc. |

Save and stage использует обычный протокол Save и его точный receipt.
Внешнее изменение файла требует стандартного overwrite-подтверждения.
Отмена подтверждения не оставляет отложенный Stage. Закрытие документа
во время последующей подготовки отзывает продолжение; второй запрос записи
не допускается. Это проверено управляемым барьером в read-only clean filter,
а не случайной задержкой. Новые изменения буфера не подменяют сохранённые байты.

Для rename проверяется и исходная запись индекса: Unstage не перезаписывает
новую внешнюю запись под прежним именем. Пакетная запись сохраняет результаты
отдельных файлов при изменении одного из входов. Ошибка после публикации
индекса не выдаётся за откат. Неизвестный исход требует Check result.

Описание и forms используют общие widgets tuiframe: TextField/TextArea,
FocusScope, ListView, текстовые gestures, scrollbars и pointer capture.
Построение геометрии остаётся в WindowChrome. После закрытия Commit сохраняется
сообщение; тяжёлый preview индекса не удерживается в закрытом черновике.

Предметные тесты находятся в `GitWorkflowTest`, `GitStageTest`,
`GitOperationTest`, `GitDialogIntegrationTest`, `GitWorkflowControllerTest`,
`GitDialogsTest`, `GitPanelTest`, `RepositoryOperationSessionTest` и `TextAreaTest`.

## Общий gate

```sh
./gradlew --offline --no-daemon --no-parallel --max-workers=1 \
  -Dorg.gradle.java.installations.paths="$JAVA_HOME" \
  check :app:uiHarnessTest :app:installDist
```

Итог: exit **0**, `whole-step-verified.log` и `whole-step-verified-result.json`.
**5995 JVM-тестов**, включая **2959 TUI**, **120 Git JVM** и **351 widgets**;
ошибок, failures и skips нет. **61 тест UI harness** также прошёл.
Неизменённые задачи `UP-TO-DATE` учтены; clean/rerun не выполнялись.
Сводка XML — `junit-summary.json`.

После общего gate добавлены регистрация и описание PTY-сценария `git-batch`;
Java-код не менялся. UI harness затем повторно прошёл в native-прогоне.

## Настоящий PTY: JVM

```sh
python3 -B verification/ui/run.py --java "$JAVA_HOME/bin/java" \
  --classpath '/tmp/tuink-m1-20261121-9a0okjc5/verified-jvm/lib/*' \
  --output-root /tmp/tuink-m1-20261121-9a0okjc5/pty \
  git-workflow git-workflow-compact git-batch git-foundation git-operation \
  git-stage git-actions git-menu git-workspace git-status git-branches \
  git-history git-tree file-history history-views palette-scrollbars palette-layouts notes
```

**18/18 PASS**, exit **0**. Прогон: `pty/run-a5bpjqpn`,
общий log — `pty-verified.log`. JAR зафиксированы отдельной копией и
манифестом `verified-jvm/manifest.json`; изменение classpath во время PTY
не обнаружено. Снимки и `terminal.log` сохранены по каждому сценарию.

Основные OID:

- Первый Commit: `eccc9ecd917ec68814de0b2f7ae1633febed745c`.
- Commit после отказа hook и Refresh: `98e4680cd6d45a179596db0d6b3d05f495085d29`.
- Узкий Mono: `e37b1282ac6b5f9c455fc52baf3a6c2b64013bde`.

В основном сценарии коммиты содержат только `code.txt`; `other.txt` остаётся
неподготовленным и сохраняет `other unchanged\n`. После Save and stage
диск и индекс содержат `dirty saved base\n`; Undo и Redo сохраняются.
В batch-сценарии HEAD неизменён, после Unstage all индекс снова содержит
`base code\n`, диск — `saved code\n`, новый файл остаётся на диске untracked.
Полные значения — в трёх `*-manifest.json`.

## Native glibc

```sh
./gradlew --offline --no-daemon --no-parallel --max-workers=1 \
  -Dorg.gradle.java.installations.paths="$JAVA_HOME" \
  :app:uiHarnessTest :app:nativeDist \
  -Pmusl=false -Ppgo=false -PnativeMarch=compatibility
```

Exit **0**, `native-glibc.log` и `native-glibc-result.json`.
GraalVM: `-O3`, builder heap 3 GiB, 2 compiler threads, peak RSS **3,30 GB**,
без OOM. Это обычная glibc-сборка без собственного обученного PGO-профиля.

Бинарник — `build/native-dist/glibc/tuink`, ELF x86-64 PIE с glibc loader,
**61 868 296 байт**, `TUInk 0.20.0`.
SHA-256: `14b904223cd1d7e131dd33fdd1ec2f7cb8f793c8c73a1238fc093760e7efe943`.

Скрипт `run_native_smoke.py` из каталога доказательств использует тот же
Session с `native_executable`: **git-workflow, git-workflow-compact, git-batch**.
Все три процесса завершились с exit **0**, `failed=[]`; SHA бинарника
до/после запуска совпадает. Протоколы, снимки и manifests — в `native-smoke/`,
общий log — `native-smoke.log`.

Native OID:

- Первый Commit: `0b596fddb386d7fe18bdcfe4e40995bef41066b6`.
- Commit после Refresh: `adc5599ce43b003a14e2868b3f90f28a20d6128e`.
- Mono: `96985ade10f3f6ba6a106ce617e9d0afcd3abb45`.

Состав и сохранённые данные совпадают с ожиданиями JVM-сценариев.
DEB на этом шаге не собирался.

## Границы шага

Stage/Unstage целого файла ограничены обычными resolved-файлами; saved bytes
и индекс — до 32 MiB, Diff имеет собственный меньший бюджет. Conflicts,
symlinks, submodules и неподдерживаемые index flags получают явный отказ.
Неподдерживаемая подготовка batch останавливает его до записи; изменение
входа уже после подготовки отражается в результатах конкретных файлов.

Commit проверяет индекс/HEAD перед native-запуском и перед пользовательским
pre-commit, затем проверяет фактический результат. Изменения во время hooks
не откатываются; состав, отличный от показанного, отмечается для просмотра.
Продолжения Merge/Rebase/Cherry-pick/Revert остаются в соответствующих будущих
шагах. Собственный интерфейс ключей подписи и сетевые операции не добавлялись.
