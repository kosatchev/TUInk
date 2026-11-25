# Приёмка G2.6: конфликты и Merge

Статус на 2026-11-22: **все пять пунктов G2.6 выполнены**.
Следующий шаг — G2.7 (Stash); контрольная точка M4 остаётся открытой до его завершения.

## Реализовано и проверено

| Пункт | Результат |
|---|---|
| G2.6.1 | Current operation читает реальные MERGE_HEAD, rebase/am и sequencer metadata. Доступны только применимые Continue/Skip/Abort; Merge завершается обычным Commit. Операции обнаруживаются после повторного открытия, Refresh и внешних изменений. Для Stash-конфликта без записанного владельца продолжение не выдумывается. |
| G2.6.2 | Base / Current / Incoming читаются из настоящих стадий 1/2/3 с путями, modes и OID. При Rebase явно показаны rebased HEAD/onto и replayed commit. Binary, отсутствующая сторона, rename/delete и ограниченное чтение показывают файловое состояние. Чтение сохраняет индекс и рабочие файлы. |
| G2.6.3 | Result принадлежит существующему Source: тот же документ, Undo, Find/Copy, выделение слова и Save. Блочные решения выполняются через API сессии и атомарный WorkspaceEdit с проверкой ревизии. Есть Previous/Next, Use current/incoming/both, отдельный Base и Auto / Side by side / Stacked. Проверены узкий терминал, resize, scrollbar capture и сохранность черновика при смене конфликта. |
| G2.6.4 | Mark saved Result resolved после подтверждения подготавливает только сохранённые байты выбранного пути. Файловые решения current/incoming/delete явные; независимый Git подтверждает точный blob и исчезновение unmerged stages, остальные записи индекса сохраняются. Устаревший индекс, изменённый файл, внешнее завершение и несохранённый Result не допускают применения прежнего решения. Save copy сохраняет черновик и Undo после перепривязки Source. |
| G2.6.5 | Merge показывает ref и точный OID, допускает fast-forward, а настоящее слияние останавливает перед стандартным Commit с двумя родителями. Добавлен отдельный Pull (Merge). Проверены чистое слияние, конфликт, пустая разница деревьев, несколько Source, отдельный Markdown Preview и появившиеся Notes при выключенном auto-reload. Проверены Abort после правок, внешний Rebase Continue/Abort, Cherry-pick Skip, отказ hook и попытка hook изменить родителей. |

## Проверки

Канонический набор выполнен на закреплённом Oracle GraalVM/JDK 25.0.4:

```sh
./gradlew --offline --no-daemon --no-parallel --max-workers=1 \
  -Dorg.gradle.java.installations.paths=.local/toolchains/oracle-graalvm-25.0.4/graalvm-jdk-25.0.4+7.1 \
  check :app:uiHarnessTest :app:installDist
```

- Exit 0: **6144 JVM-теста**, без ошибок и пропусков; неизменённые модули используют UP-TO-DATE.
- В составе набора — **3006 TUI**, **216 Git JVM**, 14 новых backend-сценариев Merge, 9 новых TUI-сценариев и 3 теста разбора маркеров, включая diff3 и Use both.
- **61 тест Python-обвязки**, а также проверки Java 17 API и документации прошли.
- Четыре JVM PTY-сценария прошли на одинаковых **40 JAR**, совпадающих с итоговым installDist: `git-merge`, `git-merge-external`, `git-fragments`, `git-operation`.
- Новые PTY проверяют реальные Git parents/index/disk, блоки и Undo, Stacked/узкий терминал, повторное открытие во время Rebase, dirty Cancel и Abort. Настройки termios восстановлены после обычного выхода.

В терминальной приёмке обнаружен выход длинных сведений операции за границы подтверждения. Сведения переведены в стандартный прокручиваемый ListView tuiframe; действия Save / Save copy / Cancel остаются внутри окна. Общая архитектурная проверка также потребовала убрать прямые вызовы движка из команд Merge; после перехода на API сессии она проходит. Ожидания PTY учитывают прокрутку компактного меню и завершение обновления строки состояния после Abort.

## Артефакты

Каталог проверки: `/tmp/tuink-merge-20261122-ckv_k7dz`.

- `full-check-final.log`, `full-check-final-result.json`: полный успешный набор, неизменность checkout во время запуска, 332,85 с, OOM/oom_kill = 0 до и после.
- `junit-summary.json`: результаты всех модулей; `tested-jvm/manifest.json`: SHA256 проверенных JAR.
- `pty-final/run-v0xlsrqk`: успешные Merge, фрагменты и Current operation/Stop. Первое ожидание строки состояния внешнего Rebase здесь было преждевременным.
- `pty-external-final/run-dl74hc16`: исправленный сценарий внешнего Rebase прошёл целиком, `failed: []`.
- PTY сохраняют текстовые снимки, terminal logs, Git facts и termios. Тестовые репозитории и HOME изолированы от пользовательских.
- `before.json`, `before.diff`, `before.tar.gz`: исходное рабочее дерево с 164 ранее изменёнными/новыми файлами. Ни один исходный файл не удалён; изменены только необходимые для шага файлы. HEAD остаётся `356e8098df36fd8b3ded321d65e2eae437d84581`.

Native и DEB в этом шаге не пересобирались. Существующий native из G2.5 не содержит G2.6; native-приёмка M4 относится к завершению G2.6–G2.7. Запуск Rebase/Cherry-pick/Revert и управление Stash остаются последующими шагами; здесь поддержаны чтение и применимые действия уже начатых операций. Неоднозначные, неподдерживаемые modes и пути без корректного UTF-8 остаются явно обозначенным файловым состоянием; поддержка дополнительных Git-возможностей не подразумевается.

Семантика стадий и операций сверена с первичными источниками Git: [merge](https://git-scm.com/docs/git-merge), [ls-files](https://git-scm.com/docs/git-ls-files), [checkout](https://git-scm.com/docs/git-checkout), [rebase](https://git-scm.com/docs/git-rebase).
