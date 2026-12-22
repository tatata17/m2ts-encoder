"""プラグインの更新(「ツール」→「プラグインを更新...」)。インターネットには出ない(取得の部分を、にせものに差しかえる)"""
import hashlib
import json
import os
import unittest
from unittest import mock

from support import m, Case

GOOD = b'# test plugin\nPLUGIN_API_VERSION = 1\nPLUGIN_VERSION = "2026.12.01.2"\n\n\ndef register(host):\n    pass\n'


def entry(name="a_plugin.py", data=GOOD, version="2026.12.01.2"):
    return {"file": name, "sha256": hashlib.sha256(data).hexdigest(), "version": version, "title": "テスト", "notes": ""}


class Manifest(Case):
    def parse(self, plugins):
        return m.parse_plugin_manifest(json.dumps({"plugins": plugins}).encode("utf-8"))

    def test_good_entries_are_read(self):
        result = self.parse([dict(entry(), notes="メモ"), entry("b-2.py")])
        self.assertEqual([e["file"] for e in result], ["a_plugin.py", "b-2.py"])
        self.assertEqual(result[0]["notes"], "メモ")

    def test_dangerous_or_broken_entries_are_dropped(self):
        """フォルダをさかのぼる名前・.py 以外・版や SHA-256 がおかしい項目は、無かったことにする"""
        bad = [dict(entry(), file="../evil.py"), dict(entry(), file="sub/x.py"), dict(entry(), file="C:\\\\x.py"),
               dict(entry(), file="x.pyw"), dict(entry(), file=".py"), dict(entry(), version="最新"),
               dict(entry(), sha256="abc"), "文字列", 3, None]
        self.assertEqual([e["file"] for e in self.parse(bad + [entry()])], ["a_plugin.py"])

    def test_feature_that_moved_into_the_app_is_not_listed(self):
        self.assertEqual([e["file"] for e in self.parse([entry("plugin_updater.py"), entry()])], ["a_plugin.py"])

    def test_unreadable_manifest_is_an_error(self):
        for raw in (b"not json", b"{}", b'{"plugins": []}', b'{"plugins": "x"}', json.dumps({"plugins": [3]}).encode()):
            with self.subTest(raw=raw):
                with self.assertRaises(m.PluginUpdateError):
                    m.parse_plugin_manifest(raw)

    def test_source_is_pinned_to_one_commit(self):
        """一覧とプラグインを、同じコミットから取る(公開した直後に、一覧と中身が食い違わないように)"""
        sha = "0123456789abcdef0123456789abcdef01234567"
        seen = []

        def get(url, timeout=15.0):
            seen.append(url)
            if url == m.PLUGIN_REPO_COMMIT_API:
                return json.dumps({"sha": sha}).encode()
            return json.dumps({"plugins": [entry()]}).encode()
        self.patch("_http_get", get)
        base, entries = m.fetch_plugin_manifest()
        self.assertEqual(base, m.PLUGIN_REPO_BASE_URL.replace("/main/", f"/{sha}/"))
        self.assertTrue(seen[1].startswith(base + "plugins.json"))
        self.assertEqual(len(entries), 1)

    def test_source_falls_back_to_main(self):
        def get(url, timeout=15.0):
            if url == m.PLUGIN_REPO_COMMIT_API:
                raise OSError("API に届かない")
            return json.dumps({"plugins": [entry()]}).encode()
        self.patch("_http_get", get)
        self.assertEqual(m.fetch_plugin_manifest()[0], m.PLUGIN_REPO_BASE_URL)

    def test_network_error_is_reported(self):
        def get(url, timeout=15.0):
            raise OSError("つながらない")
        self.patch("_http_get", get)
        with self.assertRaisesRegex(m.PluginUpdateError, "取得できませんでした"):
            m.fetch_plugin_manifest()


class State(Case):
    def state(self, data):
        if data is not None:
            self.write("a_plugin.py", data)
        return m.plugin_installed_state(self.dir, entry())

    def test_missing(self):
        self.assertEqual(self.state(None), ("missing", ""))

    def test_same(self):
        self.assertEqual(self.state(GOOD), ("same", "2026.12.01.2"))

    def test_same_even_with_crlf(self):
        self.assertEqual(self.state(GOOD.replace(b"\n", b"\r\n"))[0], "same")

    def test_older_version_needs_update(self):
        self.assertEqual(self.state(GOOD.replace(b"2026.12.01.2", b"2026.11.30.9")), ("update", "2026.11.30.9"))

    def test_file_without_version_line_needs_update(self):
        self.assertEqual(self.state(b"PLUGIN_API_VERSION = 1\ndef register(host):\n    pass\n"), ("update", ""))

    def test_local_edit_with_same_version_is_not_called_an_update(self):
        self.assertEqual(self.state(GOOD + b"# my edit\n"), ("differs", "2026.12.01.2"))

    def test_newer_local_version_is_not_called_an_update(self):
        self.assertEqual(self.state(GOOD.replace(b"2026.12.01.2", b"2027.01.01.1"))[0], "differs")


class Install(Case):
    def install(self, served, ent=None):
        self.patch("_http_get", lambda url, timeout=15.0: served)
        self.logs = []
        return m.install_plugin_file(self.dir, ent or entry(), "http://example.invalid/", log=self.logs.append)

    def test_new_plugin_is_installed(self):
        target = self.install(GOOD)
        self.assertEqual(self.tree(), ["a_plugin.py"])
        with open(target, "rb") as f:
            self.assertEqual(f.read(), GOOD)

    def test_crlf_download_is_saved_as_lf(self):
        self.install(GOOD.replace(b"\n", b"\r\n"))
        with open(os.path.join(self.dir, "a_plugin.py"), "rb") as f:
            self.assertEqual(f.read(), GOOD)

    def test_previous_file_is_kept_as_bak(self):
        self.write("a_plugin.py", b"old one")
        self.write("other_plugin.py", b"untouched")
        self.install(GOOD)
        self.assertEqual(self.tree(), ["a_plugin.py", "a_plugin.py.bak", "other_plugin.py"])
        with open(os.path.join(self.dir, "a_plugin.py.bak"), "rb") as f:
            self.assertEqual(f.read(), b"old one")
        with open(os.path.join(self.dir, "other_plugin.py"), "rb") as f:
            self.assertEqual(f.read(), b"untouched")          # 一覧に無いファイルには、さわらない

    def expect_rejected(self, served, pattern, ent=None):
        self.write("a_plugin.py", b"old one")
        with self.assertRaisesRegex(m.PluginUpdateError, pattern):
            self.install(served, ent)
        self.assertEqual(self.tree(), ["a_plugin.py"])        # 作りかけも .bak も残さない
        with open(os.path.join(self.dir, "a_plugin.py"), "rb") as f:
            self.assertEqual(f.read(), b"old one")            # 入っていたものは、そのまま

    def test_wrong_sha256_is_rejected(self):
        self.expect_rejected(GOOD + b"# tampered\n", "SHA-256")

    def test_too_large_file_is_rejected(self):
        self.expect_rejected(b"x" * (m.PLUGIN_MAX_BYTES + 1), "大きすぎます")

    def test_syntax_error_is_rejected(self):
        bad = b"PLUGIN_API_VERSION = 1\ndef register(:\n"
        self.expect_rejected(bad, "Python として読めません", entry(data=bad))

    def test_file_that_is_not_a_plugin_is_rejected(self):
        bad = b"print('hello')\n"
        self.expect_rejected(bad, "プラグインの形", entry(data=bad))

    def test_bad_file_name_is_rejected_even_if_it_reaches_install(self):
        with self.assertRaisesRegex(m.PluginUpdateError, "ファイル名"):
            self.install(GOOD, dict(entry(), file="../evil.py"))
        self.assertEqual(self.tree(), [])

    def test_download_error_is_reported(self):
        def get(url, timeout=15.0):
            raise OSError("つながらない")
        self.patch("_http_get", get)
        with self.assertRaisesRegex(m.PluginUpdateError, "ダウンロードできませんでした"):
            m.install_plugin_file(self.dir, entry(), "http://example.invalid/")

    def test_failed_swap_puts_the_old_plugin_back(self):
        """入れかえの途中で失敗しても、前の版が使えるまま残る(プラグインが消えない)"""
        self.write("a_plugin.py", b"old")
        self.patch("_http_get", lambda url, timeout=15.0: GOOD)
        real = os.replace

        def replace(src, dst):
            if src.endswith(".part"):
                raise PermissionError("使用中")
            return real(src, dst)
        with mock.patch.object(m.os, "replace", replace):
            with self.assertRaisesRegex(m.PluginUpdateError, "置けませんでした"):
                m.install_plugin_file(self.dir, entry(), "http://example.invalid/")
        self.assertEqual(self.tree(), ["a_plugin.py"])
        with open(os.path.join(self.dir, "a_plugin.py"), "rb") as f:
            self.assertEqual(f.read(), b"old")


class OldUpdaterPlugin(Case):
    def test_updater_plugin_is_not_loaded_any_more(self):
        """更新の機能は本体に入ったので、前に配っていたプラグイン版は読みこまない(同じ項目が2つ出ないように)"""
        self.assertIn("plugin_updater.py", m.PLUGIN_SUPERSEDED_FILES)
        folder = os.path.join(self.dir, "plugins")
        os.makedirs(folder)
        for name in ("plugin_updater.py", "ok_plugin.py"):
            with open(os.path.join(folder, name), "w", encoding="utf-8") as f:
                f.write("PLUGIN_API_VERSION = 1\ndef register(host):\n    host.log('loaded ' + __file__)\n")
        self.patch("get_plugins_dir", lambda: folder)
        self.patch("get_app_data_dir", lambda: self.dir)
        logs = []
        app = object.__new__(m.App)
        app._append_log = logs.append
        app._log_threadsafe = logs.append
        app.plugin_host = m.PluginHost(app)
        app._load_plugins()
        loaded = [line for line in logs if line.startswith("loaded ")]
        self.assertEqual(len(loaded), 1)
        self.assertTrue(loaded[0].endswith("ok_plugin.py"))
        self.assertTrue(any("plugin_updater.py" in line and "本体に入りました" in line for line in logs))


if __name__ == "__main__":
    unittest.main()
