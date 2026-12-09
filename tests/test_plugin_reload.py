# -*- coding: utf-8 -*-
"""プラグインを、アプリを起動しなおさずに読みこみなおす / 対象フォルダの履歴"""
import os
import unittest

from support import m, Case

PLUGIN = '''PLUGIN_API_VERSION = 1
def register(host):
    host.log("loaded {tag}")
'''
WITH_UNREGISTER = PLUGIN + '''def unregister(host):
    host.log("stopped {tag}")
'''


class PluginReload(Case):
    def setUp(self):
        super().setUp()
        self.folder = os.path.join(self.dir, "plugins")
        os.makedirs(self.folder)
        self.patch("get_plugins_dir", lambda: self.folder)
        self.patch("get_app_data_dir", lambda: self.dir)
        self.logs = []
        self.app = object.__new__(m.App)
        self.app._append_log = self.logs.append
        self.app._log_threadsafe = self.logs.append
        self.app.plugin_host = m.PluginHost(self.app)

    def write(self, name, tag, text=PLUGIN):
        with open(os.path.join(self.folder, name), "w", encoding="utf-8") as f:
            f.write(text.replace("{tag}", tag))

    def lines(self, start):
        return [line for line in self.logs if line.startswith(start)]

    def test_only_changed_and_new_plugins_are_loaded_again(self):
        self.write("a_plugin.py", "a1")
        self.write("b_plugin.py", "b1")
        self.app._load_plugins()
        self.assertEqual(self.lines("loaded "), ["loaded a1", "loaded b1"])
        self.write("b_plugin.py", "b2")              # 更新した
        self.write("c_plugin.py", "c1")              # 新しく入れた
        result = self.app._reload_plugins()
        self.assertEqual(result["loaded"], ["b_plugin.py", "c_plugin.py"])
        self.assertEqual(self.lines("loaded "), ["loaded a1", "loaded b1", "loaded b2", "loaded c1"])   # a は、読みこみなおさない
        self.assertEqual(self.app._reload_plugins()["loaded"], [])                                      # もう一度しても、何もしない

    def test_unregister_is_called_before_loading_the_new_version(self):
        self.write("a_plugin.py", "a1", WITH_UNREGISTER)
        self.app._load_plugins()
        self.write("a_plugin.py", "a2", WITH_UNREGISTER)
        self.app._reload_plugins()
        self.assertEqual(self.lines("loaded ") + self.lines("stopped "), ["loaded a1", "loaded a2", "stopped a1"])
        self.assertLess(self.logs.index("stopped a1"), self.logs.index("loaded a2"))

    def test_removed_plugin_is_unloaded(self):
        self.write("a_plugin.py", "a1", WITH_UNREGISTER)
        self.app._load_plugins()
        os.remove(os.path.join(self.folder, "a_plugin.py"))
        result = self.app._reload_plugins()
        self.assertEqual(result["removed"], ["a_plugin.py"])
        self.assertEqual(self.lines("stopped "), ["stopped a1"])
        self.assertNotIn("a_plugin.py", self.app.plugin_host._modules)

    # ---- プラグインの画面の右クリック →「このプラグインを削除...」
    def test_delete_removes_the_file_and_unloads_the_plugin(self):
        self.write("a_plugin.py", "a1", WITH_UNREGISTER)
        self.write("b_plugin.py", "b1")
        self.app._load_plugins()
        ok, message = self.app._delete_plugin_file("a_plugin.py")
        self.assertTrue(ok, message)
        self.assertIn("a_plugin.py を削除しました", message)
        self.assertFalse(os.path.exists(os.path.join(self.folder, "a_plugin.py")))
        self.assertTrue(os.path.exists(os.path.join(self.folder, "b_plugin.py")))          # ほかのプラグインには、さわらない
        self.assertEqual(self.lines("stopped "), ["stopped a1"])                             # 動かしていたものを止める
        self.assertEqual(sorted(self.app.plugin_host._modules), ["b_plugin.py"])
        self.assertTrue(any("a_plugin.py: 削除しました" in line for line in self.logs))

    def test_delete_refuses_a_busy_plugin(self):
        """処理中の画面があるプラグインは、ファイルも消さない"""
        self.write("a_plugin.py", "a1")
        self.app._load_plugins()
        worker = type("Worker", (), {"is_alive": lambda self: True})()
        self.app.plugin_host._owner_windows = lambda owner: [type("Window", (), {"_worker": worker})()]
        ok, message = self.app._delete_plugin_file("a_plugin.py")
        self.assertFalse(ok)
        self.assertIn("処理中", message)
        self.assertTrue(os.path.exists(os.path.join(self.folder, "a_plugin.py")))
        self.assertIn("a_plugin.py", self.app.plugin_host._modules)

    def test_delete_only_touches_files_inside_the_plugin_folder(self):
        outside = os.path.join(self.dir, "keep.py")
        with open(outside, "w", encoding="utf-8") as f:
            f.write("x = 1\n")
        self.app._load_plugins()
        for name in ("", "..\\keep.py", "../keep.py", outside, "missing_plugin.py"):
            ok, _message = self.app._delete_plugin_file(name)
            self.assertFalse(ok, name)
        self.assertTrue(os.path.exists(outside))

    def test_owner_and_labels_of_a_menu_item(self):
        """右クリックした行(表示名)から、プラグインのファイル名と、同じファイルが足したほかの項目が分かる"""
        self.app.tool_menu = None
        host = self.app.plugin_host
        host._owner = "a_plugin.py"
        host._menu_items += [("a_plugin.py", "うさぎの旅..."), ("a_plugin.py", "ねこ日和..."), ("b_plugin.py", "チャンネルX...")]
        self.assertEqual(host.owner_of("ねこ日和..."), "a_plugin.py")
        self.assertEqual(host.owner_of("無い項目"), "")
        self.assertEqual(host.labels_of("a_plugin.py"), ["うさぎの旅...", "ねこ日和..."])

    def test_busy_plugin_is_left_alone(self):
        """処理中の画面があるプラグインは、外さない(前の版のまま、動かしつづける)"""
        self.write("a_plugin.py", "a1", WITH_UNREGISTER)
        self.app._load_plugins()
        worker = type("Worker", (), {"is_alive": lambda self: True})()
        window = type("Window", (), {"_worker": worker})()
        self.app.plugin_host._owner_windows = lambda owner: [window]
        self.write("a_plugin.py", "a2", WITH_UNREGISTER)
        result = self.app._reload_plugins()
        self.assertEqual((result["busy"], result["loaded"]), (["a_plugin.py"], []))
        self.assertEqual(self.lines("stopped "), [])
        worker.is_alive = lambda: False               # 終わったあとなら、読みこみなおせる
        window.winfo_exists = lambda: False
        self.assertEqual(self.app._reload_plugins()["loaded"], ["a_plugin.py"])

    def test_failed_unregister_asks_for_a_restart(self):
        self.write("a_plugin.py", "a1", PLUGIN + "def unregister(host):\n    raise RuntimeError('x')\n")
        self.app._load_plugins()
        self.write("a_plugin.py", "a2")
        result = self.app._reload_plugins()
        self.assertEqual((result["restart"], result["loaded"]), (["a_plugin.py"], []))

    def test_broken_new_version_is_reported(self):
        self.write("a_plugin.py", "a1")
        self.app._load_plugins()
        self.write("a_plugin.py", "a2", "PLUGIN_API_VERSION = 1\ndef register(host):\n    raise ValueError('こわれた')\n")
        result = self.app._reload_plugins()
        self.assertEqual(result["failed"], ["a_plugin.py"])
        self.write("a_plugin.py", "a3")               # 直した版を入れれば、また読みこめる
        self.assertEqual(self.app._reload_plugins()["loaded"], ["a_plugin.py"])


class FolderHistory(Case):
    def test_newest_first_without_duplicates(self):
        a, b = os.path.join(self.dir, "うさぎ"), os.path.join(self.dir, "ねこ")
        history = m.add_folder_history([], a)
        history = m.add_folder_history(history, b)
        history = m.add_folder_history(history, a)
        self.assertEqual(history, [os.path.normpath(a), os.path.normpath(b)])

    def test_history_is_limited(self):
        history = []
        for i in range(m.FOLDER_HISTORY_MAX + 5):
            history = m.add_folder_history(history, os.path.join(self.dir, f"録画{i}"))
        self.assertEqual(len(history), m.FOLDER_HISTORY_MAX)
        self.assertTrue(history[0].endswith(f"録画{m.FOLDER_HISTORY_MAX + 4}"))

    def test_setting_is_read_safely(self):
        a, b = os.path.join(self.dir, "a"), os.path.join(self.dir, "b")
        self.assertEqual(m.parse_folder_history(f"{a}\n\n{b}\n{a}\n"), [a, b])
        for broken in (None, 3, [a], {}):
            self.assertEqual(m.parse_folder_history(broken), [])


if __name__ == "__main__":
    unittest.main()
