# Приёмка шага G2.0 целиком

Исходная ревизия: `356e8098d`; незакоммиченная реализация G2.0.1–G2.0.3
сохранена и дополнена общими настройками и обновлением представлений.
Манифесты рабочего дерева, команды, exit codes и счётчики памяти хранятся в
`/tmp/tuink-foundation-20261121-tr5rshin`.

Выполнены Settings → Git → Refresh / Limits / Capabilities, обновление
Git Changes и Files после собственной записи, отзыв старого запроса статуса,
сохранение выбранного пути и прокрутки. Сохранённый Diff сохраняет свой текст,
но после записи помечается устаревшим: новую версию открывают из Git Changes.
Stage меняет Index; saved/open baselines документа и Undo сохраняются.

Refresh now доступен без обнаруженного репозитория. Фоновое обновление локальное;
Manual only не отключает discovery нового контекста, явный Refresh и обновление
после собственной записи. Ручной Refresh обновляет оба координатора статуса,
включая вызов из History при ещё недоступном общем Git. Fetch автоматически
не запускается.
Лимиты по умолчанию: 5000 записей статуса/файлов, 5000 коммитов истории,
1024 KiB на сторону Diff, 16 KiB на поток журнала. Поддержаны меньшие лимиты
и 10000 записей статуса; ограничения stdout/stderr, количества и длины строк
не снимаются.
Журнал фиксирует лимит на запуск операции; готовые снимки не заменяются фоном.
Capabilities проверяет системный Git и локальный LFS, показывает доступные
операции и ограничения. Управление LFS и будущие команды не выдаются за готовые.

Проверена отмена scrollbar capture до удаления scope при resize, скрытии и
внешнем исчезновении `.git`; это касается Git Changes, Branches и History.
Неактивные виджеты не получают focus; используются общие меню и List/Tree
scrollbars tuiframe.

Предварительный focused-fixed: 46 Java-тестов, 0 failures/errors/skipped;
JVM installDist собран. Матрица настоящего окна включает Single/Equal/Custom,
перемещение выбранного файла из Unstaged в Staged, старый Diff, Buffer/Undo,
проверки индекса и HEAD системным Git. Сохранение и explicit repair настроек,
ограничения backend и отзыв старого status проверены отдельно.
После добавления Refresh now прошёл preflight для настоящего окна и меню Git.

Предварительный PTY `git-foundation` прошёл:
`/tmp/tuink-foundation-20261121-tr5rshin/pty/run-b51ivkdf`, журнал
`pty-foundation.log`. Проверены компактное меню, восстановление предпочтений,
общий Find в диагностике, работа Source/Undo и отсутствие Git в PATH.

Дополнительно прошёл final-regressions: исправлена гонка позднего discovery Git
с открытием локального снимка в Diff; обновление Git сохраняет локальный выбор
и его compare epoch. Capabilities сохраняет физическую идентичность репозитория
и доступность текущего Stage/Stop для одного файла без рабочей папки, в том
числе при Manual only. Итоговая приёмка шага G2.0 завершена.

Полный `check :app:uiHarnessTest :app:installDist` прошёл на закреплённом JDK:
5960 JUnit-тестов, включая 2949 TUI и 100 Git backend, без failures/errors/skipped;
61 тест терминального стенда. JVM-дистрибутив собран. Итоговые команды и exit
codes — `whole-step-final-result.json` и `harness-check-result.json`, журналы —
одноимённые `.log`. После уточнения PTY-фикстур повторный общий check использовал
те же успешно проверенные Java-классы: 8 выполненных и 118 UP-TO-DATE задач.
Сводка JUnit — `junit-results.json`.

В одном итоговом PTY-прогоне прошли все 15 сценариев: git-foundation,
git-operation, git-stage, git-actions, git-menu, git-workspace, git-status,
git-branches, git-history, git-tree, file-history, history-views,
palette-scrollbars, palette-layouts и notes. Проверено совместное открытие
Notes/Git и все семь палитр; drag выходит за границу, release, Escape и resize
сохраняют документы, индекс и HEAD. В Stage-фикстуре явно отключён auto reload:
проверяется Undo без последующего автоматического перечитывания внешнего файла.
Фокус Source проверяется обратимым Shift-перемещением курсора, независимо от
аппаратного/программного курсора; байты и состояния Git проверяются отдельно.

Артефакты итогового PTY: `/tmp/tuink-foundation-20261121-tr5rshin/pty/run-9p8i2ux3`;
журнал и манифест — `pty-complete.log`, `pty-complete-result.json`.
Рабочее дерево не менялось во время общего check и терминального прогона;
оба baseline совпадают. OOM-событий нет. После приёмки обновлены только статус
планов и этот отчёт; остальные файлы сверены с `verified-files.json`.

Ограничения первого Stage из G2.0.2 сохранены: удалённые файлы, конфликты,
symlinks/submodules, post-index-change hooks и полный Save and stage относятся
к следующим шагам. Unstage и Commit выполняются в G2.1.
