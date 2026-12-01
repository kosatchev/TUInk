# Полное ручное тестирование Git в TUInk

Актуально для версии 0.27.0 и завершённых G1, G2.0–G2.11. Это инструкция
для нового ручного прогона, а не запись о том, что все перечисленные действия
уже выполнены человеком. Автоматические сценарии и команды запуска описаны в
[руководстве терминальных проверок](../verification/ui/README.md).

Проверяются JVM ZIP, native glibc, static musl и бинарник из DEB. Полный
функциональный проход достаточно начать с одного варианта; для остальных
обязательны раздел V и контрольные сценарии M1–M7. При отличии поведения
повторить соответствующий раздел на каждом варианте.

## 1. Подготовка и протокол

Нужны Linux, настоящий терминал, Python 3.10+, Git 2.36+, tty/stty.
Для JVM нужен Java 25+. Для LFS — установленный git-lfs; для подписей —
ssh-keygen. Для полного сетевого стенда нужны openssl и Python-пакет paramiko.
Отсутствующую зависимость записывать как BLOCKED, а не PASS.

Все меняющие данные сценарии выполняются в лаборатории ниже. В качестве
тестового репозитория не использовать исходники TUInk или свой рабочий проект.
Helpers автоматизируют только подготовку и сверку; действия интерфейса
выполняются вручную.

В первом терминале задайте абсолютный путь к проверяемому исполняемому файлу:

~~~bash
export TUINK_TEST_BIN="/absolute/path/to/unpacked-release/tuink"
# Для JVM: /absolute/path/to/tuink-0.27.0/bin/tuink
# Для извлечённого DEB: /absolute/path/to/deb-root/usr/bin/tuink
export TUINK_SOURCE="/absolute/path/to/tuink-sources"
export TUINK_GIT_LAB="$(mktemp -d /tmp/tuink-git-manual.XXXXXX)"
printf 'Лаборатория: %s\n' "$TUINK_GIT_LAB"
"$TUINK_TEST_BIN" --version
git --version
stty -g > "$TUINK_GIT_LAB/terminal-before.txt"
~~~

Второму терминалу передать те же TUINK_GIT_LAB и TUINK_TEST_BIN.
У каждой копии свой тестовый домашний каталог, Git config, hooks и
XDG_CONFIG_HOME. Они передаются только дочерним процессам; HOME вашей
оболочки и настоящие настройки пользователя не меняются. Это существенно
для проверки Identity в Global scope, которая публикует файл .gitconfig.

Сохраните следующий helper:

~~~bash
cat > "$TUINK_GIT_LAB/lab.py" <<'PY'
import hashlib, json, os, re, subprocess, sys
from pathlib import Path

LAB = Path(__file__).resolve().parent
(LAB / "results").mkdir(exist_ok=True)
def place(name):
    if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_-]*", name):
        raise SystemExit("Use a simple case name, without paths")
    result = LAB / name
    if not result.resolve().is_relative_to(LAB):
        raise SystemExit("Case is outside this lab")
    return result
def env(name):
    settings = LAB / "settings" / name
    settings.mkdir(parents=True, exist_ok=True)
    test_home = settings / "home"
    test_home.mkdir(exist_ok=True)
    config = test_home / ".gitconfig"
    if not config.exists():
        config.write_text("[commit]\n\tgpgsign = false\n[tag]\n\tgpgsign = false\n"
                          "[core]\n\tautocrlf = false\n"
                          "[protocol \"file\"]\n\tallow = always\n", encoding="utf-8")
    result = {k: v for k, v in os.environ.items() if not k.startswith("GIT_")}
    result.update(HOME=str(test_home),
                  GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=str(config),
                  GIT_ATTR_NOSYSTEM="1",
                  XDG_CONFIG_HOME=str(settings / "xdg"))
    return result
def call(name, args, cwd=None, data=None, check=True):
    return subprocess.run(["git", "--no-optional-locks", *args],
        cwd=cwd or place(name), env=env(name), input=data,
        stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=check)
def git(name, *args, **kw):
    return call(name, list(args), **kw).stdout.decode("utf-8", errors="surrogateescape").strip()
def defaults(name, identity=True):
    hooks = LAB / "hooks" / name
    hooks.mkdir(parents=True, exist_ok=True)
    git(name, "config", "core.hooksPath", str(hooks))
    git(name, "config", "core.autocrlf", "false")
    if identity:
        git(name, "config", "user.name", "Manual Author")
        git(name, "config", "user.email", "manual@example.invalid")
def write(name, path, text):
    target = place(name) / path
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(text, encoding="utf-8")
def commit(name, title):
    git(name, "add", ".")
    git(name, "commit", "-m", title)
    return git(name, "rev-parse", "HEAD")
def fresh(name, remote=None):
    destination = place(name)
    if destination.exists():
        raise SystemExit("Case exists: choose another name")
    if remote is None:
        remote = LAB / "remotes" / (name + ".git")
        remote.parent.mkdir(exist_ok=True)
        git(name, "clone", "--bare", "--no-hardlinks", str(LAB / "seed.git"),
            str(remote), cwd=LAB)
        git(name, "--git-dir=" + str(remote), "config", "core.hooksPath",
            str(remote / "hooks"), cwd=LAB)
    git(name, "clone", "--no-hardlinks", str(remote), str(destination), cwd=LAB)
    defaults(name)
    for branch in ("feature", "conflict-side", "onto", "series",
                   "merge-topic", "bisect-series"):
        if call(name, ["show-ref", "--verify", "refs/remotes/origin/" + branch],
                check=False).returncode == 0:
            git(name, "branch", "--track", branch, "origin/" + branch)
    mapping_file = LAB / "case-remotes.json"
    mapping = json.loads(mapping_file.read_text()) if mapping_file.exists() else {}
    mapping[name] = str(remote)
    mapping_file.write_text(json.dumps(mapping, indent=2))
    print(destination)
def fingerprint(name):
    repo = place(name)
    paths = call(name, ["ls-files", "-co", "--exclude-standard", "-z"]).stdout
    files = {}
    for raw in set(paths.split(b"\0")) - {b""}:
        relative = os.fsdecode(raw)
        path = repo / relative
        if path.is_symlink():
            files[relative] = {"link": os.readlink(path)}
        elif path.is_file():
            with path.open("rb") as stream:
                sha = hashlib.file_digest(stream, "sha256").hexdigest() if hasattr(hashlib, "file_digest") else None
            if sha is None:
                digest = hashlib.sha256()
                with path.open("rb") as stream:
                    for chunk in iter(lambda: stream.read(65536), b""):
                        digest.update(chunk)
                sha = digest.hexdigest()
            files[relative] = {"sha256": sha, "mode": oct(path.stat().st_mode & 0o777)}
    index = Path(git(name, "rev-parse", "--path-format=absolute", "--git-path", "index"))
    common = Path(git(name, "rev-parse", "--path-format=absolute", "--git-common-dir"))
    configs = {"repository": common / "config",
               "global": LAB / "settings" / name / "home" / ".gitconfig",
               "worktree": Path(git(name, "rev-parse", "--path-format=absolute",
                                    "--git-path", "config.worktree"))}
    return {"head": git(name, "rev-parse", "--verify", "HEAD", check=False),
            "refs": git(name, "for-each-ref", "--format=%(refname) %(objectname)"),
            "index": hashlib.sha256(index.read_bytes()).hexdigest() if index.exists() else None,
            "entries": git(name, "ls-files", "--stage"),
            "config": {key: hashlib.sha256(path.read_bytes()).hexdigest()
                       if path.is_file() else None for key, path in configs.items()},
            "status": git(name, "status", "--porcelain=v1", "-z"),
            "files": files}
def seed():
    root = place("seed-work")
    # Use a regular helper-compatible name for all Git commands.
    name = "seed-work"
    if root.exists() or (LAB / "seed.git").exists():
        raise SystemExit("Seed already exists")
    root.mkdir()
    git(name, "init", "-b", "main")
    defaults(name)
    for path, text in {
        "src/code.txt": "".join("line %02d\n" % n for n in range(40)),
        "conflict.txt": "base\n", "delete-me.txt": "restore this file\n",
        "rename-before.md": "# Rename history\noriginal text\n",
        "flag.txt": "0\n", "script.sh": "#!/bin/sh\nprintf 'fixture\\n'\n",
        "README.md": "# Manual lab\n", "notes/first.md": "# First note\n#manual\n",
        "attachments/.gitkeep": "",
        ".tuink/vault.json": json.dumps({"format": 1, "notesDirectory": "notes",
                                       "attachmentsDirectory": "attachments"}),
        "каталог/пример с пробелами.txt": "Русский текст\t中文 👩‍💻\n",
    }.items(): write(name, path, text)
    (root / "attachments").mkdir(exist_ok=True)
    (root / "script.sh").chmod(0o755)
    (root / "binary.dat").write_bytes(bytes(range(256)) * 4)
    (root / "crlf.txt").write_bytes(b"first\r\nsecond\r\n")
    (root / "no-final-newline.txt").write_bytes(b"last line")
    ids = {"base": commit(name, "BASE")}
    git(name, "tag", "v-base")
    git(name, "switch", "-c", "feature")
    write(name, "feature.txt", "feature\n")
    write(name, "src/code.txt", "feature version\n")
    commit(name, "FEATURE")
    git(name, "switch", "-c", "conflict-side", "v-base")
    write(name, "conflict.txt", "incoming\n"); commit(name, "INCOMING")
    git(name, "switch", "-c", "onto", "v-base")
    write(name, "onto.txt", "onto\n"); ids["onto"] = commit(name, "ONTO")
    git(name, "switch", "-c", "series", "v-base")
    for file, title in [("one", "ONE"), ("squash", "SQUASH"), ("fix", "FIX"),
                        ("drop", "DROP"), ("two", "TWO")]:
        write(name, file + ".txt", file + "\n"); commit(name, title)
    git(name, "switch", "-c", "merge-topic", "v-base")
    write(name, "left.txt", "left\n"); commit(name, "MERGE_LEFT")
    git(name, "switch", "-c", "merge-child", "v-base")
    write(name, "right.txt", "right\n"); commit(name, "MERGE_RIGHT")
    git(name, "switch", "merge-topic")
    git(name, "merge", "--no-ff", "merge-child", "-m", "MERGE_NODE")
    write(name, "tail.txt", "tail\n"); commit(name, "MERGE_TAIL")
    git(name, "switch", "-c", "bisect-series", "v-base")
    ids["bisect_good"] = ids["base"]
    for n in range(1, 9):
        write(name, "flag.txt", "0\n" if n < 4 else "1\n")
        write(name, "step.txt", str(n) + "\n")
        oid = commit(name, "BISECT_%02d" % n)
        if n == 4: ids["bisect_first_bad"] = oid
    ids["bisect_bad"] = git(name, "rev-parse", "HEAD")
    git(name, "switch", "-c", "remote-only", "v-base")
    write(name, "remote.txt", "remote only\n"); commit(name, "REMOTE_ONLY")
    git(name, "switch", "main")
    git(name, "merge", "--no-ff", "feature", "-m", "MERGE_FEATURE")
    # Restore a two-hunk-friendly file while retaining feature's file history.
    write(name, "src/code.txt", "".join("line %02d\n" % n for n in range(40)))
    write(name, "conflict.txt", "current\n"); commit(name, "CURRENT")
    git(name, "mv", "rename-before.md", "rename-after.md")
    commit(name, "RENAME")
    for title, text in [("SEARCH_ADD", "[x].a+ original\n"),
                        ("SEARCH_REPLACE", "[x].a+ updated\n"),
                        ("SEARCH_REMOVE", "removed\n")]:
        write(name, "search.txt", text); ids[title.lower()] = commit(name, title)
    git(name, "tag", "-a", "v-release", "-m", "Annotated manual release")
    tree = git(name, "rev-parse", "HEAD^{tree}")
    tag_only = git(name, "commit-tree", tree, data=b"TAG_ONLY\n")
    git(name, "tag", "v-only", tag_only)
    ids["main"] = git(name, "rev-parse", "HEAD")
    (LAB / "seed-ids.json").write_text(json.dumps(ids, indent=2))
    git(name, "clone", "--bare", "--no-hardlinks", str(root),
        str(LAB / "seed.git"), cwd=LAB)
    print(json.dumps(ids, indent=2))

args = sys.argv[1:]
if not args: raise SystemExit("seed | new NAME | peer SOURCE NAME | init NAME | plain NAME | git NAME ... | bare NAME ... | run NAME [path] [--no-mouse] | snap NAME LABEL | same NAME LABEL | path NAME | remote NAME | id KEY")
action = args[0]
if action == "seed": seed()
elif action == "new": fresh(args[1])
elif action == "peer": fresh(args[2], LAB / "remotes" / (args[1] + ".git"))
elif action in ("init", "plain"):
    name = args[1]; place(name).mkdir(); env(name)
    if action == "init":
        git(name, "init", "-b", "main"); defaults(name, identity=False)
    print(place(name))
elif action == "git":
    r = call(args[1], args[2:], check=False)
    sys.stdout.buffer.write(r.stdout); sys.stderr.buffer.write(r.stderr)
    raise SystemExit(r.returncode)
elif action == "bare":
    mapping = json.loads((LAB / "case-remotes.json").read_text())
    r = call(args[1], ["--git-dir=" + mapping[args[1]],
                     *args[2:]], cwd=LAB, check=False)
    sys.stdout.buffer.write(r.stdout); sys.stderr.buffer.write(r.stderr)
    raise SystemExit(r.returncode)
elif action in ("path", "remote"):
    print(place(args[1]) if action == "path" else
          json.loads((LAB / "case-remotes.json").read_text())[args[1]])
elif action == "dirty":
    name = args[1]; root = place(name)
    lines = (root / "src/code.txt").read_text().splitlines(keepends=True)
    lines[1], lines[24] = "saved first change\n", "saved second change\n"
    write(name, "src/code.txt", "".join(lines))
    write(name, "new file.txt", "untracked version\n")
    (root / "delete-me.txt").unlink()
    (root / "rename-after.md").rename(root / "renamed-working.md")
    (root / "binary.dat").write_bytes((root / "binary.dat").read_bytes() + b"\xff\x00")
    (root / "script.sh").chmod(0o644)
    print(git(name, "status", "--short"))
elif action == "id": print(json.loads((LAB / "seed-ids.json").read_text())[args[1]])
elif action in ("snap", "same"):
    name, label = args[1:3]
    if not re.fullmatch(r"[A-Za-z0-9_-]+", label): raise SystemExit("Invalid snapshot label")
    target = LAB / "results" / (name + "-" + label + ".json")
    target.parent.mkdir(exist_ok=True)
    state = fingerprint(name)
    if action == "snap": target.write_text(json.dumps(state, ensure_ascii=True, indent=2))
    else:
        old = json.loads(target.read_text())
        differences = [key for key in state if state[key] != old[key]]
        if differences: raise SystemExit("CHANGED: " + ", ".join(differences))
        print("UNCHANGED: HEAD, refs, index, status, files, Git config")
elif action == "run":
    name = args[1]; tail = args[2:]
    relative = tail.pop(0) if tail and not tail[0].startswith("--") else "."
    target = (place(name) / relative).resolve()
    if not target.is_relative_to(LAB): raise SystemExit("Target is outside this lab")
    binary = Path(os.environ["TUINK_TEST_BIN"]).resolve()
    raise SystemExit(subprocess.call([str(binary), *tail, str(target)],
                                    cwd=place(name), env=env(name)))
else: raise SystemExit("Unknown action")
PY
python3 "$TUINK_GIT_LAB/lab.py" seed
tgit() { python3 "$TUINK_GIT_LAB/lab.py" "$@"; }
~~~

Helper не удаляет существующие копии: повторный сценарий запускайте с новым
именем. В новом терминале заново определите функцию tgit.

| Команда | Назначение |
|---|---|
| tgit new browse | Независимые bare remote и рабочий клон browse |
| tgit peer network-a network-b | Второй клон remote от network-a |
| tgit git browse status --short | Git в конкретной копии, с изолированным config |
| tgit bare browse show-ref | Проверка фактических серверных refs |
| tgit run browse | TUInk с явно открытой папкой |
| tgit run browse src/code.txt | Только файл, без явно открытой папки |
| tgit run browse . --no-mouse | Тот же контекст без мыши |
| tgit snap browse before | Сохранить Git/диск перед действием |
| tgit same browse before | Сравнить HEAD, refs, сырой индекс, файлы и modes |
| tgit id bisect_first_bad | Заранее известный правильный результат Bisect |
| tgit dirty prepare | Два блока текста, новый/удалённый/переименованный/binary/mode |

## 2. Общие правила каждого сценария

1. Дождаться завершения Reading/Refreshing. Выбрать цель и открыть **F8 → Git**.
   Проверять путь Repository/Target, OID и ветку в диалоге.
2. Для изменяющего действия пройти Review. Сначала отменить и проверить
   сохранность данных. Затем открыть заново, проверить план и подтвердить Apply,
   Start, Continue или Run tests — в зависимости от формы.
3. Нативную проверку выполнять после закрытия диалога и завершения операции,
   а не в середине переноса refs/index. При Stop сначала дождаться итогового
   состояния, затем использовать **Current operation → Check result**, если
   исход пока неизвестен. Stop не означает автоматический откат.
4. Перед чтением сделать snap; после чтения — same. Для записи сравнивать
   ожидаемые изменения отдельно: общий same закономерно не пройдёт.
5. В Source перед операцией ввести несохранённый маркер BUFFER_ONLY.
   Он не должен попадать в индекс, коммит или remote без явного сохранения/
   выбора версии. После возврата проверить текст и Ctrl+Z/Ctrl+Y.
6. После переключения активной вкладки повторно проверить цель. Старый ответ
   worker не должен открывать/изменять файл другого репозитория.

Управление: **F8** — Git, **F3** — View, **F5** — Settings;
**Alt+G** — Changes, **Alt+K** — Branches & Tags, **Alt+L** — история;
**Alt+R** — Refresh; стрелки/Enter — список и дерево; Tab/Shift+Tab — поля;
Esc — назад/отмена; Ctrl+F — Find; Ctrl+C — Copy; Ctrl+S — Save;
Ctrl+W — закрыть вкладку; Ctrl+Q — выход. Для действий используются меню,
панели и диалоги, правый клик не требуется. После изменения назначения клавиш
ориентироваться на текущие подсказки и меню.

Обязательная матрица интерфейса: 120×42, 80×24 и 38×12; мышь и --no-mouse;
цветная и mono-темы; Source и Markdown Preview; UTF-8/кириллица/emoji/табуляция,
LF/CRLF/BOM/файл без завершающего LF. Минимум каждую новую форму открыть
в узком окне, прокрутить до последнего поля и вернуться в обычный размер.

## G1. Обнаружение, палитры, история и Diff

### G1-A. Контексты открытия и актуальность

~~~bash
tgit new browse
tgit plain outside
printf 'outside\n' > "$TUINK_GIT_LAB/outside/plain.txt"
tgit snap browse before
tgit run browse
~~~

- В папке browse открыть src/code.txt. Files и File Search относятся к явной
  папке; Notes/Note Search — к vault; Git Changes и Git Branches & Tags —
  к репозиторию; History — к активному файлу.
- Повторить с **tgit run browse src/code.txt**: открытие одного файла не должно
  само выбирать папку для Files/File Search. Доступны применимые Git/Notes/
  History, без лишних палитр от прежнего проекта.
- Открыть outside/plain.txt и папку outside без Git/Notes; Git-команды
  недоступны. Проверить отдельно папку только Notes, только Git и Git+Notes.
- Через File → Open открыть файл из другой копии. В History и Actions сверить
  именно его Repository/Target. Вернуться обратно во время чтения.
- В Settings → Git проверить Refresh, Limits и Capabilities. В Manual only
  внешний коммит появляется после Refresh; при опросе — после обновления,
  без потери выбора. Для shallow/bare/отсутствующего Git — понятное состояние.

После всех действий чтения: **tgit same browse before**. Для проверки смены
контекста использовать две независимые копии, не менять browse извне до same.

### G1-B. Дерево веток и граф

В Git Branches & Tags раскрыть **Local → All**, локальную ветку,
**Remote → All**, origin/remote-only и **Tags → v-release/v-only**.
All и список веток находятся на одном уровне, между ними разделитель.
Локальное All не включает коммит REMOTE_ONLY, достижимый только с remote,
и TAG_ONLY, достижимый только через v-only.

Сверка во втором терминале:

~~~bash
tgit git browse log --branches --graph --oneline --decorate
tgit git browse log --remotes --graph --oneline --decorate
tgit git browse show --no-patch --format=fuller v-release
tgit git browse cat-file -t v-release
tgit git browse cat-file -t v-base
~~~

Проверить название, автора, короткий hash, теги; topological/date сортировку,
фильтр веток, раскрытие другого графа с автоматическим сворачиванием прежнего,
возврат выбора/прокрутки. Граф сначала занимает левый отступ; дополнительные
дорожки сдвигают текст вправо, не перекрывая иерархию.
Для широкого графа создать отдельную копию с четырьмя расходящимися ветками.
Сравнить вершины веток и сравнение от merge base, включая обратное направление.
Проверить несвязанные истории и отсутствие merge base.

### G1-C. Файл истории, rename и сравнения

В History активировать rename-after.md: должна быть доступна история
rename-before.md. Для src/code.txt переключить **View: Current branch /
All local branches / Latest per branch**, затем **Compare: Diff to current /
Diff to previous**. В Latest общий commit нескольких веток не дублируется,
в Diff to previous берётся реальный предшественник, даже если он скрыт фильтром.

Выбрать две версии A/B, поменять направление, открыть историческую версию.
Она read only, содержит hash/path; Find и Copy работают. Переключить активный
документ во время загрузки: старый ответ не публикуется в новом History.
Root сравнивается с empty tree, merge явно с первым родителем.
Несохранённый BUFFER_ONLY учитывается только при явном сравнении с текущим.

Сверка: **tgit git browse log --follow -- rename-after.md**,
**tgit git browse log feature -- src/code.txt**.

### G1-D. Общий Diff, поиск и копирование

Открыть commit → список файлов; раскрыть два файла, свернуть один.
Повторить **View → Diff layout → Unified / Parallel**, resize, возврат на вкладку.
Enter по строке Diff и действие открытия версии относятся к её файлу.

- Find ищет по раскрытому тексту, названиям и служебным сведениям согласно
  режиму просмотра; Next/Prev, регистр, whole word и regex/strict-параметры
  соответствуют доступным контролам. Закрытие Find возвращает навигацию Diff.
- Выделить мышью/клавиатурой текст, двойным кликом — слово; Ctrl+C и вставка
  в пустой Source дают оригинальный текст без +/−, номеров строк, рамок и графа.
  Проверить каждую сторону Parallel и несколько строк с табами/Unicode.
- Курсор инверсный; длинное выделение акцентное, найденное совпадение яркое.
  Включаемые для Diff номера/подсветка номера/столбец/пара скобок/совпадения
  управляются вложенными параметрами View. Подсветка столбца видна на обеих
  сторонах Parallel; выбранная скобка сохраняет инверсию курсора.
- Пустая сторона, binary, изменение mode, rename, CRLF и отсутствие LF в конце
  не превращаются в выдуманные текстовые строки. Неподдерживаемая запись
  недоступна с объяснением.

### G1-E. Удалённые файлы и локальные версии

В новой копии удалить delete-me.txt с диска. Files показывает красную
зачёркнутую запись. Открытие даёт сохранённую версию Index, иначе HEAD,
только для чтения; внизу стандартное жёлтое уведомление с Restore.
Восстановление возвращает обычный Source, индекс остаётся прежним.
Повторить со staged deletion и внешним созданием файла перед Restore:
чужой появившийся файл не перезаписывается.

**Settings → Documents → Local history (session)** сначала выключен.
Включить, открыть файл, сделать три разных сохранения. В History появляются
отличимые локальные версии, доступные сравнения с предыдущей/текущей/A–B.
Git log/refs не меняются. Ctrl+Z/Ctrl+Y остаются историей редактирования.
После выхода и нового запуска прежние локальные снимки не восстанавливаются.
Повторить для файла вне Git и для Source с парным Markdown Preview.

### G1-F. Палитры и указатель

Для Files, File Search, Notes, Note Search, Git Changes, Branches & Tags,
History создать переполнение; прокрутить колесом и scrollbar, перетащить
ползунок за пределы палитры, отпустить снаружи. Во время drag нажать Esc,
изменить размер, свернуть палитру, сменить документ. Следующий ввод работает,
ошибки pointer capture нет.

В View проверить Single / Equal / Custom, автоматическое сворачивание,
равные высоты, сохранение пользовательских пропорций и восстановление после
перезапуска. Клавиатурный фокус не остаётся у скрытой или disabled-палитры.

## G0. Цели, запись, прогресс и настройки

Покрытие: G2.0.1–G2.0.4.

### G0-A. Зафиксированная цель и первый Stage

~~~bash
tgit new selection
tgit dirty selection
tgit snap selection before
tgit run selection src/code.txt
~~~

Выбрать src/code.txt в Git Changes → F8 → Actions for selection.
Сверить Repository, Target и статус. Stage saved version помещает в индекс
сохранённые строки saved first/second change, не BUFFER_ONLY.
Сверить:

~~~bash
tgit git selection show :src/code.txt
tgit git selection diff -- src/code.txt
tgit git selection diff --cached -- src/code.txt
~~~

Открыть Review, изменить файл/индекс во втором терминале, затем подтвердить
старый план. Получить отказ/требование Review again; внешний результат сохранён.
Повторить со сменой HEAD, ветки с тем же OID, выбранного файла и активной вкладки.
Resize/переход фокуса в меню не перенаправляет действие на другой документ.

### G0-B. Длительная операция, Stop и журнал

В отдельной копии задать контролируемый clean filter:

~~~bash
tgit new operation
mkdir -p "$TUINK_GIT_LAB/control"
cat > "$TUINK_GIT_LAB/control/hold-filter.sh" <<'SH'
#!/bin/sh
if test "$GIT_OPTIONAL_LOCKS" = 1; then
  printf 'MANUAL_FILTER_STARTED\n' >&2
  sleep 60
fi
cat
SH
chmod +x "$TUINK_GIT_LAB/control/hold-filter.sh"
tgit git operation config filter.manual.clean "$TUINK_GIT_LAB/control/hold-filter.sh"
tgit git operation config filter.manual.required true
printf 'src/code.txt filter=manual\n' > "$TUINK_GIT_LAB/operation/.gitattributes"
printf 'slow saved text\n' >> "$TUINK_GIT_LAB/operation/src/code.txt"
tgit snap operation before
tgit run operation src/code.txt
~~~

Запустить Stage saved version. Пока операция выполняется, ввод в Source и
переключение вкладок работают. Открыть **Current operation → Operation details**:
Find/Copy/прокрутка доступны; журнал ограничен, чтение процесса продолжается.
В узком меню выбрать Stop; дождаться установленного итога, при необходимости
Check result. Индекс проверять фактически: до приёма записи он прежний, после
приёма запись может уже существовать; «успешный откат» не придумывается.
Вернуться в Source: BUFFER_ONLY и Undo сохранены.

Повторить с filter, завершающимся exit 7: ошибка и черновик не теряются.
Затем убрать filter из config и убедиться, что новый Stage выполняется.
Для проверки большого вывода замените ожидание циклом printf во временном
скрипте; интерфейс и Stop остаются доступны. При закрытии окна собственный
процесс не продолжает позднюю запись.

### G0-C. Refresh, limits и внешняя блокировка

В Settings → Git проверить все варианты Refresh, Limits, Capabilities.
После внешнего изменения config/ref/status Refresh не очищает Buffer/Undo.
Задать маленький допустимый limit и открыть превышающий его список:
есть явное limited/partial состояние, оно не выдаётся за полный список.

~~~bash
tgit new locked
printf 'owned by manual test\n' > "$TUINK_GIT_LAB/locked/.git/index.lock"
tgit dirty locked
tgit run locked
~~~

Stage/Commit не обходят lock и не удаляют его. После выхода проверить содержимое,
удалить только созданный в этом сценарии index.lock и повторить действие.

## G1W. Stage, группы, Identity, Commit и hooks

Покрытие: G2.1.1–G2.1.6, M1.

### G1W-A. Типы файлов и версии

~~~bash
tgit new prepare
tgit dirty prepare
tgit run prepare
~~~

Проверить untracked, modified, deleted, rename после подготовки, binary и mode.
Enter открывает правильный Diff. Space и Actions выполняют Stage/Unstage именно
выбранного файла; заголовок группы не принимается за файл.

После Stage изменить тот же файл на диске ещё раз: он присутствует и в Staged,
и в Unstaged. Diff staged показывает HEAD → Index, unstaged — Index → Working.
Unstage сохраняет рабочие байты. У нового файла снимается запись индекса,
а не удаляется файл. Для binary/mode отображается соответствующий тип изменения.

### G1W-B. Пакетные действия и Unsaved

Ввести BUFFER_ONLY в два открытых файла, один из них открыть также в Preview.
Git Changes показывает Unsaved отдельно от сохранённых Git-изменений;
сворачивание групп сохраняется. **Prepare changes → Stage all saved changes**
содержит список/сводку, требует Review и не включает буферы молча.

Проверить выбор Save and stage / Saved version / Skip там, где форма предлагает
согласование документов. Для неподдерживаемого файла получить конкретный отказ.
**Unstage all** снимает подготовку без изменения рабочего текста.

Сверить список **tgit git prepare diff --cached --name-status** и состояние
**tgit git prepare status --short** с группами. Частичный отказ batch отражён
пофайлово; невыполненные файлы не объявлены подготовленными.

### G1W-C. Пустой репозиторий и Identity

~~~bash
tgit init identity
printf 'first\n' > "$TUINK_GIT_LAB/identity/first.txt"
tgit run identity
~~~

Отсутствующая Identity объясняется до Commit. В **Settings → Git → Identity**
задать имя/email в Repository scope; проверить .git/config. Затем проверить
Global scope: меняется только settings/identity/home/.gitconfig лаборатории.
Пустые/ошибочные значения и отмена не создают частичную конфигурацию.

После Stage первый Commit создаёт первый HEAD. Unstage до первого Commit
возвращает файл в untracked, не удаляя содержимое.

~~~bash
tgit git identity config --show-origin --get-regexp 'user\.(name|email)'
tgit git identity log -1 --format=fuller
~~~

### G1W-D. Commit, черновик и отказ hook

Подготовить только src/code.txt; оставить второй файл unstaged и BUFFER_ONLY
в Source. В Commit проверить Summary, многострочное Description, автора,
подпись и будущий список файлов. Закрыть форму и открыть снова: черновик
сохранился. Отмена не меняет HEAD.

Создать Commit; новый OID, родитель, сообщение и состав совпадают с Review:

~~~bash
tgit git prepare show --stat --format=fuller HEAD
tgit git prepare diff HEAD^ HEAD --name-status
tgit git prepare status --short
~~~

В новой копии создать hooks/имя-копии/commit-msg, выводящий MANUAL_HOOK_REFUSAL
и exit 1. Commit должен показать отказ и сохранить сообщение/индекс/буфер.
Заменить hook на exit 0 и повторить. Проверить Commit без staged и с externally
изменившимся HEAD: нет ложного успеха.

**M1:** два отдельных сохранённых изменения → Stage только первого → Commit →
второе не попало в HEAD → Stage/Unstage второго не изменил рабочий текст.

## G2. Ветки, tracking, Switch и локальные теги

Покрытие: G2.2.1–G2.2.4.

~~~bash
tgit new refs
tgit run refs
~~~

### G2-A. Локальные ветки

В Branches & Tags выбрать commit, открыть **Branch and tag actions → New branch**.
Создать manual-topic от показанного OID. От выбранной локальной ветки проверить
Rename branch и Delete local branch. OID другой ветки не меняется.
Неверное имя, дубликат, ветка, занятая worktree, и неподходящее удаление текущей
ветки дают понятный отказ. Команды для конкретной ref показывают именно её.

Сверка: **tgit git refs for-each-ref --format='%(refname) %(objectname)' refs/heads**.

### G2-B. Tracking

Выбрать origin/remote-only → New tracking branch. Проверить имя, стартовый OID
и upstream. Для локальной ветки Set upstream / Clear upstream меняют только
выбранную связь; отображаемые ahead/behind соответствуют:

~~~bash
tgit git refs branch -vv
tgit git refs rev-list --left-right --count HEAD...@{upstream}
~~~

Отмена и удалённый извне remote не создают неверный upstream.

### G2-C. Switch и документы

Открыть src/code.txt, rename-after.md, Markdown Preview и Notes; сохранить
часть документов, в другом оставить BUFFER_ONLY. Переключить main → feature:
сначала отменить согласование, затем явно выбрать сохранение/сохранённую версию
или другое предложенное действие. Нельзя молча затереть dirty-текст.

После Switch чистые Source/Preview и Notes соответствуют выбранной ветке.
Поведение отсутствующего в новой ветке файла явно объясняется.
Повторить с внешней заменой файла/симлинком и со сменой refs между Review/Apply:
до записи повторно проверяется именно показанное состояние.

Сверка: **tgit git refs symbolic-ref --short HEAD**, **tgit git refs status --short**;
после возврата проверить Undo в удержанном dirty-документе.

### G2-D. Теги

От commit создать Lightweight и Annotated tag. Проверить аннотацию, данные,
положение тега в графе и отдельное Delete local tag. Сверить cat-file -t:
lightweight указывает на commit, annotated является tag object.
Дубликат/неверное имя/перемещение target после Review не меняют прежний тег.
Удаление локального тега не удаляет его серверную копию.
Подписанные теги отдельно проверяются в G11-C.

## G3. Блоки, строки и восстановление содержимого

Покрытие: G2.3.1–G2.3.5.

~~~bash
tgit new fragments
tgit dirty fragments
tgit run fragments src/code.txt
~~~

### G3-A. Точный Diff и Stage/Unstage блоков

В сохранённом Diff src/code.txt два раздельных блока. Выбрать первый →
**Actions for selection / Prepare changes → Stage current hunk** → Review →
отмена → повторить и подтвердить. В индексе только первый блок, на диске оба.
После Stage второго Unstage current hunk снимает только выбранный блок.

~~~bash
tgit git fragments show :src/code.txt
tgit git fragments diff --cached -- src/code.txt
tgit git fragments diff -- src/code.txt
~~~

Внешне изменить индекс/диск после открытия Diff: старый hunk отклоняется.
Root, CRLF, BOM, отсутствие LF, mode и binary не теряют исходные байты.
При filters/textconv/неподдерживаемой кодировке/ограниченном Diff команда
записи недоступна с объяснением, просмотр остаётся доступен.

### G3-B. Stage/Unstage selected lines

Выделить часть добавления, удаления и замены в Unified, затем на каждой стороне
Parallel. Подготовить только выбранные строки; создать Commit и сверить его
patch. Остальные изменения остаются в working tree.
Выбор через границу двух файлов, служебных строк, пустой стороны или stale Diff
не применяется как другой диапазон. Двойной клик/Copy остаются текстовыми.

### G3-C. Use version против Restore

Открыть Git-версию и **File → History version actions / Actions → Use version
in editor**. Меняется Source одним Undo-действием; диск/индекс прежние до Save.
Повторить для локального снимка и frozen Preview.

**Restore working file** из Index, HEAD и выбранного commit меняет явно
указанный диск, сохраняя индекс. Сначала Cancel; затем подтвердить правильную
версию. Внешняя замена файла между Review/Apply блокирует старую запись.
Восстановление удалённого пути использует обычный deleted-file workflow.

### G3-D. Restore hunk / selected changes

Подготовить один блок, оставить два соседних изменения working tree.
Восстановить только выбранный блок или строки. Остальные working-изменения
и подготовленная версия остаются. Для dirty Source сначала показывается
выбор источника/согласование; отмена сохраняет Buffer/Undo.
Поменять координаты/текст после Review: неверный диапазон не записывается.

## G4. Детали, сравнение, Amend, Fixup, Blame и фильтры

Покрытие: G2.4.1–G2.4.6, M2.

### G4-A. Детали и произвольные деревья

На browse открыть Commit details / Version details для root, merge,
annotated tag и длинного сообщения. Проверить автора/коммитера/даты,
родителей, refs, hash/path и подпись. Find доходит до конца длинного текста,
Copy не меняет данные. Локальная версия явно отличается от Git commit.

**Inspect history → Compare trees**: v-base → main, main → v-base,
feature → main. Проверить add/delete/rename, root→empty и указание first parent
для merge. Buffer не становится неявной стороной такого сравнения.
Shallow/missing object/несвязанные ветки имеют явный результат.

### G4-B. Amend и Fixup

~~~bash
tgit new amend
tgit dirty amend
tgit run amend
~~~

Сделать обычный Commit выбранного файла, подготовить другой файл.
**Amend HEAD → Message only** меняет OID/сообщение, сохраняя tree HEAD,
родителей и посторонний индекс. **Message and staged changes** включает
только показанный индекс. Проверить Cancel, пустой индекс, hook failure,
внешнее перемещение HEAD.

Выбрать более ранний commit и **Create fixup commit**. Проверить целевой OID,
сообщение fixup! и точный состав. Пустой индекс и изменившийся target дают отказ.
Само создание Fixup не выполняет autosquash.

### G4-C. Blame и фильтры

**Inspect history → Blame column**, затем Show line commit и Open previous revision.
Сверить **tgit git browse blame -- src/code.txt**. Несохранённые вставки
помечены uncommitted, не приписаны чужому автору; Copy не добавляет метаданные.
При смене файла/ветки поздний Blame не переносится на другой Source.

**History filters**: subject/hash, автор, даты и path по отдельности и вместе.
Проверить пустой результат, summary, Clear history filters, порции/лимит,
View Current/All local/Latest per branch, сохранность локальных снимков.
Смена запроса во время загрузки не публикует прежние результаты.

**M2:** Switch → Stage части строк → Commit → Amend, удерживая несколько
Source/Preview и Notes. Сверить tree, родителей, индекс, диск и Buffer/Undo.

## G5. Remotes, Fetch, Push, Pull, Clone и авторизация

Покрытие: G2.5.1–G2.5.9, M3.

### G5-A. Remotes и Fetch

~~~bash
tgit new network-a
tgit peer network-a network-b
printf 'peer change\n' > "$TUINK_GIT_LAB/network-b/peer.txt"
tgit git network-b add peer.txt
tgit git network-b commit -m PEER_CHANGE
tgit git network-b push origin main
tgit snap network-a before-fetch
tgit run network-a
~~~

**Git → Remote → Remotes**: Add remote, Edit selected remote, Remove local remote.
Проверить разные fetch/push URL, имя, scope, Cancel, дубликат и неверный адрес.
Удаляется локальная настройка, а не серверный репозиторий.
Сверить **tgit git network-a remote -v** и **config --local --get-regexp remote**.

В Fetch выбрать origin; сверить новый origin/main с серверным main.
HEAD, индекс, диск и BUFFER_ONLY не меняются; same целиком здесь не применим,
потому что remote-tracking refs должны измениться. Проверить Fetch all с одним
рабочим и одним недоступным remote: частичный успех явно показан.
Внешняя смена remote config после Review не перенаправляет старый запрос.

~~~bash
tgit git network-a rev-parse HEAD origin/main
tgit bare network-a rev-parse refs/heads/main
tgit git network-a rev-list --left-right --count main...origin/main
~~~

### G5-B. Push и серверные ветки/теги

После синхронизации main сделать локальный Commit и оставить отдельный staged,
unstaged и BUFFER_ONLY. **Push** показывает remote, source/target refspec,
коммиты и Set upstream. Cancel не меняет сервер; Apply передаёт только commits.
Сверить сервер через tgit bare; staged/unstaged/буфер в коммит не попали.

Создать локальные ветку и тег; отправить ветку/выбранные теги через Push/Push tags.
**Delete remote branch / Delete remote tag** удаляют только указанные серверные
refs. Одноимённые локальные ветки/теги сохраняются.

Для non-fast-forward сначала отправить новый Commit из network-b, затем
попробовать обычный Push расходящейся network-a. Отказ не вызывает implicit force.
Для server refusal создать исполняемый pre-receive с exit 1 в
remotes/network-a.git/hooks; после отказа убрать только этот тестовый hook.
Сообщение и фактический серверный OID доступны, форма/черновик не потеряны.

### G5-C. Pull и полный сетевой цикл

Создать новые network-ff-a и peer network-ff-b. Сохранить чистый Source,
Markdown Preview и открытый note; из b отправить обновления этих файлов.
В a выбрать **Pull (Fast-forward only)**. HEAD, index/disk, чистые Source/Preview
и Notes соответствуют новому commit. Dirty-документ проходит явное согласование.

При расхождении веток FF-only отказывает, не выбирая Merge/Rebase автоматически.
В независимых копиях проверить **Pull (Merge)** и **Pull (Rebase)**:
правильные родители/линейная история, конфликтный workflow, Continue/Abort.
Действия над индексом и документами соответствуют выбранной стратегии.

**M3:** File → Clone → Stage/Commit → Push → Fetch/Pull во втором клоне,
upstream и tags; затем повторить без мыши, с ошибкой авторизации и Stop.

### G5-D. HTTPS/SSH стенд, credentials и секреты

Этот подпроход использует существующий локальный сервер проекта. Во втором
терминале, с теми же переменными LAB/SOURCE:

~~~bash
python3 -c 'import paramiko'
python3 -u "$TUINK_SOURCE/verification/ui/git_network_fixture.py" \
  --root "$TUINK_GIT_LAB/auth-server" --ssh \
  | tee "$TUINK_GIT_LAB/auth-info.json"
~~~

Сервер слушает только loopback, использует отдельный bare repository,
самоподписанный сертификат и тестовую учётную запись:
**fixture-user / fixture-network-password-25**. Это фиктивные данные стенда.
Остановка сервера — Ctrl+C в его терминале.
Без paramiko можно запустить HTTPS без --ssh; SSH-строки матрицы тогда BLOCKED.

В первом терминале:

~~~bash
tgit new auth
TUINK_HTTPS_URL="$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["https"])' "$TUINK_GIT_LAB/auth-info.json")"
tgit git auth remote set-url origin "$TUINK_HTTPS_URL"
tgit run auth
~~~

1. Fetch без доверенного CA должен дать ошибку сертификата, не отключая TLS.
2. После выхода задать только этому репозиторию CA и пустой credential helper:

~~~bash
tgit git auth config http.sslCAInfo "$TUINK_GIT_LAB/auth-server/server-cert.pem"
tgit git auth config credential.helper ""
tgit run auth
~~~

3. Fetch/Push запрашивают поддерживаемые credentials в TUI; пароль скрыт.
   Проверить правильные/неправильные данные, Cancel, повторный запрос, закрытие
   окна и возврат фокуса. Пароля нет в Operation details, статусе и сохранённых
   настройках TUInk. Не записывать настоящий пароль в протокол.
4. Локальный credential helper с этими фиктивными данными работает без
   дополнительного скрытого терминального запроса. Неверный helper/отказ —
   явная ошибка. Дополнительный remote с фиктивным паролем в URL отображается
   с маскированием секретной части, в том числе в журнале.
5. Сверять сервер непосредственно:

~~~bash
git --git-dir="$TUINK_GIT_LAB/auth-server/server.git" show-ref
~~~

Для SSH взять URL из поля ssh и known_hosts из auth-info.json:

~~~bash
TUINK_SSH_URL="$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["ssh"])' "$TUINK_GIT_LAB/auth-info.json")"
tgit git auth remote add ssh-test "$TUINK_SSH_URL"
tgit git auth config core.sshCommand "ssh -F /dev/null -o UserKnownHostsFile=$TUINK_GIT_LAB/auth-server/known_hosts -o StrictHostKeyChecking=yes -o PreferredAuthentications=password -o IdentitiesOnly=yes -o IdentityFile=none"
~~~

Проверить пароль; затем отдельный empty known_hosts с StrictHostKeyChecking=ask:
отказ/отмена не принимают host key, согласие относится к показанному fingerprint.
Рабочий known_hosts пользователя не изменяется.

Для ключа:

~~~bash
ssh-keygen -q -t ed25519 -N "" -f "$TUINK_GIT_LAB/auth-server/client"
tgit git auth config core.sshCommand "ssh -F /dev/null -o UserKnownHostsFile=$TUINK_GIT_LAB/auth-server/known_hosts -o StrictHostKeyChecking=yes -o IdentitiesOnly=yes -i $TUINK_GIT_LAB/auth-server/client"
~~~

Сервер сверяет auth-server/client.pub. Повторить с ключом с тестовой passphrase
в другом файле, скопировав его .pub в client.pub; passphrase вводится скрыто.
Отдельно запустить временный ssh-agent с дочерней оболочкой, добавить только
тестовый ключ и повторить без явного IdentityFile. После выхода из оболочки
не завершать чужой основной agent. Проверить поддерживаемый внешний provider
и восстановление TUI/tty после возврата; неподдерживаемый запрос не зависает.

### G5-E. Обрыв и Stop сети

В терминале стенда остановить сервер во время операции. UI показывает ошибку/
неизвестный итог, не объявляет отправку успешной без проверки.
При возможном принятии Push сначала проверить серверный OID, затем повторять.

Для воспроизводимого ожидания TLS запустить отдельный локальный endpoint:

~~~bash
python3 -u - <<'PY'
import socket, time
with socket.socket() as server:
    server.bind(("127.0.0.1", 0)); server.listen(1)
    print("https://127.0.0.1:%s/server.git" % server.getsockname()[1], flush=True)
    client, _ = server.accept()
    with client: time.sleep(60)
PY
~~~

Добавить напечатанный адрес как отдельный remote stalled; запустить Fetch
и выбрать Current operation → Stop, не дожидаясь timeout. Терминал не зависает,
данные Source сохранены. Повторить Stop при Clone в новую тестовую цель.
Если timeout успел раньше — повторить со свежим endpoint и записать фактический
результат, не считать это проверкой Stop. После теста завершить endpoint.

### G5-F. Init/Clone вне Git

В **tgit run outside** проверить **File → Create repository** и
**Clone repository** в новые каталоги LAB. После успеха открывается обычная
папка с применимыми палитрами, прежний Source/Undo не теряется.
Непустая цель с контрольным файлом, неверный URL и недоступная папка не
перезаписываются. Cancel/Stop Clone показывают возможную частичную цель,
а не готовый checkout. Частичную цель не использовать для нового независимого теста.

## G6. Merge, конфликты и Result

Покрытие: G2.6.1–G2.6.5.

~~~bash
tgit new merge
tgit run merge
~~~

### G6-A. Начало, чтение и отмена

**Merge & conflicts → Merge**: source conflict-side, проверить режим и refs,
отменить, затем выполнить. Ожидается настоящий конфликт conflict.txt.
Current operation показывает MERGE, unresolved paths, доступные действия.
Повторное открытие TUInk распознаёт уже начатую операцию.

~~~bash
tgit git merge status --short
tgit git merge ls-files -u
tgit git merge rev-parse MERGE_HEAD
~~~

### G6-B. Входы и редактируемый Result

Через Conflicts открыть conflict.txt. Base/current/incoming закреплены за
объектами Git и read only. **Open Base / Current / Incoming** дают именно эти
версии. В Result проверить Auto / Side by side / Stacked, resize,
навигацию блоков, Use current / Use incoming / Use both.
Use both сохраняет заявленный порядок current затем incoming.
Ручной текст, Undo/Redo, Find/Copy и Save работают как в обычном редакторе.

Mark saved Result resolved недоступно до сохранения; сохранение не равно Stage.
После явного Mark resolved в индексе stage 0 и больше нет stages 1/2/3.
Внешняя замена conflict inputs или файла делает старый Result неактуальным:
Refresh conflict/новый Review, без молчаливого перезаписывания.

### G6-C. Файловые решения и Commit merge

В независимых копиях проверить modify/delete, add/add, binary, rename и
неподдерживаемый тип: Use current file and stage, Use incoming file and stage,
Delete file and stage. Невозможная текстовая сборка не подменяется пустым файлом.

После устранения всех конфликтов **Current operation → Commit merge**.
Сверить ровно двух родителей и сохранённый Result. Проверить ещё:
fast-forward, no-ff, already up to date, Cancel, Abort и восстановление после
перезапуска на незавершённом Merge. При dirty-документе согласование явно.

~~~bash
tgit git merge show -s --format='%H %P %s' HEAD
tgit git merge ls-files -u
tgit git merge status --short
~~~

## G7. Stash

Покрытие: G2.7.1–G2.7.5, M4. Для каждого действия использовать новую копию
или заново явно подготовить исходный stash.

~~~bash
tgit new stash
printf 'index version\n' > "$TUINK_GIT_LAB/stash/conflict.txt"
tgit git stash add conflict.txt
printf 'working version\n' > "$TUINK_GIT_LAB/stash/conflict.txt"
printf 'untracked\n' > "$TUINK_GIT_LAB/stash/extra.txt"
tgit run stash
~~~

1. **Stash → Create**: сообщение, режим untracked, Review/Cancel/Apply.
   BUFFER_ONLY не сохраняется без явного выбора. Проверить tracked-only
   и include untracked; ignored-файл не исчезает самопроизвольно.
2. **Stashes → Enter / View selected**: отдельные saved Index/Working/untracked,
   общий раскрываемый Diff, Unified/Parallel, Find/Copy, read only.
3. **Apply** без Restore index возвращает рабочие изменения; с Restore index —
   именно разные index/working versions. Сам stash остаётся.
4. **Apply and drop** удаляет выбранный stash только после установленного
   успешного применения. Конфликт или отказ не теряет stash.
5. **Drop**: Cancel сохраняет OID; подтверждение удаляет только выбранную запись.
   Внешняя перестановка stash list после Review не удаляет соседнюю.
6. **Create branch from stash**: ветка начинается от stash base, индекс и диск
   восстановлены, исходная ветка не переписана. Дубликат имени — отказ.

Сверка (пока stash существует):

~~~bash
tgit git stash stash list
tgit git stash rev-parse stash@{0}
tgit git stash show stash@{0}^2:conflict.txt
tgit git stash show stash@{0}:conflict.txt
~~~

Команды stash list после удаления выполнять после окончания операции:
во время изменения reflog Git сам может вернуть переходную ошибку.

**M4:** начать Merge-конфликт → разрешить Result → Save/Mark resolved → Commit merge.
Затем изменить тот же файл и Create stash; создать другой Commit с изменением
этой строки и Apply stash: получить конфликт применения, разрешить общим Result
и создать обычный Commit. Stash при конфликте сохраняется. Другой активный
sequencer блокирует несовместимую операцию до записи. Проверить Abort там, где
он поддерживается, сохранность stash и Source/Undo.

## G8. Cherry-pick, Revert и Rebase

Покрытие: G2.8.1–G2.8.5.

### G8-A. Cherry-pick / Revert

~~~bash
tgit new replay
tgit run replay
~~~

**Replay history → Cherry-pick**: выбрать коммит ONTO из ветки onto.
Проверить source OID, файлы, полный message, Cancel, затем Start.
Новый commit содержит onto.txt; его родитель — прежний HEAD replay.
**Revert** этого commit создаёт новый обратный commit, не удаляя историю.
Сверить родителей, сообщения и patch. Отказ hook и устаревший source/HEAD
сохраняют данные и редактируемый план.

Для merge source проверить явный mainline/поддерживаемый режим;
неподдерживаемый выбор отклоняется до записи.

### G8-B. Обычный Rebase

~~~bash
tgit new rebase
tgit git rebase switch series
tgit run rebase
~~~

**Replay history → Rebase**: Upstream v-base, Onto onto. Сверить пять commits
и их порядок, отказаться, затем выполнить. Новые commits имеют новые OID,
но прежний итоговый tree; base теперь onto. main и исходный remote не переписаны.
Перемещение onto после Review требует нового Review.

~~~bash
tgit git rebase log --graph --oneline --decorate --all
tgit git rebase rev-parse series~5 onto
tgit git rebase diff origin/series series
~~~

Последний Diff не обязан быть пустым: onto.txt добавлен новым основанием.
Содержимое пяти перенесённых файлов должно сохраниться.
Вариант с merge-структурой отдельно проходит G11-D.

### G8-C. Интерактивный план и autosquash

В новой копии на series открыть **Interactive rebase**, upstream v-base,
onto onto. Переставить TWO первым; для ONE выбрать Reword; SQUASH — Squash,
FIX — Fixup, DROP — Drop. Ввести итоговое сообщение.
Прокрутить execution list до конца, изменить размер до 38×12 и вернуть:
порядок и действия сохранены. До Start Git не меняется.

После Start два новых commits: TWO, затем объединённый ONE/SQUASH/FIX;
drop.txt отсутствует, one.txt/squash.txt/fix.txt/two.txt существуют.
Сверить родителей, сообщения, авторов и дерево. Отдельно создать настоящий
fixup!-commit через G4-B и применить autosquash; он связывается с правильной
целью, не с произвольным похожим сообщением.

### G8-D. Конфликт и продолжение после перезапуска

Для каждого варианта создать отдельную копию:

| Вариант | Подготовка и действие |
|---|---|
| Cherry-pick | На main перенести INCOMING из conflict-side |
| Rebase | Переключить conflict-side; upstream v-base, onto main |
| Revert | На main изменить conflict.txt ещё раз и создать Commit; Revert commit CURRENT |

Ожидается конфликт. Выйти из TUInk штатно, учитывая запрос сохранения Result;
запустить повторно. **Current operation** распознаёт правильный sequencer.
Открыть общий Result, сохранить, Mark resolved, Continue. В другой копии
проверить Skip, в третьей Abort. Доступность зависит от фактической операции:
отсутствующее действие серое/disabled, не фокусируется.

Continue не дублирует уже выполненные commits. Skip пропускает текущий шаг;
Abort возвращает исходную ветку/HEAD и согласованный набор документов.
Stop процесса не выдаётся за Abort sequencer. После Stop сначала установить
состояние через Inspect/Check result, затем явно продолжать или прерывать.

## G9. Reflog, Reset и Push с lease

Покрытие: G2.9.1–G2.9.3, M5.

### G9-A. Reflog и восстановление

После Rebase/Amend/Switch открыть **Recover history → Reflog**.
Проверить выбранную ref, timestamp, старый/новый OID и сообщение.
Enter/details и Compare открывают закреплённые объекты, не меняя HEAD.

От старой записи создать recovery-ветку. Её OID точно равен записи;
текущая ветка, index/disk и Source не меняются. Дубликат имени и недоступный
объект — явный отказ. Перемещение/очистка reflog между выбором и Apply
не восстанавливают другую запись.

Сверка: **tgit git rebase reflog --date=iso**, **tgit git rebase show-ref**.

### G9-B. Три Reset

Создать reset-soft, reset-mixed, reset-hard через tgit new и tgit dirty.
Для каждого записать прежние HEAD/индекс/диск и выбрать
**Recover history → Reset HEAD**, target v-base:

| Режим | Ожидаемое изменение |
|---|---|
| Soft | Только HEAD/ветка; индекс и рабочие байты прежние |
| Mixed | HEAD и индекс из target; рабочие байты прежние |
| Hard | HEAD, индекс и tracked working tree из target; dirty-документы согласуются явно |

Сначала Cancel. В Review видны цель и затрагиваемые пути.
Отдельный непересекающийся untracked/ignored файл сохраняется.
В reset-obstruction создать untracked rename-before.md, который нужен target:
не перезаписывать его молча. То же проверить для внешнего файла/симлинка,
появившегося после Review. Другой активный sequencer блокирует Reset.

Сверка: rev-parse HEAD, ls-files --stage, diff --cached, diff,
содержимое и mode затронутых файлов. Сравнивать с таблицей режима,
а не ждать полного same после намеренной записи.

### G9-C. Точный lease

~~~bash
tgit new lease-a
tgit peer lease-a lease-b
tgit run lease-a
~~~

В a сделать Amend HEAD, затем **Remote → Push with lease**.
Review показывает remote, source ref/OID, server ref и ожидаемый server OID.
Cancel сохраняет сервер. При неизменном сервере Apply устанавливает именно
новый OID; staged/working/BUFFER_ONLY не отправляются.

Повторить в новой паре. После Review отправить новый Commit из b.
В a выполнить Fetch в фоне/внешнем терминале, затем подтвердить старый lease:
серверный commit b не теряется. Обновление remote-tracking не заменяет
ожидаемый OID плана. Новый Review требуется явно.
Отказ hook, отказ авторизации и потеря ответа проверяются отдельно;
при неизвестном исходе сначала сверить server ref.

**M5:** интерактивный Rebase → восстановление старой ветки через Reflog →
успешный lease → серверная гонка → безопасный отказ старого lease.

## G10. Worktrees, патчи, ignore и ручной Bisect

Покрытие: G2.10.1–G2.10.6, M6.

### G10-A. Worktrees

~~~bash
tgit new worktrees
tgit run worktrees
~~~

**Worktrees → Create**: новая ветка wt-manual, путь LAB/wt-manual.
List / Open показывает path/branch/HEAD/lock/prunable; Enter открывает обычные
Files. Вернуться к исходной папке, убедиться в сохранности её Source/Undo.
Занятую в другом worktree ветку нельзя переиспользовать как свободную.

Последовательно проверить Lock с reason → отказ Move/Remove → Unlock → Move
в LAB/wt-moved → внешний перенос папки в LAB/wt-repaired → Repair.
Каждое действие имеет Review/Cancel и точную цель.
Открытый в Files worktree сначала требует сменить папку.

Положить тестовый index.lock в административный каталог связанного worktree:
изменение/удаление отклоняется, lock сохраняется. Удалить только свой lock.
После Remove чистой linked-папки её ветка остаётся. Для отдельной мёртвой записи
проверить Prune preview: Cancel ничего не удаляет, Apply убирает только
показанные административные записи.

~~~bash
tgit git worktrees worktree list --porcelain
tgit git worktrees -C "$TUINK_GIT_LAB/wt-repaired" rev-parse --absolute-git-dir
tgit git worktrees rev-parse wt-manual main
~~~

Последние две команды выполнять пока соответствующие папка/ветка существуют.
Main/index/disk исходного worktree при обслуживании другого не меняются.

### G10-B. Экспорт/импорт точного patch

~~~bash
tgit new patch
tgit dirty patch
tgit git patch diff --binary --full-index --no-ext-diff --no-textconv --no-color \
  -- src/code.txt > "$TUINK_GIT_LAB/expected.patch"
tgit run patch
~~~

**Patches → Export patch**: выбрать соответствующие сохранённые path/scope,
файл LAB/out.patch; сравнить байты с независимым Git export для того же scope.
Существующий файл не заменяется без согласованного явного действия.

В трёх новых копиях без этих изменений **Import patch** expected.patch:
Review → Preview Diff → раскрытие файла → Apply.

| Target | Индекс | Рабочий файл |
|---|---|---|
| Working tree | Прежний | Из patch |
| Index | Из patch | Прежний |
| Both | Из patch | Из patch |

Выбранный scope виден и в подтверждении после Preview Diff.
Поменять patch-файл после Review, target context или HEAD: старое применение
отклоняется. Проверить неверный patch, конфликт контекста, binary/mode,
неподдерживаемый путь и выход за корень. Не должно быть частичной записи
в другой файл или молчаливого изменения Buffer.

### G10-C. Commit mailboxes

~~~bash
tgit new mail-source
tgit git mail-source format-patch --stdout v-base..series > "$TUINK_GIT_LAB/series.mbox"
tgit new mail-target
tgit run mail-target
~~~

Проверить **Patches → Export commits** с тем же диапазоном, затем
**Apply commit series** series.mbox. Review показывает порядок, авторов,
сообщения и объём. После применения пять отдельных commits с правильными
содержимым/авторством, без смешивания со staged/BUFFER_ONLY.

Для конфликта экспортировать v-base..conflict-side и применить на main новой
копии. Проверить Result, Continue/Skip/Abort, перезапуск в незавершённом am,
отказ hook и изменившийся mailbox после Review.
Исходный mailbox не перезаписывается; операция не считается завершённой,
пока native sequencer ещё активен.

### G10-D. Ignore

Выбрать untracked путь → **Add to .gitignore**. Путь/шаблон экранируются
корректно, открывается обычный Source .gitignore с Undo/Redo.
До явного Save нет скрытой записи/Stage; после Save индекс прежний.
Проверить пробелы, скобки, *, ?, #, !, каталог и существующий .gitignore.
Сверить **git check-ignore -v -- выбранный-путь** в этой копии.
Уже tracked файл не исчезает из индекса как результат ignore.

### G10-E. Ручной Bisect

~~~bash
tgit new bisect
tgit id bisect_good
tgit id bisect_bad
tgit id bisect_first_bad
tgit run bisect src/code.txt
~~~

**Bisect → Start**: Good = напечатанный bisect_good, Bad = bisect_bad.
До подтверждения тесты не исполняются. Для каждого checkout посмотреть flag.txt:
0 → Good, 1 → Bad. Итоговый первый bad равен bisect_first_bad.
Status показывает термины, текущий commit, ход и log.
**Reset** явно возвращает исходную main/HEAD; завершение поиска само не Reset.

В отдельной копии проверить Skip и возможный неоднозначный результат,
неверные good/bad, dirty/ignored obstruction, другой sequencer,
перезапуск TUInk в середине сеанса и отмену Reset.
Нельзя объявлять единственный первый bad, если пропущенные commits
не позволяют это доказать.

**M6:** у каждого локального инструмента пройти положительный сценарий,
Cancel и хотя бы один отказ с сохранением исходных данных.

## G11. Расширенные возможности

Покрытие: G2.11.1–G2.11.6, M7.

### G11-A. Submodules

~~~bash
tgit new sub-child
tgit new sub-parent
tgit git sub-parent config protocol.file.allow always
tgit git sub-parent submodule add "$TUINK_GIT_LAB/remotes/sub-child.git" modules/child
tgit git sub-parent add .gitmodules modules/child
tgit git sub-parent commit -m ADD_SUBMODULE
printf 'child second version\n' > "$TUINK_GIT_LAB/sub-child/child.txt"
tgit git sub-child add child.txt
tgit git sub-child commit -m CHILD_SECOND
tgit git sub-child push origin main
tgit git sub-parent -C modules/child fetch origin
TUINK_CHILD_TARGET="$(tgit git sub-child rev-parse HEAD)"
tgit git sub-parent update-index --cacheinfo "160000,$TUINK_CHILD_TARGET,modules/child"
tgit run sub-parent
~~~

**Submodules → List / Open** показывает разные current/target OID.
Update должен использовать **подготовленный gitlink родителя**, а не
самопроизвольно checkout последней remote-ветки.

1. Изменить файл ребёнка, нажать Update/Review: dirty child отклоняется,
   его изменения сохранены. Восстановить только созданную тестовую правку.
2. Update → Review/Cancel → повторный Review/Apply. Child HEAD теперь TARGET,
   индекс и HEAD родителя не меняются; родительский Commit не создаётся.
3. Enter/Open selected folder открывает обычные Files ребёнка.
   Исходный Source родителя, BUFFER_ONLY и Undo удержаны.
4. В отдельной копии после чистого deinit проверить Initialize и Update.
   Initialize регистрирует URL; загрузка/checkout — отдельное Update.
5. Конфликтный gitlink, изменившаяся .gitmodules/target, недоступный child remote
   и Stop не объявляются успехом. Existing data/dirty child не стираются.
   Вложенное обновление, требующее отдельного решения, явно отклоняется.

Сверять родительский **ls-files --stage -- modules/child** и дочерний
**-C modules/child rev-parse HEAD** отдельно.
Разрешение protocol.file.allow здесь локально и относится только к стенду.

### G11-B. Git LFS

~~~bash
git lfs version
tgit new lfs-a
tgit git lfs-a lfs install --local
tgit git lfs-a lfs track "*.lfs"
mkdir -p "$TUINK_GIT_LAB/lfs-a/assets"
python3 - "$TUINK_GIT_LAB/lfs-a/assets/sample.lfs" <<'PY'
from pathlib import Path
import sys
Path(sys.argv[1]).write_bytes(b"manual LFS payload\n" * 8192)
PY
tgit git lfs-a add .gitattributes assets/sample.lfs
tgit git lfs-a commit -m LFS_CONTENT
tgit git lfs-a push origin main
tgit peer lfs-a lfs-b
tgit git lfs-b lfs install --local
tgit run lfs-b
~~~

Новая lfs-b до установки filter клонирована с pointer; собственного объекта
ещё нет. **Git LFS → Status** различает pointer/content и object missing/available,
а не выводит только SHA. Если конкретная установка всё же автоматически
получила объект, создать новую копию с отключённым smudge в изолированном
окружении; не удалять объекты рабочего проекта.

**Fetch** получает объект, оставляя pointer рабочим файлом; **Pull** явно
гидратирует его. Сверить payload и неизменённый pointer в индексе:

~~~bash
tgit git lfs-b show :assets/sample.lfs
tgit git lfs-b lfs ls-files --long
python3 - "$TUINK_GIT_LAB/lfs-b/assets/sample.lfs" <<'PY'
from pathlib import Path
import sys
assert Path(sys.argv[1]).read_bytes() == b"manual LFS payload\n" * 8192
PY
~~~

**Track / Untrack** pattern *.dat меняет только правило .gitattributes,
не мигрирует прошлые commits и не подготавливает всё автоматически.
Cancel и внешний config/.gitattributes update после Review сохраняют данные.
Изменённый full-content файл не перезаписывается Pull молча.

Отдельно проверить: отсутствующее расширение, отсутствующий объект,
недоступный remote, отказ авторизации, Stop. HTTPS-стенд G5 с неверными
credentials подходит для отказа 401, но не является полноценным LFS API.
Положительный перенос здесь проверяется через настоящий локальный LFS store.
Большой объект больше 64 МиБ проверять отдельным файлом: статус/передача
работают без открытия целого payload в текстовом буфере.

### G11-C. Подписи, наследование и trust

~~~bash
tgit new signing
mkdir -p "$TUINK_GIT_LAB/keys"
ssh-keygen -q -t ed25519 -N "" -f "$TUINK_GIT_LAB/keys/signing"
printf 'manual@example.invalid %s\n' "$(cat "$TUINK_GIT_LAB/keys/signing.pub")" \
  > "$TUINK_GIT_LAB/keys/allowed"
tgit git signing config gpg.ssh.allowedSignersFile "$TUINK_GIT_LAB/keys/allowed"
tgit run signing
~~~

**Settings → Git → Signing**: format SSH, key identifier/path —
LAB/keys/signing, Commit Sign, Tag Sign/Inherit Git.
Сверить Review и атомарность local config, затем Cancel/Apply.
Inherit Git удаляет соответствующее локальное переопределение,
а не переписывает пользовательскую глобальную настройку.

Подготовить новый файл и Commit с сообщением MANUAL_SIGNED.
Сначала выбрать Inherit Git, затем в отдельном действии Sign / Unsigned:
одноразовый выбор не меняет defaults. Создать подписанный Annotated tag;
для Lightweight параметр подписи недоступен.

**Inspect history → Verify signature** для выбранного commit/tag:

| Состояние | Подготовка и ожидаемый результат |
|---|---|
| Unsigned | Выбрать v-base; нет заявления об успешной подписи |
| Valid | Подписанный commit/tag, правильный allowed principal/key |
| Unverified | Правильная подпись, но отсутствует подходящий principal/trust |
| Invalid | Подпись оставлена, подписанное содержимое изменено |

Signer, fingerprint и native trust показаны отдельно. Сверять:

~~~bash
tgit git signing verify-commit HEAD
ssh-keygen -lf "$TUINK_GIT_LAB/keys/signing.pub"
tgit git signing config --local --get-regexp 'gpg|signingkey'
~~~

Для Invalid можно создать отдельный commit object с сохранённым header подписи:

~~~bash
python3 - "$TUINK_GIT_LAB" <<'PY'
from pathlib import Path
import subprocess, sys
lab = Path(sys.argv[1])
def g(*args, data=None):
    return subprocess.check_output(
        ["python3", str(lab / "lab.py"), "git", "signing", *args], input=data)
raw = g("cat-file", "commit", "HEAD")
assert b"gpgsig " in raw, "HEAD must be the signed commit"
tampered = raw.split(b"\n\n", 1)[0] + b"\n\nTAMPERED\n"
oid = g("hash-object", "-t", "commit", "-w", "--stdin", data=tampered).decode().strip()
g("branch", "invalid-signature", oid)
print(oid)
PY
~~~

В графе выбрать invalid-signature и Verify. Для Unverified временно заменить
principal в allowed на other@example.invalid при том же ключе, затем вернуть.
Не подменять статус отсутствующего доверия статусом Valid; криптографическая
проверка и доверие показываются раздельно.

Несуществующий key/provider: Commit/Tag отказывает, сообщение и индекс сохранены;
явный Unsigned позволяет отдельную неподписанную операцию без изменения default.
Для Stop использовать тестовый provider с сигналом старта и ожиданием;
проверить отсутствие позднего Commit после отмены.
Если используются OpenPGP/X.509/pinentry/аппаратный ключ, повторить на отдельном
тестовом ключе соответствующего провайдера; отсутствие провайдера — BLOCKED.
TUInk не должен сохранять секретный материал ключа.

### G11-D. Rebase preserving merges

~~~bash
tgit new preserve
tgit git preserve switch merge-topic
tgit git preserve log --format='%H %P %s' v-base..HEAD \
  > "$TUINK_GIT_LAB/results/preserve-before.txt"
tgit run preserve
~~~

**Replay history → Rebase preserving merges**: Upstream v-base, Onto onto.
Review показывает parent links, Cancel сохраняет историю.
После Start один MERGE_NODE остаётся двухродительским, порядок родителей
и содержимое left/right/tail сохранены; основание теперь onto.
Уплощённый граф не считается успешным сохранением структуры.

~~~bash
tgit git preserve log --graph --format='%H %P %s' onto..HEAD
tgit git preserve rev-list --merges --count onto..HEAD
tgit git preserve show HEAD:left.txt
tgit git preserve show HEAD:right.txt
~~~

В отдельной копии создать конфликт при переносе и пройти Result →
Continue, в том числе после перезапуска. Ещё одна копия — Abort.
Перемещение onto/source после Review требует нового плана.
Octopus, cousins и merge parents вне поддерживаемого reviewed series
должны иметь конкретный отказ до записи, без молчаливого flatten.

### G11-E. Автоматический Bisect

В новой копии выполнить Start из G10-E; открыть **Bisect → Run tests**.
Задать физический worktree cwd, команду **test "$(cat flag.txt)" = 0**,
timeout 10 секунд, maximum steps 16. Открытие формы и Review не запускают тест.
Только **Run tests** выполняет команду.

| Exit | Интерпретация TUInk |
|---|---|
| 0 | good |
| 1–127, кроме 125 | bad |
| 125 | skip |
| 128–255/неизвестный | остановка без отметки кандидата |

Итоговый первый bad равен tgit id bisect_first_bad. Прогресс и журнал доступны,
Reset остаётся отдельным действием. В отдельных копиях проверить:

- команда exit 125: skip, отсутствие выдуманного единственного результата;
- exit 200: кандидат не помечен good/bad, параметры/диагностика доступны;
- timeout 1 секунда при sleep 30; максимум 1 шаг — понятная остановка;
- cwd вне worktree или через небезопасный alias — отказ;
- tracked-запись тестовой команды: продолжение checkout останавливается,
  сама произвольная запись команды не выдаётся за автоматически откаченную;
- Stop при тесте с дочерним процессом, который через 5 секунд пишет late-marker:
  после Stop и ожидания больше 5 секунд marker отсутствует, кандидат не помечен;
- другой активный sequencer и dirty checkout не обходятся;
- после Stop/timeout Reset явно возвращает исходную ветку.

Для дочернего процесса в поле команды ввести следующий текст:

~~~sh
printf started > "$TUINK_GIT_LAB/results/test-started"
(sleep 5; printf late > "$TUINK_GIT_LAB/results/late-marker") & wait
~~~

До Run удалить только markers этой попытки в LAB/results. По test-started
подтвердить запуск, затем остановить до пятой секунды. Stop завершает всю
собственную группу, а не только оболочку. Проверку проводить в свежем Bisect:
отметки уже завершённых предыдущих тестов не должны откатываться.

### G11-F. Search changed text

~~~bash
tgit new changed-text
tgit git changed-text commit --allow-empty -m 'MESSAGE_ONLY [x].a+'
tgit snap changed-text before
tgit run changed-text
~~~

**Inspect history → Search changed text**:
Text = [x].a+, excluded start = v-base, included end = main, path = search.txt.
Ожидаются SEARCH_ADD, SEARCH_REPLACE, SEARCH_REMOVE; MESSAGE_ONLY не является
совпадением. Это поиск добавленного/удалённого текста, не поиск commit message.
Символы [, ], ., + трактуются буквально.

Enter открывает общий список файлов с раскрываемым Diff. Проверить добавление,
удаление и замену, Unified/Parallel, Find/Copy и read-only версию.
Path src/code.txt и отсутствующая строка дают пустой результат.
Уменьшение examined commits/results показывает ограниченность, а не «полную»
историю. Root работает через empty tree; merge сравнивается с первым родителем.

Поменять запрос/репозиторий во время чтения, закрыть форму, переместить ref
перед Enter: старый ответ не применяется к новому контексту.
Без намеренной внешней записи **tgit same changed-text before** проходит;
BUFFER_ONLY и Undo сохраняются.

**M7:** все шесть пунктов G11 имеют положительный и отрицательный результат,
известный Git-оракул и отмеченные зависимости. BLOCKED не превращается в PASS.

## R. Дополнительные исходные состояния

Эти рецепты дополняют проверки выше. Копии независимые, Git-команды здесь
являются только подготовкой, соответствующее действие затем выполняется в UI.

### R1. Shallow и bare

~~~bash
tgit new shallow-source
tgit plain commands
tgit git commands clone --depth=1 "file://$(tgit remote shallow-source)" \
  "$TUINK_GIT_LAB/shallow"
tgit git shallow rev-parse --is-shallow-repository
tgit run shallow
~~~

История сообщает о границе/недоступном parent, не выдаёт shallow за полный DAG.
Попытка открыть bare папку remotes/shallow-source.git не превращает её в
обычное рабочее дерево. Для проверки bare открыть её через File → Open folder.

### R2. Конфликтующие типы

В новой копии создать две ветки от v-base; для add/add добавить в обеих один
новый путь с разным содержимым; для modify/delete в одной изменить,
в другой удалить conflict.txt; для binary изменить binary.dat в обеих.
Создать commits на обеих ветках и выполнить Merge через TUInk.
Для rename переименовать один исходный путь по-разному на двух ветках.
Сверять stages и имена **ls-files -u**, а выбранные blobs — **git show :1:path**,
**:2:path**, **:3:path**; отсутствующая stage явно означает отсутствие версии.

### R3. Неоднозначные имена и окончания строк

~~~bash
tgit new filenames
python3 - "$TUINK_GIT_LAB/filenames" <<'PY'
from pathlib import Path
import os, sys
root = Path(sys.argv[1])
(root / "bom.txt").write_bytes(b"\xef\xbb\xbf" + "Пример\n".encode())
(root / "control\nname.txt").write_text("newline in name\n")
descriptor = os.open(os.fsencode(root) + b"/raw-\xff.txt",
                     os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
os.write(descriptor, b"native filename bytes\n"); os.close(descriptor)
(root / "raw-\ufffd.txt").write_text("different actual file\n")
PY
tgit git filenames add .
tgit git filenames commit -m NATIVE_NAMES
tgit run filenames
~~~

Files/Changes/Diff/история безопасно отображают control/native bytes:
нет подмены двух разных путей, инъекции новых строк/escape в TUI.
UTF-8/BOM/CRLF/без конечного LF проверяются побайтово.
Если преобразование не поддерживается для конкретной записи, действие
недоступно с объяснением; это не разрешение записать другой файл.

### R4. Лимиты и большой вывод

В новой копии limits создать больше файлов, чем выбранный Status limit
(например, 6000 маленьких файлов для стандартного ограничения 5000).
Создать достаточную историю для второй порции, длинный commit message
и длинный вывод контролируемого hook/filter. Списки показывают limited,
loading, empty, failure раздельно; нет ложного «всё загружено».
Find доходит до конца доступного текста; paint/input не ждут Git синхронно.
Запись из неполного/устаревшего Diff не применяется как точная.

### R5. Отсутствующие программы

Не удалять установленный Git ради проверки. Для native использовать отдельный
PATH с sh/tty/stty/infocmp, без git; запустить абсолютный TUINK_TEST_BIN
с тестовым XDG_CONFIG_HOME. Сначала убедиться, что в том же окружении
git действительно не запускается. Ожидается Cannot start Git/понятная ошибка,
без фиктивных палитр репозитория.

Отсутствие git-lfs можно проверить отдельным PATH с тестовым git-lfs,
завершающимся 127. **До запуска приложения** проверить в этом окружении
git lfs version: если оно всё же успешно из другого exec-path, отрицательная
среда не подготовлена. Не считать такой прогон ошибкой TUInk.
Для signing аналогично выбрать заведомо отсутствующий key/provider только
в локальных настройках тестовой копии.

## V. Проверка упакованных вариантов

Для каждого варианта начать новую лабораторию, указав его абсолютный binary
в TUINK_TEST_BIN. Не подменять её старой установленной командой tuink из PATH.
Записать SHA256SUMS архива/DEB и hash реально запущенного binary.

| Вариант | Подготовка |
|---|---|
| JVM ZIP | Распаковать; TUINK_TEST_BIN = полный путь bin/tuink; Java 25+ |
| Native glibc | Распаковать tar.gz; binary tuink рядом с install.sh и документацией |
| Static musl | Распаковать musl tar.gz; binary не требует динамического ELF interpreter |
| DEB | Сначала извлечь dpkg-deb -x в LAB/deb-root; запускать usr/bin/tuink |

~~~bash
unzip /absolute/path/to/tuink-0.27.0.zip -d "$TUINK_GIT_LAB/jvm-release"
tar -xzf /absolute/path/to/tuink-0.27.0-linux-x86_64.tar.gz \
  -C "$TUINK_GIT_LAB"
tar -xzf /absolute/path/to/tuink-0.27.0-linux-x86_64-musl.tar.gz \
  -C "$TUINK_GIT_LAB"
dpkg-deb --info /absolute/path/to/tuink_0.27.0_amd64.deb
dpkg-deb -x /absolute/path/to/tuink_0.27.0_amd64.deb "$TUINK_GIT_LAB/deb-root"
~~~

Перед распаковкой вариантов с совпадающими именами выбирать разные папки
или свежую лабораторию. Проверить --help/--version, открытие документа,
Git Changes/Branches/History и M1–M7. Для musl сверить readelf:
нет program interpreter и NEEDED динамических библиотек.
Имена/даты в окружении могут различаться; содержимое и Git-результат одинаковы.

DEB: проверить Architecture, Depends, права 0755 у usr/bin/tuink, manpage,
README/licenses/examples и startup без зависимости от исходного checkout.
При отдельном тесте установки/обновления пакета использовать тестовую машину;
после обновления нет двух разных binary в PATH, настройки/документы сохранились.
Сам этот план не требует установки пакета с root-правами на рабочую систему.

После всех TUI-запусков:

~~~bash
stty -g > "$TUINK_GIT_LAB/terminal-after.txt"
cmp "$TUINK_GIT_LAB/terminal-before.txt" "$TUINK_GIT_LAB/terminal-after.txt"
~~~

Echo, клавиши, курсор и мышь терминала восстановлены; нет оставшихся своих
тестовых server/filter/agent процессов. HTTPS/SSH endpoint остановить в его
терминале, дождаться завершения. Сохранить LAB/results, снимки экранов и
нужные test repos до очистки лаборатории.

## C. Матрица покрытия плана

| План | Ручной раздел | Контроль |
|---|---|---|
| G1, текстовые представления | G1-A–F, R1/R3/R5, V | чтение, граф, History, Copy/Find, opening modes, mouse |
| G2.0.1–G2.0.4 | G0-A–C | цель, запись, Stop/Check result, Refresh/Limits/Capabilities |
| G2.1.1–G2.1.6 | G1W-A–D | все типы файлов, batch, Identity, hooks, M1 |
| G2.2.1–G2.2.4 | G2-A–D | local refs, upstream, Switch, tags |
| G2.3.1–G2.3.5 | G3-A–D, R3 | patch/hunk/lines, Use version/Restore |
| G2.4.1–G2.4.6 | G4-A–C | details, trees, Amend, Fixup, Blame, filters, M2 |
| G2.5.1–G2.5.9 | G5-A–F | remotes, credentials, Fetch/Push/Pull, Clone/Init, M3 |
| G2.6.1–G2.6.5 | G6-A–C, R2 | state, inputs, Result, file solutions, Merge |
| G2.7.1–G2.7.5 | G7 | list/layers, Create/Apply/Drop/branch, M4 |
| G2.8.1–G2.8.5 | G8-A–D | replay, rebase, interactive/autosquash, restart |
| G2.9.1–G2.9.3 | G9-A–C | Reflog, Reset, exact lease, M5 |
| G2.10.1–G2.10.6 | G10-A–E | worktrees, patch/mailbox, ignore, Bisect, M6 |
| G2.11.1–G2.11.6 | G11-A–F | Submodules/LFS/signing/merges/auto Bisect/search, M7 |
| Общие отказы | G0, каждый предметный раздел, R | stale/lock/cancel/Stop/ошибка/границы/данные |
| Форматы поставки | V и M1–M7 на каждом варианте | JVM/glibc/musl/DEB, source-independent launch |

## P. Протокол ручного прогона

Скопировать шаблон в LAB/results/manual-results.md. Строку раздела считать PASS
только после его положительных и отрицательных сценариев. Для отдельных
непройденных пунктов добавить строки с полным ID, не скрывать их общим PASS.

~~~markdown
# Ручная приёмка Git
Дата:
Исполнитель:
Версия/commit/dirty:
Вариант (JVM/glibc/musl/DEB):
Архив/DEB SHA256:
Binary/launcher SHA256:
Java (для JVM):
Git / git-lfs / SSH / signing provider:
Терминал, тема, размер, mouse:
Путь лаборатории:

| ID | PASS/FAIL/BLOCKED/NOT RUN | Проверенные OID/файлы | Артефакт/замечание |
|---|---|---|---|
| G1 | NOT RUN | | |
| G0 | NOT RUN | | |
| G1W / M1 | NOT RUN | | |
| G2 | NOT RUN | | |
| G3 | NOT RUN | | |
| G4 / M2 | NOT RUN | | |
| G5 / M3 | NOT RUN | | |
| G6 | NOT RUN | | |
| G7 / M4 | NOT RUN | | |
| G8 | NOT RUN | | |
| G9 / M5 | NOT RUN | | |
| G10 / M6 | NOT RUN | | |
| G11 / M7 | NOT RUN | | |
| R / V | NOT RUN | | |

Для ошибки:
- точный ID, последовательность UI и исходная case;
- ожидаемый и фактический результат;
- HEAD/refs/index/status и байты до/после;
- активный Source/Preview, dirty и Undo;
- screenshot/Operation details/терминальный вывод без настоящих секретов;
- воспроизводимость на другом размере/без мыши/другом варианте.
~~~

Полный ручной PASS требует отсутствия FAIL, BLOCKED и NOT RUN в согласованной
матрице. Если отсутствует внешний компонент или конкретный provider не проверен,
его ограничение записывается явно. Существующая автоматическая приёмка не
подставляется вместо ручного результата.
