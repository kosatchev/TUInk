# Приёмка G2.5 и M3: сеть и создание репозиториев

Статус на 2026-11-22: **G2.5 выполнен целиком, M3 пройдена**.

## Реализовано и проверено

| Пункт | Результат |
|---|---|
| G2.5.1 | Remotes в основной области: имя, Fetch/Push URL, scope, время и результат Fetch. Add/Edit/Remove меняют только выбранную локальную секцию config; отмена и устаревший config сохраняют остальные настройки и refs. Секреты существующих HTTP URL скрыты; новые адреса с credentials/query отклоняются. |
| G2.5.2 | Системный credential helper проверен через настоящий smart HTTPS с доверенной тестовой CA; настоящий OpenSSH использует частный ssh-agent с проверкой host key. Ошибки авторизации различимы, скрытого чтения stdin нет. |
| G2.5.3 | Fetch/Fetch all обновляют tracking, счётчики и известное время получения. HEAD, index bytes, saved disk, dirty Buffer и Undo сохраняются. Проверены частичный Fetch all, остановка дочернего процесса и известная актуальность результата. |
| G2.5.4 | Обычный Push показывает направление, точные OID и исходящие коммиты, предлагает Set upstream. Сервер получает только коммиты. Проверены отдельный Push URL, non-fast-forward, отказ hook, принятый Push с ошибкой транспорта и неопределённый результат с явным Check result. |
| G2.5.5 | Отправка выбранного тега или всех доступных тегов; отдельные Delete remote branch/tag с просмотром remote/ref/OID. Локальные refs сохраняются. Проверены сменившиеся серверные ветка и тег, аннотированный тег и частичный отказ update hook. |
| G2.5.6 | Pull выполняет только fast-forward показанного направления и точного подготовленного OID. Подтверждены HEAD/index/disk, несколько Source, отдельный Markdown Preview и появившийся Notes при выключенном auto-reload. Dirty, divergence и Cancel сохраняют данные; Merge/Rebase/autostash не выбираются. |
| G2.5.7 | File → Clone repository / Create repository доступны вне Git. URL, каталог, ветка и Open after используют обычное открытие папки с сохранением фокуса документа. Проверены непустая цель, неверный адрес, отказ записи и остановка Clone; частичные данные остаются доступны без вечной блокировки повторной операции. |
| G2.5.8 | Общий скрытый TextField и мост Git/SSH askpass: последовательные запросы имени, пароля и парольной фразы. Ответ не копируется в clipboard и не сохраняется в config/журнал. System prompt использует отдельный терминал; проверены Console, настроенный helper с настоящим pinentry-curses и закрытие владельца/процесса. Неподдерживаемые механизмы требуют настроенного helper/agent с явным сообщением. |
| G2.5.9 | M3: Clone → Save/Stage/Commit → Push и тег → второй Clone → Fetch → dirty Pull/Cancel/Undo → fast-forward Pull. Независимый Git подтвердил серверные OID, tracking и сохранность открытого внешнего документа. Сценарии доступны с клавиатуры без мыши. |

Сетевые формы используют общий диалог Git, стандартные DropDown/ListView/TextField,
общего владельца операции, журнал и Stop/Check result. После авторизации и Review
Enter запускает подготовленное действие. При изменении полей или входных данных
нужен новый Review. Правый клик не используется.

## Проверки

Oracle GraalVM 25.0.4+7.1, Git 2.43.0, Python 3 и OpenSSH.
Проверки и native выполнены последовательными фазами на одном неизменном
checkout (baseline JSON обеих фаз совпадают):

```sh
./gradlew --offline --no-daemon --no-parallel --max-workers=1 \
  -Dorg.gradle.java.installations.paths=<pinned GraalVM> \
  check :app:uiHarnessTest :app:installDist \
  -Pmusl=false -Ppgo=false -PnativeMarch=compatibility
./gradlew --offline --no-daemon --no-parallel --max-workers=1 \
  -Dorg.gradle.java.installations.paths=<pinned GraalVM> \
  :app:nativeDist -Pmusl=false -Ppgo=false -PnativeMarch=compatibility
```

Обе итоговые фазы — **exit 0**, checkout unchanged, cgroup OOM/OOM-kill — 0.
`final-jvm-result.json`: 296,7 с; `native-glibc-result.json`: 367,8 с.

- **6117 JVM-тестов**, 0 failures/errors/skipped; Git JVM — **202**, TUI — **2996**.
  Сводка — `jvm-tests-final.json`. Для неизменённых модулей использованы результаты UP-TO-DATE.
- **61 тест Python-обвязки**, exit 0.
- `git diff --check` не обнаружил ошибок. Git HEAD не изменён.
- Python-фикстура HTTPS/SSH объявлена входом тестовых задач обоих JVM-модулей,
  поэтому изменение фикстуры запускает их повторно.

Новые JVM PTY: `git-network`, `git-network-auth`, `git-network-ssh`.
HTTPS проверяет также неверный пароль и Cancel; SSH — агент и защищённый ключ
без агента. Все три сравнивают termios до запуска и после обычного выхода.
Локальный SSH-сервер — дополнительная Python-фикстура Paramiko; клиент —
установленный OpenSSH. Новых runtime-зависимостей у приложения нет.

Восемь JVM PTY-сценариев прошли на одинаковых runtime JAR:

- Новые три — `pty-input/run-g3_ml0o0/result.json`, `failed: []`.
- Прежние `git-refs`, `git-switch`, `git-operation`, `terminal-attributes` —
  `pty-regression/run-9nvfoh26`; `git-workflow` после исправления ожидания
  завершения Refresh — `pty-workflow/run-y8w_xawi/result.json`, `failed: []`.
- Неизменяемые **40 JAR** — `tested-jvm/lib`, SHA256 — `tested-jvm/manifest.json`.
  Они побайтно совпадают с итоговым installDist.

В первом прогоне прежнего сценария M2 обнаружено ожидание внешней ветки без
явного Refresh. Тест исправлен; полный повторный прогон прошёл. В PTY-сценарии
Commit ожидание больше не выбирает строки до завершения Refresh.

Native glibc — `build/native-dist/glibc/tuink`, ELF x86-64 PIE, glibc loader,
`-O3`, compatibility CPU, два потока и heap компилятора 3 ГиБ, без обученного PGO.
SHA256: `be3e888f3aaff47f8f6bdb866f1013f6d4aebdde6ce8b771ac35025922a9b7df`.

- Native PTY: все три сетевых сценария прошли, `native-smoke/run-hx6_knl5/result.json`,
  `failed: []`. Termios восстановлен во всех трёх; сохранены Git facts и текстовые снимки.
- `native-helper-result.json`: настоящий native internal askpass в отдельном PTY
  принял скрытый ответ, передал его владельцу по loopback и завершился с exit 0.
- Native и JVM terminal logs проверены на отсутствие введённых тестовых паролей.
- Первый native-запуск остановлен при падении доступной памяти. После её
  освобождения сборка завершилась успешно с контролем запаса: максимум RSS
  компилятора — около **3,04 ГиБ**, минимум доступной памяти — **2,84 ГиБ**,
  остановки по guard и OOM отсутствуют (`native-guard.json`).

## Границы реализации

- Только обычный Push. Force Push с lease, Merge/Rebase и прочие следующие шаги здесь не реализуются.
- Наследуемые remotes видны как read only. Для изменения и сетевой операции используется repository-local remote. Несколько Push URL требуют отдельных remotes.
- Автоматическое установление результата после ошибки ограничено пятью секундами и не запрашивает новый секрет. Неустановленный серверный результат требует явного Check result и нового Review перед повтором. Остановка соединения сама по себе не доказывает отмену записи на сервере.
- Pull требует чистого index, проверяет затронутые saved-файлы и не выполняет autostash. Подготовка ограничена 5000 путями, UTF-8 именами и 64 МиБ на проверяемый файл. Обзор списка коммитов ограничен 100 строками. Превышение бюджета имеет явный результат.
- Clone не удаляет частичную папку. Ошибка Clone показывает наблюдаемое локальное состояние; наличие части файлов не означает успешное клонирование.
- Настроенные helper/agent используются как есть; TUInk не становится хранилищем паролей. Стандартные Git/SSH askpass поддержаны, произвольный интерактивный протокол helper требует отдельного системного prompt или внешней настройки.

Семантика сверена с первоисточниками: [Git fetch](https://git-scm.com/docs/git-fetch),
[Git push](https://git-scm.com/docs/git-push), [credentials](https://git-scm.com/docs/gitcredentials)
и [Git clone](https://git-scm.com/docs/git-clone).

До начала работ сохранены 145 изменённых/новых файлов, binary diff и архив в
`/tmp/tuink-network-20261121-jn1qub0c`. Все прежние файлы сохранены, reset/stash
не использовались. HEAD остался `356e8098df36fd8b3ded321d65e2eae437d84581`.
Проверки используют только временные репозитории, отдельные HOME и loopback-серверы.
DEB в этом шаге не собирался.

Следующий шаг — **G2.6: конфликты и Merge**.
