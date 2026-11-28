#!/usr/bin/env python3
"""Перепись API EDT, которое использует плагин, против пула бандлов другой ветки EDT.

Запуск (всегда с -I: интерпретатор не подхватывает чужие модули из текущего каталога):

    python -I scripts/check-edt-api.py --pool <каталог plugins> [--baseline <пул 2026.1>] [--metadata content.jar]
    python -I scripts/check-edt-api.py --online 2026.2 --cache <каталог-кэша> --baseline <пул>

Что сверяется (только имена, сигнатуры не сверяются):
  * типы из `import com._1c.* / com.e1c.*` в bundles/*/src: нет типа в пуле - настоящая поломка;
  * записи реестра рефлексии scripts/edt-reflection-registry.txt: нехватка помечается «закрыто рефлексией»
    и поломкой не считается (код обязан отвечать понятным отказом);
  * FQN-литералы в коде, которых нет ни в импортах, ни в реестре, - «пропуск реестра».

Исход «неизвестно» (UNKNOWN) - не «удалено»: бандл не скачан, `javap` ничего не вернул, метаданные релиза и
артефакты рассогласованы (404). Чистым считается только то, что доказано чтением `javap`/zip.

Файлы из сети недоверенные: читаются только zip-индексом и `javap`, ничего из них не запускается.
Код завершения: 0 - поломок нет и неизвестного нет; 1 - есть поломка, рост числа мест рефлексии или неиспользуемая
запись реестра; 2 - ошибка запуска (нет исходников, импортов, пул пуст); 3 - поломок нет, но есть UNKNOWN.
"""
from __future__ import annotations

import argparse
import hashlib
import io
import json
import os
import re
import shutil
import subprocess
import sys
import urllib.error
import urllib.request
import zipfile
from dataclasses import dataclass, field, replace
from pathlib import Path

DEFAULT_PREFIXES = ("com._1c.", "com.e1c.")
ONLINE_BASE = "https://edt.1c.ru/downloads/releases/ruby"

# Статусы строк отчёта.
OK = "OK"
MISSING_TYPE = "MISSING_TYPE"
MISSING_METHOD = "MISSING_METHOD"
UNKNOWN = "UNKNOWN"

IMPORT_RE = re.compile(r"^\s*import\s+(static\s+)?([\w.]+?)(\.\*)?\s*;", re.M)
LITERAL_RE = re.compile(r'"((?:com\._1c|com\.e1c)\.[\w$]+(?:\.[\w$]+)*)"')


# ---------------------------------------------------------------- данные

# Внутренние члены: нет самого класса (старая ветка) — закрыто рефлексией, нет члена при живом классе — поломка.
STRICT_KINDS = ("internal", "field")


@dataclass(frozen=True)
class Ref:
    """Одна проверяемая ссылка на API EDT."""
    kind: str            # import | class | method | internal | field | dyn | bundle
    owner: str           # FQN класса, пакет (для dyn) или идентификатор бандла
    member: str | None = None
    where: str = ""      # откуда взята (файлы через запятую или «реестр:строка»)
    guarded: bool = False  # импорт только в ленивых классах (директива `lazy` реестра)

    @property
    def reflective(self) -> bool:
        return self.kind != "import"

    @property
    def closed(self) -> bool:
        """Нехватка не ломает плагин: рефлексия или ленивая загрузка с проверкой доступности."""
        return self.reflective or self.guarded


@dataclass
class Row:
    ref: Ref
    status: str
    detail: str = ""

    @property
    def real_break(self) -> bool:
        """Настоящая поломка: нехватка, не закрытая рефлексией."""
        if self.ref.kind in STRICT_KINDS and self.status == MISSING_METHOD:
            # Класс на месте, а члена нет: переименование внутри EDT. Код ответил бы «API нет» и молча сменил поведение.
            return True
        return self.status in (MISSING_TYPE, MISSING_METHOD) and not self.ref.closed


@dataclass
class Registry:
    refs: list[Ref] = field(default_factory=list)
    ids: set[str] = field(default_factory=set)
    lazy_files: set[str] = field(default_factory=set)

    def covers_literal(self, literal: str) -> bool:
        if literal in self.ids:
            return True
        return any(r.kind in ("class", "bundle") and r.owner == literal for r in self.refs) or any(
            r.kind in ("method", "dyn", *STRICT_KINDS) and r.owner.rstrip(".*") == literal.rstrip(".*") for r in self.refs
        )


@dataclass
class Pool:
    """Индекс каталога бандлов: классы, пакеты, идентификаторы бандлов."""
    classes: dict[str, str] = field(default_factory=dict)       # двоичное имя (a.b.C$D) -> путь jar/каталога
    packages: dict[str, set[str]] = field(default_factory=dict)  # пакет -> простые имена верхнего уровня
    bundles: set[str] = field(default_factory=set)               # symbolic-name бандлов
    class_bundle: dict[str, str] = field(default_factory=dict)   # двоичное имя -> бандл

    def add_class(self, binary: str, container: str, bundle: str) -> None:
        self.classes[binary] = container
        self.class_bundle[binary] = bundle
        pkg, _, simple = binary.rpartition(".")
        if "$" not in simple:
            self.packages.setdefault(pkg, set()).add(simple)
        else:
            self.packages.setdefault(pkg, set())


def bundle_id(file_name: str) -> str:
    """`com.x.y_1.2.3.v2026.jar` -> `com.x.y`; подчёркивание в самом имени (`com._1c.g5`) не разделитель."""
    base = file_name[:-4] if file_name.endswith(".jar") else file_name
    return re.split(r"_(?=\d+\.\d)", base, maxsplit=1)[0]


def load_pool(path: str | Path) -> Pool:
    """Читает каталог plugins: jar-ы (zip-индекс) и распакованные каталоги бандлов."""
    root = Path(path)
    pool = Pool()
    if not root.is_dir():
        raise FileNotFoundError(f"пул не найден: {root}")
    for entry in sorted(root.iterdir()):
        bid = bundle_id(entry.name)
        if entry.is_file() and entry.suffix == ".jar":
            try:
                with zipfile.ZipFile(entry) as z:
                    names = z.namelist()
            except (zipfile.BadZipFile, OSError):
                continue  # битый архив: бандл не учитываем, класс по нему станет UNKNOWN, а не «удалён»
            pool.bundles.add(bid)
            for n in names:
                if n.endswith(".class") and not n.startswith("META-INF"):
                    pool.add_class(n[:-6].replace("/", "."), str(entry), bid)
        elif entry.is_dir():
            pool.bundles.add(bid)
            for cls in entry.rglob("*.class"):
                rel = cls.relative_to(entry).as_posix()
                if not rel.startswith("META-INF"):
                    pool.add_class(rel[:-6].replace("/", "."), str(entry), bid)
    return pool


def resolve_class(fqn: str, pool_or_classes) -> str | None:
    """FQN из исходника (`a.b.Outer.Inner`) -> двоичное имя в пуле (`a.b.Outer$Inner`) или None."""
    classes = pool_or_classes.classes if isinstance(pool_or_classes, Pool) else pool_or_classes
    parts = fqn.split(".")
    for k in range(len(parts), 0, -1):
        cand = ".".join(parts[:k]) + "".join("$" + p for p in parts[k:])
        if cand in classes:
            return cand
    return None


# ---------------------------------------------------------------- разбор исходников и реестра

def iter_java(src_roots):
    """Все .java под корнями; каталог `target` ищется по ОТНОСИТЕЛЬНОМУ пути (корень может сам лежать в `target`)."""
    for root in src_roots:
        root = Path(root)
        for java in sorted(root.rglob("*.java")):
            if "target" in java.relative_to(root).parts:
                continue
            yield java


def collect_imports(src_roots, prefixes=DEFAULT_PREFIXES) -> list[Ref]:
    """`import` EDT API из .java. Статический импорт даёт владельца и член; `.*` - пакет."""
    found: dict[tuple, tuple[Ref, set[str]]] = {}
    for root in src_roots:
        for java in iter_java([root]):
            text = java.read_text(encoding="utf-8", errors="replace")
            for static, name, star in IMPORT_RE.findall(text):
                if not name.startswith(prefixes):
                    continue
                if static:
                    owner, _, member = name.rpartition(".") if not star else (name, "", "")
                    ref = Ref("import", owner, member or None)
                elif star:
                    ref = Ref("import", name + ".*", None)
                else:
                    ref = Ref("import", name, None)
                found.setdefault((ref.owner, ref.member), (ref, set()))[1].add(java.name)
    return [replace(ref, where=", ".join(sorted(files))) for ref, files in found.values()]


def collect_literals(src_roots, prefixes=DEFAULT_PREFIXES) -> dict[str, str]:
    """FQN-литералы `"com._1c...."` в коде: литерал -> первый файл."""
    out: dict[str, str] = {}
    for root in src_roots:
        for java in iter_java([root]):
            for lit in LITERAL_RE.findall(java.read_text(encoding="utf-8", errors="replace")):
                if lit.startswith(prefixes):
                    out.setdefault(lit, java.name)
    return out


def apply_lazy(imports: list[Ref], reg: Registry) -> list[Ref]:
    """Импорт, который есть только в ленивых классах реестра, помечается guarded."""
    out = []
    for ref in imports:
        files = {f.strip() for f in ref.where.split(",") if f.strip()}
        out.append(replace(ref, guarded=bool(files) and files <= reg.lazy_files))
    return out


def parse_registry(text: str) -> Registry:
    reg = Registry()
    for lineno, raw in enumerate(text.splitlines(), 1):
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        parts = line.split(None, 1)
        if len(parts) != 2:
            raise ValueError(f"реестр, строка {lineno}: ожидается «директива значение»: {raw!r}")
        directive, value = parts[0], parts[1].split("  ", 1)[0].strip()
        where = f"реестр:{lineno}"
        if directive == "class":
            reg.refs.append(Ref("class", value, None, where))
        elif directive == "bundle":
            reg.refs.append(Ref("bundle", value, None, where))
        elif directive in ("method", "dyn", *STRICT_KINDS):
            owner, sep, member = value.partition("#")
            if not sep or not member:
                raise ValueError(f"реестр, строка {lineno}: нужен вид «владелец#имя»: {raw!r}")
            reg.refs.append(Ref(directive, owner, member, where))
        elif directive == "id":
            reg.ids.add(value)
        elif directive == "lazy":
            reg.lazy_files.add(value)
        else:
            raise ValueError(f"реестр, строка {lineno}: неизвестная директива {directive!r}")
    return reg


# ---------------------------------------------------------------- javap

def find_javap(explicit: str | None = None) -> str | None:
    cands = []
    if explicit:
        cands.append(explicit)
    for d in (r"E:\Tools\jdk-25\bin", os.environ.get("JAVA_HOME", "") and os.path.join(os.environ["JAVA_HOME"], "bin")):
        if d:
            cands.append(os.path.join(d, "javap.exe" if os.name == "nt" else "javap"))
            cands.append(os.path.join(d, "javap"))
    cands.append(shutil.which("javap") or "")
    for c in cands:
        if c and os.path.isfile(c):
            return c
    return None


def javap_members(javap: str, container: str, classes: list[str]) -> str | None:
    """Все члены классов через javap, включая private: внутренние методы и поля EDT плагин зовёт рефлексией.
    Пустой/неполный вывод или ненулевой код - None (отказ, не «чисто»)."""
    if not classes:
        return None
    try:
        proc = subprocess.run([javap, "-private", "-cp", container, *classes], capture_output=True, text=True,
                              encoding="utf-8", errors="replace", timeout=300)
    except (OSError, subprocess.SubprocessError):
        return None
    out = proc.stdout or ""
    if proc.returncode != 0 or not out.strip() or "{" not in out:
        return None
    return out


def has_member(javap_text: str, member: str) -> bool:
    """Имя члена есть среди методов/полей вывода javap (метод `name(`, поле `name;`)."""
    return re.search(r"[\s.]" + re.escape(member) + r"\s*(\(|;)", javap_text) is not None


def has_field(javap_text: str, member: str) -> bool:
    """Именно поле: `тип name;`, а не метод с тем же именем."""
    return re.search(r"[\s.]" + re.escape(member) + r"\s*;", javap_text) is not None


# ---------------------------------------------------------------- проверка

def analyze(refs: list[Ref], pool: Pool, javap_text_fn, baseline_class_bundle: dict[str, str] | None = None,
            release_bundles: set[str] | None = None) -> list[Row]:
    """Сверка ссылок с пулом.

    javap_text_fn(container, [двоичные имена]) -> текст javap или None (отказ).
    baseline_class_bundle - класс -> бандл по эталонному пулу: по нему видно, какой бандл должен нести класс.
    release_bundles - бандлы, перечисленные метаданными релиза (content.jar/artifacts.jar), если они известны.
    """
    rows: list[Row] = []
    for ref in refs:
        rows.append(_check(ref, pool, javap_text_fn, baseline_class_bundle or {}, release_bundles))
    return rows


def _missing_or_unknown(ref: Ref, pool: Pool, owner_bundle: str | None, release_bundles: set[str] | None,
                        package: str | None) -> Row:
    """Типа нет в пуле: «удалён» или «не скачан»."""
    if owner_bundle:
        if owner_bundle in pool.bundles:
            return Row(ref, MISSING_TYPE, f"бандл {owner_bundle} есть в пуле, класса в нём нет")
        if release_bundles is not None and owner_bundle not in release_bundles:
            return Row(ref, MISSING_TYPE, f"бандла {owner_bundle} нет в метаданных релиза")
        return Row(ref, UNKNOWN, f"бандл {owner_bundle} не скачан: удаление не доказано")
    if package is not None and package in pool.packages:
        return Row(ref, MISSING_TYPE, f"пакет {package} есть в пуле, класса в нём нет")
    return Row(ref, UNKNOWN, "ни бандл, ни пакет в пуле не найдены (пул неполон): удаление не доказано")


def _check(ref: Ref, pool: Pool, javap_text_fn, baseline: dict[str, str], release_bundles) -> Row:
    if ref.kind == "bundle":
        if ref.owner in pool.bundles:
            return Row(ref, OK)
        if release_bundles is not None and ref.owner not in release_bundles:
            return Row(ref, MISSING_TYPE, f"бандла {ref.owner} нет в метаданных релиза")
        return Row(ref, UNKNOWN, f"бандл {ref.owner} не скачан")

    if ref.kind == "dyn":
        pkg = ref.owner[:-2] if ref.owner.endswith(".*") else ref.owner
        names = sorted(c for c in pool.classes if c.rpartition(".")[0] == pkg and "$" not in c)
        if not names:
            owner_bundle = next((b for c, b in baseline.items() if c.rpartition(".")[0] == pkg), None)
            return _missing_or_unknown(ref, pool, owner_bundle, release_bundles, None if owner_bundle else pkg)
        container = pool.classes[names[0]]
        text_parts = []
        for i in range(0, len(names), 200):
            chunk = [n for n in names[i:i + 200] if pool.classes[n] == container]
            t = javap_text_fn(container, chunk)
            if t is None:
                return Row(ref, UNKNOWN, "javap не вернул вида классов пакета (отказ, не «чисто»)")
            text_parts.append(t)
        found = has_member("\n".join(text_parts), ref.member)
        return Row(ref, OK if found else MISSING_METHOD,
                   "" if found else f"имени {ref.member} нет ни в одном классе пакета {pkg}")

    if ref.owner.endswith(".*"):  # импорт всего пакета
        pkg = ref.owner[:-2]
        return Row(ref, OK) if pkg in pool.packages else _missing_or_unknown(
            ref, pool, next((b for c, b in baseline.items() if c.rpartition(".")[0] == pkg), None), None, pkg)

    binary = resolve_class(ref.owner, pool)
    if binary is None:
        owner_binary = resolve_class(ref.owner, baseline) if baseline else None
        owner_bundle = baseline.get(owner_binary) if owner_binary else None
        pkg = ref.owner.rpartition(".")[0]
        return _missing_or_unknown(ref, pool, owner_bundle, release_bundles, pkg)
    if ref.member is None:
        return Row(ref, OK)
    text = javap_text_fn(pool.classes[binary], [binary])
    if text is None:
        return Row(ref, UNKNOWN, "javap не вернул вида класса (отказ, не «чисто»)")
    if (has_field if ref.kind == "field" else has_member)(text, ref.member):
        return Row(ref, OK)
    return Row(ref, MISSING_METHOD, f"в {binary} нет {ref.member}")


def unregistered_literals(literals: dict[str, str], imports: list[Ref], reg: Registry) -> list[tuple[str, str]]:
    """FQN-литералы, которых нет ни в импортах, ни в реестре: рефлексия, не попавшая в реестр."""
    imported = {r.owner for r in imports}
    return sorted((lit, f) for lit, f in literals.items() if lit not in imported and not reg.covers_literal(lit))


# ---------------------------------------------------------------- перечень мест рефлексии и ратчет

SITE_RE = re.compile(r"\b(getDeclaredMethod|getMethod|loadClass|forName)\(\s*(\"[^\"]*\"|[^,)]*)")


@dataclass(frozen=True)
class Site:
    file: str       # путь относительно корня bundles
    line: int
    call: str       # getMethod | getDeclaredMethod | loadClass | forName
    literal: bool   # имя - строковый литерал (иначе из переменной/выражения)
    text: str


def collect_sites(src_roots) -> list[Site]:
    """Все вызовы getMethod/getDeclaredMethod/loadClass/Class.forName с позицией. Покрытие ЧАСТИЧНОЕ:
    ловится текст вызова, а не поток данных; имя из переменной реестром не проверяется, оно только считается."""
    out: list[Site] = []
    for root in src_roots:
        root = Path(root)
        base = root.parent.parent  # <repo>/bundles/<бандл>/src -> <repo>/bundles
        for java in iter_java([root]):
            rel = java.relative_to(base).as_posix()
            for n, line in enumerate(java.read_text(encoding="utf-8", errors="replace").splitlines(), 1):
                code = line.split("//", 1)[0]
                if code.lstrip().startswith(("*", "/*")):
                    continue
                for m in SITE_RE.finditer(code):
                    if m.group(1) == "forName" and "Class.forName" not in code:
                        continue
                    arg = m.group(2).strip()
                    out.append(Site(rel, n, m.group(1), arg.startswith('"'), line.strip()[:160]))
    return out


def sites_summary(sites: list[Site]) -> dict[str, int]:
    """Счётчики для ратчета: total, variable и по файлам (ключ `файл`)."""
    summary: dict[str, int] = {"total": len(sites), "variable": sum(1 for s in sites if not s.literal)}
    for s in sites:
        summary[s.file] = summary.get(s.file, 0) + 1
    return summary


def format_sites_file(summary: dict[str, int]) -> str:
    head = ("# Ратчет мест рефлексии (getMethod/getDeclaredMethod/loadClass/Class.forName) в bundles/*/src.\n"
            "# Рост числа (общего или по файлу) ронит scripts/check-edt-api.py: новый вызов надо внести в реестр\n"
            "# (scripts/edt-reflection-registry.txt) и только потом поднять число. Перегенерация: --write-sites.\n")
    body = "".join(f"{k} {v}\n" for k, v in [("total", summary["total"]), ("variable", summary["variable"])])
    body += "".join(f"{k} {v}\n" for k, v in sorted(summary.items()) if k not in ("total", "variable"))
    return head + body


def parse_sites_file(text: str) -> dict[str, int]:
    out: dict[str, int] = {}
    for raw in text.splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        key, _, value = line.rpartition(" ")
        out[key] = int(value)
    return out


def ratchet(current: dict[str, int], recorded: dict[str, int]) -> tuple[list[str], list[str]]:
    """(ошибки, предупреждения): рост - ошибка; падение - предупреждение (файл пора перегенерировать)."""
    errors, warnings = [], []
    for key, value in current.items():
        old = recorded.get(key, 0)
        if value > old:
            errors.append(f"{key}: {old} -> {value}")
    for key, old in recorded.items():
        if current.get(key, 0) < old:
            warnings.append(f"{key}: {old} -> {current.get(key, 0)} (обновите файл: --write-sites)")
    return errors, warnings


def unused_registry_entries(reg: Registry, src_roots) -> list[str]:
    """Записи реестра, чьё имя нигде в коде не встречается (ни литералом, ни словом): реестр обязан отражать код."""
    text = "\n".join(j.read_text(encoding="utf-8", errors="replace") for j in iter_java(src_roots))
    files = {j.name for j in iter_java(src_roots)}

    def used_member(name: str) -> bool:
        if f'"{name}"' in text:
            return True
        # имя собрано из префикса и вида: "create" + kind, "get" + prop, "create" + parentKind + "Form"
        for prefix in ("create", "get", "set"):
            if name.startswith(prefix) and len(name) > len(prefix) and f'"{prefix}"' in text:
                rest = name[len(prefix):]
                variants = [rest] + ([rest[:-4]] if rest.endswith("Form") and len(rest) > 4 else [])
                if any(re.search(r"\b" + re.escape(v) + r"\b", text) for v in variants):
                    return True
        return False

    unused = []
    for r in reg.refs:
        simple = re.split(r"[.$]", r.owner.rstrip(".*"))[-1]
        if r.kind == "class" and not (f'"{r.owner}"' in text or r.owner in text or re.search(r"\b" + re.escape(simple) + r"\b", text)):
            unused.append(f"class {r.owner}")
        elif r.kind == "bundle" and r.owner not in text:
            unused.append(f"bundle {r.owner}")
        elif r.kind in ("method", "dyn", *STRICT_KINDS) and not used_member(r.member):
            unused.append(f"{r.kind} {r.owner}#{r.member}")
    unused += [f"id {i}" for i in sorted(reg.ids) if i not in text]
    unused += [f"lazy {f}" for f in sorted(reg.lazy_files) if f not in files]
    return unused


# ---------------------------------------------------------------- онлайн-каталог релиза

@dataclass
class Fetch:
    downloaded: list[str] = field(default_factory=list)
    unknown: list[tuple[str, str]] = field(default_factory=list)  # (бандл, причина)
    release_bundles: set[str] = field(default_factory=set)
    metadata_ok: bool = False
    note: str = ""


def _get(url: str, timeout: int = 120):
    req = urllib.request.Request(url, headers={"User-Agent": "edt-mcp-api-census"})
    return urllib.request.urlopen(req, timeout=timeout)


def parse_artifacts(xml: str) -> dict[str, tuple[str, str | None]]:
    """artifacts.xml -> {бандл: (версия, sha-512)}; при нескольких версиях берётся последняя в файле."""
    out: dict[str, tuple[str, str | None]] = {}
    for m in re.finditer(r"<artifact classifier='osgi\.bundle' id='([^']+)' version='([^']+)'>(.*?)</artifact>",
                         xml, re.S):
        sha = re.search(r"name='download\.checksum\.sha-512' value='([0-9a-f]+)'", m.group(3))
        out[m.group(1)] = (m.group(2), sha.group(1) if sha else None)
    return out


def parse_content_units(xml: str) -> set[str]:
    return set(re.findall(r"<unit id='([^']+)'", xml))


SAFE_PART = re.compile(r"[A-Za-z0-9_.\-]+")


def _safe_part(value: str) -> bool:
    """Идентификатор и версия из сети идут в имя файла: без разделителей пути и `..`."""
    return bool(SAFE_PART.fullmatch(value)) and ".." not in value


def _atomic_write(target: Path, data: bytes) -> None:
    """Запись через временный файл в том же каталоге: оборванная загрузка не оставляет битый файл."""
    tmp = target.with_name(target.name + ".part")
    tmp.write_bytes(data)
    os.replace(tmp, target)


def fetch_release(release: str, cache: Path, needed: set[str], base: str = ONLINE_BASE,
                  opener=_get) -> tuple[Path, Fetch]:
    """Скачивает метаданные релиза и нужные бандлы в cache/<release>. 404 - «неизвестно», не «удалено».

    Индекс (artifacts.jar, content.jar) качается каждый раз, из кэша не берётся. Бандл из кэша принимается
    только при совпадении SHA-512; бандл без суммы в метаданных не принимается (UNKNOWN).
    """
    rel_dir = cache / release
    plugins = rel_dir / "plugins"
    plugins.mkdir(parents=True, exist_ok=True)
    res = Fetch()
    arts: dict[str, tuple[str, str | None]] = {}
    units: set[str] = set()
    ok = {}
    for name in ("artifacts.jar", "content.jar"):
        ok[name] = False
        try:
            with opener(f"{base}/{release}/{name}") as r:
                data = r.read()
            target = rel_dir / name
            _atomic_write(target, data)
            with zipfile.ZipFile(target) as z:
                xml = z.read(name.replace(".jar", ".xml")).decode("utf-8", "replace")
            if name == "artifacts.jar":
                arts = parse_artifacts(xml)
            else:
                units = parse_content_units(xml)
            ok[name] = True
        except (urllib.error.URLError, OSError, zipfile.BadZipFile, KeyError) as e:
            res.note += f"{name}: недоступен ({e}); "
    # Выводы «бандла нет в релизе» допустимы только когда прочитаны ОБА индекса.
    res.metadata_ok = all(ok.values()) and bool(arts)
    res.release_bundles = (set(arts) | units) if res.metadata_ok else set()
    if not arts:
        res.note += "список артефактов релиза недоступен - бандлы не скачаны. "
        res.unknown.extend((bid, "метаданные релиза недоступны: бандл не скачан") for bid in sorted(needed))
        return plugins, res
    for bid in sorted(needed):
        if bid not in arts:
            res.unknown.append((bid, "нет в artifacts.xml релиза"))
            continue
        version, sha = arts[bid]
        if not _safe_part(bid) or not _safe_part(version):
            res.unknown.append((bid, "идентификатор или версия с недопустимыми символами"))
            continue
        if not sha:
            res.unknown.append((bid, "в метаданных нет SHA-512: бандл не принят"))
            continue
        dest = plugins / f"{bid}_{version}.jar"
        if dest.exists():
            try:
                cached_ok = hashlib.sha512(dest.read_bytes()).hexdigest() == sha
                if cached_ok:
                    res.downloaded.append(dest.name)
                    continue
                dest.unlink()  # кэш не сошёлся с суммой: качаем заново
            except OSError as e:
                res.unknown.append((bid, f"файл кэша не прочитан или не удалён: {e}"))
                continue
        try:
            with opener(f"{base}/{release}/plugins/{bid}_{version}.jar") as r:
                data = r.read()
        except urllib.error.HTTPError as e:
            res.unknown.append((bid, f"HTTP {e.code}"))
            continue
        except (urllib.error.URLError, OSError) as e:
            res.unknown.append((bid, f"сеть: {e}"))
            continue
        if hashlib.sha512(data).hexdigest() != sha:
            res.unknown.append((bid, "контрольная сумма не совпала"))
            continue
        try:
            _atomic_write(dest, data)
        except OSError as e:
            res.unknown.append((bid, f"не записан файл: {e}"))
            continue
        res.downloaded.append(dest.name)
    return plugins, res


# ---------------------------------------------------------------- отчёт

def render(rows: list[Row], title: str, unreg: list[tuple[str, str]], extra: str = "") -> str:
    buf = io.StringIO()
    count = lambda s: sum(1 for r in rows if r.status == s)  # noqa: E731
    breaks = [r for r in rows if r.real_break]
    closed = [r for r in rows if r.status in (MISSING_TYPE, MISSING_METHOD) and r.ref.closed and not r.real_break]
    unknown = [r for r in rows if r.status == UNKNOWN]
    buf.write(f"== {title}\n")
    buf.write(f"проверено: {len(rows)}; OK: {count(OK)}; нет типа: {count(MISSING_TYPE)}; нет метода: "
              f"{count(MISSING_METHOD)}; неизвестно: {len(unknown)}\n")
    if extra:
        buf.write(extra + "\n")
    buf.write(f"\nНАСТОЯЩИЕ ПОЛОМКИ (импорт, не закрыт рефлексией и не ленивый): {len(breaks)}\n")
    for r in breaks:
        buf.write(f"  {r.status:15} {r.ref.owner}{'#' + r.ref.member if r.ref.member else ''}  [{r.ref.where}] {r.detail}\n")
    buf.write(f"\nЗАКРЫТО РЕФЛЕКСИЕЙ / ЛЕНИВОЙ ЗАГРУЗКОЙ (нехватка есть, поломки нет): {len(closed)}\n")
    for r in closed:
        buf.write(f"  {r.status:15} {'lazy' if r.ref.guarded else r.ref.kind} {r.ref.owner}{'#' + r.ref.member if r.ref.member else ''}  {r.detail}\n")
    buf.write(f"\nНЕИЗВЕСТНО (не доказано ни «есть», ни «нет»): {len(unknown)}\n")
    for r in unknown:
        buf.write(f"  {r.ref.kind:7} {r.ref.owner}{'#' + r.ref.member if r.ref.member else ''}  {r.detail}\n")
    if unreg:
        buf.write(f"\nПРОПУСК РЕЕСТРА (FQN-литерал в коде, нет в импортах и реестре): {len(unreg)}\n")
        for lit, f in unreg:
            buf.write(f"  {lit}  [{f}]\n")
    return buf.getvalue()


def rows_json(rows: list[Row]) -> list[dict]:
    return [{"kind": r.ref.kind, "owner": r.ref.owner, "member": r.ref.member, "status": r.status,
             "reflective": r.ref.reflective, "guarded": r.ref.guarded, "real_break": r.real_break, "detail": r.detail} for r in rows]


# ---------------------------------------------------------------- main

def main(argv=None) -> int:
    for stream in (sys.stdout, sys.stderr):
        try:
            stream.reconfigure(encoding="utf-8")
        except (AttributeError, ValueError):
            pass
    ap = argparse.ArgumentParser(description="Перепись API EDT против пула бандлов")
    ap.add_argument("--pool", help="каталог plugins проверяемой ветки EDT")
    ap.add_argument("--online", metavar="РЕЛИЗ", help="скачать нужные бандлы релиза (например 2026.2) в --cache")
    ap.add_argument("--cache", help="каталог для --online (бандлы в <cache>/<релиз>/plugins)")
    ap.add_argument("--baseline", help="эталонный пул (2026.1): по нему определяется, какой бандл несёт класс")
    ap.add_argument("--repo", default=str(Path(__file__).resolve().parent.parent), help="корень репозитория")
    ap.add_argument("--registry", help="файл реестра рефлексии (по умолчанию scripts/edt-reflection-registry.txt)")
    ap.add_argument("--javap", help="путь к javap")
    ap.add_argument("--json", dest="json_out", help="записать результат в JSON-файл")
    ap.add_argument("--base-url", default=ONLINE_BASE)
    ap.add_argument("--sites", help="файл ратчета мест рефлексии (по умолчанию scripts/edt-reflection-sites.txt)")
    ap.add_argument("--write-sites", action="store_true", help="перезаписать файл ратчета текущими числами и выйти")
    ap.add_argument("--list-sites", action="store_true", help="перечислить все места рефлексии с позицией и выйти")
    args = ap.parse_args(argv)
    modal = args.write_sites or args.list_sites
    if not modal and bool(args.pool) == bool(args.online):
        ap.error("нужен ровно один из --pool / --online")
    if args.online and not args.cache:
        ap.error("--online требует --cache")

    repo = Path(args.repo)
    bundles_dir = repo / "bundles"
    if not bundles_dir.is_dir():
        print(f"нет каталога {bundles_dir}: проверять нечего (отказ, не «чисто»)", file=sys.stderr)
        return 2
    src_roots = sorted(p / "src" for p in bundles_dir.iterdir() if (p / "src").is_dir())
    sites_path = Path(args.sites) if args.sites else repo / "scripts" / "edt-reflection-sites.txt"
    java_count = sum(1 for _ in iter_java(src_roots))
    if java_count == 0:
        print("не найдено ни одного .java в bundles/*/src: проверять нечего (отказ, не «чисто»)", file=sys.stderr)
        return 2
    sites = collect_sites(src_roots)
    if args.list_sites:
        for st in sites:
            print(f"{st.file}:{st.line}  {st.call}  {'литерал' if st.literal else 'ПЕРЕМЕННАЯ'}  {st.text}")
        print(f"всего: {len(sites)}; имя из переменной: {sum(1 for st in sites if not st.literal)}")
        return 0
    if args.write_sites:
        sites_path.write_text(format_sites_file(sites_summary(sites)), encoding="utf-8", newline="\n")
        print(f"записано: {sites_path}")
        return 0
    registry_path = Path(args.registry) if args.registry else repo / "scripts" / "edt-reflection-registry.txt"
    try:
        reg = parse_registry(registry_path.read_text(encoding="utf-8"))
    except (OSError, ValueError) as e:
        print(f"реестр: {e}", file=sys.stderr)
        return 2
    raw_imports = collect_imports(src_roots)
    if not raw_imports:
        print("не найдено ни одного import EDT API (com._1c / com.e1c): проверять нечего (отказ, не «чисто»)",
              file=sys.stderr)
        return 2
    imports = apply_lazy(raw_imports, reg)
    refs = imports + reg.refs

    baseline_cb: dict[str, str] = {}
    if args.baseline:
        try:
            baseline_cb = load_pool(args.baseline).class_bundle
        except FileNotFoundError as e:
            print(e, file=sys.stderr)
            return 2

    javap = find_javap(args.javap)
    if javap is None:
        print("javap не найден (--javap, E:\\Tools\\jdk-25, JAVA_HOME или PATH)", file=sys.stderr)
        return 2

    release_bundles = None
    extra = ""
    title = args.pool or ""
    if args.online:
        needed = set()
        for r in refs:
            if r.kind == "bundle":
                needed.add(r.owner)
                continue
            owner = r.owner[:-2] if r.owner.endswith(".*") else r.owner
            if r.kind == "dyn":
                needed |= {b for c, b in baseline_cb.items() if c.rpartition(".")[0] == owner}
            else:
                b = baseline_cb.get(resolve_class(owner, baseline_cb) or "")
                if b:
                    needed.add(b)
        plugins, fetched = fetch_release(args.online, Path(args.cache), needed, args.base_url)
        args.pool = str(plugins)
        title = f"релиз {args.online}"
        release_bundles = fetched.release_bundles if fetched.metadata_ok else None
        extra = (f"скачано бандлов: {len(fetched.downloaded)} из {len(needed)} нужных; не получено: "
                 f"{len(fetched.unknown)}; метаданные: {'есть' if fetched.metadata_ok else 'НЕТ'}. {fetched.note}")
        for bid, why in fetched.unknown:
            extra += f"\n  не получен {bid}: {why}"
    pool = load_pool(args.pool)
    if not pool.classes:
        print(f"пул {args.pool} пуст: проверять нечего (это отказ, не «чисто»)", file=sys.stderr)
        return 2

    cache: dict[tuple, str | None] = {}

    def javap_fn(container, classes):
        key = (container, tuple(classes))
        if key not in cache:
            cache[key] = javap_members(javap, container, classes)
        return cache[key]

    rows = analyze(refs, pool, javap_fn, baseline_cb, release_bundles)
    unreg = unregistered_literals(collect_literals(src_roots), imports, reg)
    problems: list[str] = []
    unused = unused_registry_entries(reg, src_roots)
    for item in unused:
        problems.append(f"запись реестра нигде не используется: {item}")
    try:
        recorded = parse_sites_file(sites_path.read_text(encoding="utf-8"))
    except (OSError, ValueError) as e:
        problems.append(f"файл ратчета {sites_path} не прочитан: {e}")
        recorded = None
    site_warnings: list[str] = []
    if recorded is not None:
        errs, site_warnings = ratchet(sites_summary(sites), recorded)
        problems += [f"рост числа мест рефлексии: {e}" for e in errs]
    covers = (f"мест рефлексии в коде: {len(sites)} (имя из переменной: {sum(1 for st in sites if not st.literal)}); "
              "покрытие ЧАСТИЧНОЕ: имя из переменной реестром не проверяется, только считается ратчетом")
    print(render(rows, title or args.pool, unreg, (extra + "\n" + covers).strip()))
    for w in site_warnings:
        print("предупреждение ратчета: " + w)
    for pr in problems:
        print("ОШИБКА: " + pr)
    if args.json_out:
        Path(args.json_out).write_text(json.dumps({"pool": args.pool, "rows": rows_json(rows), "unregistered": unreg},
                                                  ensure_ascii=False, indent=1), encoding="utf-8")
    if any(r.real_break for r in rows) or problems:
        return 1
    # UNKNOWN (сбой javap, недокачка, 404) не выдаётся за чистый результат: отдельный код.
    unknown_fetch = bool(args.online) and bool(fetched.unknown)
    return 3 if unknown_fetch or any(r.status == UNKNOWN for r in rows) else 0


if __name__ == "__main__":
    sys.exit(main())
