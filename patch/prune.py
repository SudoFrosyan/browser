"""Убирает код, до которого после переделки интерфейса нельзя добраться.

Удаляются только private-объявления внутри LadybirdActivity, на которые не ссылается ни один живой
код (включая имена, вызываемые из C++), а также ставшие ненужными импорты, Kotlin-файлы и макеты.
Разбор опирается на отступы, поэтому рассчитан на зафиксированный коммит движка.
"""

import re

DECLARATION = re.compile(
    r"    private (?:external |inline |const |lateinit )*(?:(?:data |inner |sealed |enum |abstract )?"
    r"(?:fun|val|var|class|object|interface))\s+(?:<[^>]*>\s+)?(?:[\w<>, ]+\.)?(\w+)")


def indent(line):
    return len(line) - len(line.lstrip(" "))


def strip_comments(text):
    text = re.sub(r"/\*.*?\*/", " ", text, flags=re.S)
    return re.sub(r"(?m)(^|\s)//.*$", r"\1", text)


def words(text):
    return set(re.findall(r"\w+", strip_comments(text)))


def span(lines, at):
    """Строки [start, end) объявления, начинающегося в строке at, вместе с комментариями над ним."""
    end = at + 1
    while end < len(lines):
        line = lines[end]
        if not line.strip():
            following = next((x for x in lines[end:] if x.strip()), "")
            if indent(following) <= 4:
                break
        elif indent(line) <= 4 and not re.match(r"    [})\]]", line):
            break
        end += 1
    start = at
    while start > 0 and re.match(r"    (//|/\*| \*|@)", lines[start - 1]):
        start -= 1
    return start, end


def prune_activity(path, native_names):
    lines = path.read_text().split("\n")
    segments = []
    taken = 0
    for i, line in enumerate(lines):
        match = DECLARATION.match(line)
        if match and i >= taken:
            start, end = span(lines, i)
            segments.append((match.group(1), start, end))
            taken = end

    inside = {i for _, start, end in segments for i in range(start, end)}
    live = words("\n".join(x for i, x in enumerate(lines) if i not in inside)) | native_names
    kept = set()
    changed = True
    while changed:
        changed = False
        for n, (name, start, end) in enumerate(segments):
            if n not in kept and name in live:
                kept.add(n)
                live |= words("\n".join(lines[start:end]))
                changed = True

    dead = {i for n, (_, start, end) in enumerate(segments) if n not in kept for i in range(start, end)}
    text = "\n".join(x for i, x in enumerate(lines) if i not in dead)
    text = re.sub(r"\n{3,}", "\n\n", text)
    # Заголовки разделов, под которыми ничего не осталось.
    text = re.sub(r"(?m)^    // --- .* ---\n\n(?=    // --- |\})", "", text)

    body = words(re.sub(r"(?m)^import .*$", "", text))
    implicit = {"getValue", "setValue", "provideDelegate", "iterator", "invoke", "plus", "minus", "get", "set", "contains"}

    def used(match):
        name = match.group(1)
        return match.group(0) if name in body or name in implicit or name == "*" else ""

    text = re.sub(r"(?m)^import [\w.]*?\.(\w+|\*)\n", used, text)
    path.write_text(text)
    removed = [name for n, (name, _, _) in enumerate(segments) if n not in kept]
    print(f"Удалено объявлений: {len(removed)}: {', '.join(removed)}")


def prune_files(main):
    """Удаляет Kotlin-файлы и макеты, которые больше никто не упоминает."""
    changed = True
    while changed:
        changed = False
        kotlin = sorted((main / "java").rglob("*.kt"))
        native = "".join(p.read_text() for p in (main / "cpp").glob("*.*"))
        manifest = (main / "AndroidManifest.xml").read_text()
        xml = {p: p.read_text() for p in (main / "res").rglob("*.xml")}
        for path in kotlin:
            declared = set(re.findall(
                r"(?m)^(?:(?:public|internal|data|sealed|enum|open|abstract) )*(?:class|object|interface|fun) +(?:[\w.]+\.)?(\w+)",
                path.read_text()))
            others = "".join(p.read_text() for p in kotlin if p != path and p.exists())
            elsewhere = words(others) | words(native + manifest + "".join(xml.values()))
            if declared and not declared & elsewhere:
                print("Удалён файл", path.name)
                path.unlink()
                changed = True
        code = "".join(p.read_text() for p in (main / "java").rglob("*.kt"))
        for path in (main / "res/layout").glob("*.xml"):
            name = path.stem
            binding = "".join(part.title() for part in name.split("_")) + "Binding"
            referenced = re.search(rf"R\.layout\.{name}\b|\b{binding}\b", code) or \
                any(f"@layout/{name}\"" in text for p, text in xml.items() if p != path)
            if not referenced:
                print("Удалён макет", path.name)
                path.unlink()
                changed = True


def prune(main):
    # Из C++ методы ищутся по имени в строках, а native-объявления считаются живыми только по ссылкам из Kotlin.
    called_from_native = set()
    for p in (main / "cpp").glob("*.cpp"):
        called_from_native |= set(re.findall(r'"(\w+)"', p.read_text()))
    prune_activity(main / "java/org/serenityos/ladybird/LadybirdActivity.kt", called_from_native)
    prune_files(main)
