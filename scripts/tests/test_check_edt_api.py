"""Тесты scripts/check-edt-api.py (python -I -m pytest scripts/tests или python -I -m unittest discover)."""
import importlib.util
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

_SPEC = importlib.util.spec_from_file_location(
    "check_edt_api", Path(__file__).resolve().parent.parent / "check-edt-api.py")
api = importlib.util.module_from_spec(_SPEC)
sys.modules["check_edt_api"] = api
_SPEC.loader.exec_module(api)

SVC = "com._1c.g5.v8.dt.platform.services.core.infobases.sync.IInfobaseSynchronizationManager"


def pool_with(classes_by_bundle):
    pool = api.Pool()
    for bundle, classes in classes_by_bundle.items():
        pool.bundles.add(bundle)
        for c in classes:
            pool.add_class(c, "/fake/" + bundle + ".jar", bundle)
    return pool


JAVAP_SVC = "public interface X {\n  public abstract boolean isConnected(a.B);\n}\n"


def javap_returning(text):
    return lambda container, classes: text


class StrictInternal(unittest.TestCase):
    """Внутренний член с фолбэком: переименование не должно молча давать «API нет»."""

    JAVAP = "class D {\n  private final java.lang.Object lock;\n  private a.B calc(a.C);\n}\n"

    def check(self, kind, member):
        pool = pool_with({"svc": ["x.D"]})
        (row,) = api.analyze([api.Ref(kind, "x.D", member, "реестр:1")], pool, javap_returning(self.JAVAP))
        return row

    def test_renamedField_isBreak(self):
        row = self.check("field", "lockRenamed")
        self.assertEqual(api.MISSING_METHOD, row.status)
        self.assertTrue(row.real_break)

    def test_field_mustBeField_notMethod(self):
        self.assertTrue(self.check("field", "calc").real_break)
        self.assertEqual(api.OK, self.check("field", "lock").status)

    def test_internalMethod(self):
        self.assertEqual(api.OK, self.check("internal", "calc").status)
        self.assertTrue(self.check("internal", "calcRenamed").real_break)

    def test_plainMethod_staysClosed(self):
        self.assertFalse(self.check("method", "calcRenamed").real_break)

    def test_oldBranch_noClass_notBreak(self):
        pool = pool_with({"other": ["y.Z"]})
        (row,) = api.analyze([api.Ref("field", "x.D", "lock", "реестр:1")], pool, javap_returning(self.JAVAP))
        self.assertFalse(row.real_break)

    def test_directivesParsed(self):
        reg = api.parse_registry("field x.D#lock\ninternal x.D#calc\n")
        self.assertEqual(["field", "internal"], [r.kind for r in reg.refs])


class MissingMethod(unittest.TestCase):
    def test_missingMethod_reported(self):
        pool = pool_with({"svc": [SVC]})
        ref = api.Ref("import", SVC, "updateInfobase", "T.java")
        (row,) = api.analyze([ref], pool, javap_returning(JAVAP_SVC))
        self.assertEqual(api.MISSING_METHOD, row.status)
        self.assertTrue(row.real_break)

    def test_presentMethod_ok(self):
        pool = pool_with({"svc": [SVC]})
        (row,) = api.analyze([api.Ref("import", SVC, "isConnected")], pool, javap_returning(JAVAP_SVC))
        self.assertEqual(api.OK, row.status)

    def test_missingImportedType_isBreakWhenBundlePresent(self):
        pool = pool_with({"svc": ["com._1c.g5.v8.dt.platform.services.core.infobases.sync.Other"]})
        (row,) = api.analyze([api.Ref("import", SVC)], pool, javap_returning(JAVAP_SVC),
                             {SVC: "svc"})
        self.assertEqual(api.MISSING_TYPE, row.status)
        self.assertTrue(row.real_break)

    def test_emptyJavap_isRefusalNotClean(self):
        pool = pool_with({"svc": [SVC]})
        (row,) = api.analyze([api.Ref("import", SVC, "isConnected")], pool, javap_returning(None))
        self.assertEqual(api.UNKNOWN, row.status)
        self.assertFalse(row.real_break)

    def test_nestedClassResolved(self):
        pool = pool_with({"b": ["a.b.Outer$Inner"]})
        self.assertEqual("a.b.Outer$Inner", api.resolve_class("a.b.Outer.Inner", pool))


class ReflectionRegistered(unittest.TestCase):
    def test_reflectionRegistered_notAnError(self):
        pool = pool_with({"svc": [SVC]})
        ref = api.Ref("method", SVC, "updateInfobase", "реестр:1")
        (row,) = api.analyze([ref], pool, javap_returning(JAVAP_SVC))
        self.assertEqual(api.MISSING_METHOD, row.status)
        self.assertTrue(row.ref.reflective)
        self.assertFalse(row.real_break)

    def test_reflectiveClassMissing_notAnError(self):
        pool = pool_with({"b": ["x.Y"]})
        ref = api.Ref("class", "x.Gone")
        (row,) = api.analyze([ref], pool, javap_returning(None), {"x.Gone": "b"})
        self.assertEqual(api.MISSING_TYPE, row.status)
        self.assertFalse(row.real_break)

    def test_dynPackage_nameAnywhereInPackage(self):
        pool = pool_with({"m": ["p.q.A", "p.q.B"]})
        text = "public interface p.q.A {\n  java.lang.String getName();\n}\n"
        rows = api.analyze([api.Ref("dyn", "p.q.*", "getName"), api.Ref("dyn", "p.q.*", "getNope")], pool,
                           javap_returning(text))
        self.assertEqual([api.OK, api.MISSING_METHOD], [r.status for r in rows])
        self.assertFalse(any(r.real_break for r in rows))

    def test_registryParsing(self):
        reg = api.parse_registry(
            "# комментарий\nclass a.B\nmethod a.B#m  комментарий\ndyn p.*#getX\nbundle b.c\nid some.Id\n")
        self.assertEqual(["class", "method", "dyn", "bundle"], [r.kind for r in reg.refs])
        self.assertEqual("m", reg.refs[1].member)
        self.assertIn("some.Id", reg.ids)
        with self.assertRaises(ValueError):
            api.parse_registry("unknown x\n")
        with self.assertRaises(ValueError):
            api.parse_registry("method a.B\n")

    def test_unregisteredLiteralReported(self):
        reg = api.parse_registry("class a.B\nid c.D\n")
        imports = [api.Ref("import", "e.F")]
        lits = {"a.B": "x", "c.D": "x", "e.F": "x", "g.H": "x.java"}
        self.assertEqual([("g.H", "x.java")], api.unregistered_literals(lits, imports, reg))


class LazyGuarded(unittest.TestCase):
    def test_lazyOnlyImport_notAnError(self):
        reg = api.parse_registry("lazy L.java\n")
        imports = api.apply_lazy([api.Ref("import", SVC, None, "L.java"), api.Ref("import", "x.Y", None, "L.java, M.java")], reg)
        self.assertEqual([True, False], [r.guarded for r in imports])
        pool = pool_with({"svc": ["com._1c.g5.v8.dt.platform.services.core.infobases.sync.Other"]})
        rows = api.analyze(imports, pool, javap_returning(None), {SVC: "svc", "x.Y": "svc"})
        self.assertEqual([api.MISSING_TYPE, api.MISSING_TYPE], [r.status for r in rows])
        self.assertEqual([False, True], [r.real_break for r in rows])


class UndownloadedBundle(unittest.TestCase):
    """Урок ai-edt PR 23: 404/нескачанный бандл - «неизвестно», а не «удалено»."""

    def test_undownloadedBundle_isUnknownNotRemoved(self):
        pool = pool_with({"other": ["z.Z"]})
        ref = api.Ref("import", SVC)
        (row,) = api.analyze([ref], pool, javap_returning(None), {SVC: "svc"}, release_bundles={"svc", "other"})
        self.assertEqual(api.UNKNOWN, row.status)
        self.assertFalse(row.real_break)

    def test_bundleAbsentFromReleaseMetadata_isMissing(self):
        pool = pool_with({"other": ["z.Z"]})
        (row,) = api.analyze([api.Ref("import", SVC)], pool, javap_returning(None), {SVC: "svc"},
                             release_bundles={"other"})
        self.assertEqual(api.MISSING_TYPE, row.status)

    def test_noBaseline_unknownPackageIsUnknown(self):
        pool = pool_with({"other": ["z.Z"]})
        (row,) = api.analyze([api.Ref("import", "q.W")], pool, javap_returning(None))
        self.assertEqual(api.UNKNOWN, row.status)

    def test_fetch404_isUnknown(self):
        import io
        import urllib.error

        content = io.BytesIO()
        with zipfile.ZipFile(content, "w") as z:
            z.writestr("artifacts.xml",
                       "<artifact classifier='osgi.bundle' id='svc' version='1.0'><properties>"
                       "<property name='download.checksum.sha-512' value='ab'/></properties></artifact>")
        meta = io.BytesIO()
        with zipfile.ZipFile(meta, "w") as z:
            z.writestr("content.xml", "<unit id='svc' version='1'/>")

        def opener(url, timeout=0):
            if url.endswith("artifacts.jar"):
                return io.BytesIO(content.getvalue())
            if url.endswith("content.jar"):
                return io.BytesIO(meta.getvalue())
            raise urllib.error.HTTPError(url, 404, "nf", {}, None)

        with tempfile.TemporaryDirectory() as tmp:
            _, res = api.fetch_release("9.9", Path(tmp), {"svc", "ghost"}, "http://x", opener)
        reasons = dict(res.unknown)
        self.assertEqual("HTTP 404", reasons["svc"])
        self.assertIn("ghost", reasons)
        self.assertEqual([], res.downloaded)


class SourceScan(unittest.TestCase):
    def test_bundleIdKeepsUnderscoreInName(self):
        self.assertEqual("com._1c.g5.v8.dt.core", api.bundle_id("com._1c.g5.v8.dt.core_27.0.2.v202607090722.jar"))
        self.assertEqual("org.x", api.bundle_id("org.x_1.0.0"))


    def test_importsAndLiterals(self):
        with tempfile.TemporaryDirectory() as tmp:
            src = Path(tmp) / "b" / "src"
            src.mkdir(parents=True)
            (src / "A.java").write_text(
                'import com._1c.g5.v8.dt.core.Foo;\nimport static com.e1c.x.Y.Z;\nimport java.util.List;\n'
                'import com._1c.p.*;\nclass A { String s = "com.e1c.g5.dt.applications.IApplicationManager"; }\n',
                encoding="utf-8")
            imps = api.collect_imports([src])
            self.assertEqual({("com._1c.g5.v8.dt.core.Foo", None), ("com.e1c.x.Y", "Z"), ("com._1c.p.*", None)},
                             {(r.owner, r.member) for r in imps})
            self.assertIn("com.e1c.g5.dt.applications.IApplicationManager", api.collect_literals([src]))

    def test_loadPoolFromJar(self):
        with tempfile.TemporaryDirectory() as tmp:
            jar = Path(tmp) / "com.x.y_1.0.0.jar"
            with zipfile.ZipFile(jar, "w") as z:
                z.writestr("com/x/y/C.class", b"")
                z.writestr("com/x/y/C$D.class", b"")
            pool = api.load_pool(tmp)
            self.assertIn("com.x.y", pool.bundles)
            self.assertIn("com.x.y.C$D", pool.classes)
            self.assertEqual({"C"}, pool.packages["com.x.y"])


class Review1(unittest.TestCase):
    def _repo(self, tmp, body, bundle="b"):
        src = Path(tmp) / "bundles" / bundle / "src"
        src.mkdir(parents=True)
        (src / "A.java").write_text(body, encoding="utf-8")
        return src

    def test_sitesCollected_literalAndVariable(self):
        with tempfile.TemporaryDirectory() as tmp:
            src = self._repo(tmp, 'class A { void f(Object o, String n) throws Exception {\n'
                                  'o.getClass().getMethod("getName");\n o.getClass().getMethod(n);\n'
                                  ' Class.forName(n);\n // getMethod("x")\n } }\n')
            sites = api.collect_sites([src])
            self.assertEqual([True, False, False], [s.literal for s in sites])
            self.assertEqual(3, api.sites_summary(sites)["total"])
            self.assertEqual(2, api.sites_summary(sites)["variable"])

    def test_ratchet_growthFails_shrinkWarns(self):
        errors, warnings = api.ratchet({"total": 4, "f": 4}, {"total": 3, "f": 3})
        self.assertEqual(2, len(errors))
        errors, warnings = api.ratchet({"total": 2, "f": 2}, {"total": 3, "f": 3})
        self.assertEqual([], errors)
        self.assertEqual(2, len(warnings))

    def test_sitesFileRoundTrip(self):
        summary = {"total": 3, "variable": 1, "x/y.java": 2}
        self.assertEqual(summary, api.parse_sites_file(api.format_sites_file(summary)))

    def test_unusedRegistryEntryFails(self):
        with tempfile.TemporaryDirectory() as tmp:
            src = self._repo(tmp, 'class A { String s = "getName"; String c = "a.b.Used"; }\n')
            reg = api.parse_registry("method a.B#getName\nmethod a.B#getGone\nclass a.b.Used\nclass a.b.Gone\n"
                                     "lazy A.java\nlazy Missing.java\n")
            self.assertEqual({"method a.B#getGone", "class a.b.Gone", "lazy Missing.java"},
                             set(api.unused_registry_entries(reg, [src])))

    def test_targetInRootPathDoesNotHideSources(self):
        with tempfile.TemporaryDirectory() as tmp:
            src = Path(tmp) / "target" / "bundles" / "b" / "src"
            src.mkdir(parents=True)
            (src / "A.java").write_text("class A {}\n", encoding="utf-8")
            (src / "target").mkdir()
            (src / "target" / "B.java").write_text("class B {}\n", encoding="utf-8")
            self.assertEqual(["A.java"], [j.name for j in api.iter_java([src])])

    def _opener(self, files):
        import io
        import urllib.error

        def opener(url, timeout=0):
            for suffix, data in files.items():
                if url.endswith(suffix):
                    return io.BytesIO(data)
            raise urllib.error.HTTPError(url, 404, "nf", {}, None)
        return opener

    def _jar(self, name, xml):
        import io
        buf = io.BytesIO()
        with zipfile.ZipFile(buf, "w") as z:
            z.writestr(name, xml)
        return buf.getvalue()

    def _artifacts(self, bid, version, sha):
        prop = f"<property name='download.checksum.sha-512' value='{sha}'/>" if sha else ""
        return self._jar("artifacts.xml", f"<artifact classifier='osgi.bundle' id='{bid}' version='{version}'>"
                                          f"<properties>{prop}</properties></artifact>")

    def test_fetch_indexNotTakenFromCache_andBadSumRedownloaded(self):
        import hashlib
        good = b"jar-bytes"
        sha = hashlib.sha512(good).hexdigest()
        files = {"artifacts.jar": self._artifacts("svc", "1.0", sha),
                 "content.jar": self._jar("content.xml", "<unit id='svc' version='1'/>"),
                 "plugins/svc_1.0.jar": good}
        with tempfile.TemporaryDirectory() as tmp:
            rel = Path(tmp) / "9.9"
            rel.mkdir()
            (rel / "artifacts.jar").write_bytes(b"stale garbage")
            (rel / "plugins").mkdir()
            (rel / "plugins" / "svc_1.0.jar").write_bytes(b"tampered")
            plugins, res = api.fetch_release("9.9", Path(tmp), {"svc"}, "http://x", self._opener(files))
            self.assertTrue(res.metadata_ok)
            self.assertEqual(["svc_1.0.jar"], res.downloaded)
            self.assertEqual(good, (plugins / "svc_1.0.jar").read_bytes())
            self.assertFalse(list(rel.rglob("*.part")))

    def test_fetch_contentFailure_noMetadata(self):
        files = {"artifacts.jar": self._artifacts("svc", "1.0", "ab")}
        with tempfile.TemporaryDirectory() as tmp:
            _, res = api.fetch_release("9.9", Path(tmp), set(), "http://x", self._opener(files))
            self.assertFalse(res.metadata_ok)
            self.assertEqual(set(), res.release_bundles)

    def test_fetch_emptyArtifacts_noMetadataSoUnknownNotMissing(self):
        files = {"artifacts.jar": self._jar("artifacts.xml", "<artifacts/>"),
                 "content.jar": self._jar("content.xml", "<unit id='other' version='1'/>")}
        with tempfile.TemporaryDirectory() as tmp:
            _, res = api.fetch_release("9.9", Path(tmp), {"svc"}, "http://x", self._opener(files))
        self.assertFalse(res.metadata_ok)
        self.assertEqual(set(), res.release_bundles)
        pool = pool_with({"o": ["z.Z"]})
        (row,) = api.analyze([api.Ref("import", SVC)], pool, javap_returning(None), {SVC: "svc"},
                             release_bundles=res.release_bundles if res.metadata_ok else None)
        self.assertEqual(api.UNKNOWN, row.status)

    def test_main_metadataUnavailable_exitCode3(self):
        import contextlib
        import io
        if api.find_javap() is None:
            self.skipTest("javap не найден")
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            src = tmp / "repo" / "bundles" / "b" / "src"
            src.mkdir(parents=True)
            (src / "A.java").write_text("import com._1c.x.Y;\nclass A {}\n", encoding="utf-8")
            (tmp / "reg.txt").write_text("# пусто\n", encoding="utf-8")
            base = tmp / "base"
            base.mkdir()
            with zipfile.ZipFile(base / "com._1c.x_1.0.0.jar", "w") as z:
                z.writestr("com/_1c/x/Y.class", b"")
            stale = tmp / "cache" / "9.9" / "plugins"
            stale.mkdir(parents=True)
            with zipfile.ZipFile(stale / "other_1.0.0.jar", "w") as z:
                z.writestr("z/Z.class", b"")
            common = ["--repo", str(tmp / "repo"), "--registry", str(tmp / "reg.txt"),
                      "--sites", str(tmp / "sites.txt")]
            with contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(0, api.main(common + ["--write-sites"]))
                out = io.StringIO()
                with contextlib.redirect_stdout(out):
                    code = api.main(common + ["--online", "9.9", "--cache", str(tmp / "cache"),
                                              "--baseline", str(base), "--base-url", "http://127.0.0.1:9"])
            self.assertEqual(3, code)

    def test_fetch_metadataUnavailable_everyNeededBundleUnknown(self):
        with tempfile.TemporaryDirectory() as tmp:
            _, res = api.fetch_release("9.9", Path(tmp), {"a", "b"}, "http://x", self._opener({}))
        self.assertEqual({"a", "b"}, {b for b, _ in res.unknown})

    def test_safePart_fullmatchRejectsTrailingNewline(self):
        self.assertFalse(api._safe_part("1.0\n"))
        self.assertTrue(api._safe_part("1.0.v2026"))

    def test_fetch_unsafeVersionAndMissingSum_areUnknown(self):
        import hashlib
        files = {"artifacts.jar": self._jar(
                     "artifacts.xml",
                     "<artifact classifier='osgi.bundle' id='evil' version='1.0/../../x'><properties/></artifact>"
                     "<artifact classifier='osgi.bundle' id='nosum' version='1.0'><properties/></artifact>"),
                 "content.jar": self._jar("content.xml", ""),
                 "plugins/nosum_1.0.jar": b"x"}
        with tempfile.TemporaryDirectory() as tmp:
            plugins, res = api.fetch_release("9.9", Path(tmp), {"evil", "nosum"}, "http://x", self._opener(files))
            self.assertEqual([], res.downloaded)
            self.assertEqual({"evil", "nosum"}, {b for b, _ in res.unknown})
            self.assertEqual([], list(plugins.iterdir()))


if __name__ == "__main__":
    unittest.main()
