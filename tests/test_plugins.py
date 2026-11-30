"""プラグインが足すメニュー(「ツール」→「プラグイン」にまとめる)"""
import unittest
from unittest import mock

from support import m, Case


class FakeMenu:
    """tk.Menu の代わり。項目の並びだけを覚える"""
    def __init__(self, *args, **kwargs):
        self.items = []                              # (種類, 表示名, command または 子メニュー)
        self.destroyed = False

    def add_command(self, label, command):
        self.items.append(("command", label, command))

    def add_cascade(self, label, menu):
        self.items.append(("cascade", label, menu))

    def index(self, label):
        for number, item in enumerate(self.items):
            if item[1] == label:
                return number
        raise ValueError(label)

    def delete(self, number):
        del self.items[number]

    def destroy(self):
        self.destroyed = True

    def labels(self):
        return [item[1] for item in self.items]


class PluginMenu(Case):
    def setUp(self):
        super().setUp()
        patcher = mock.patch.object(m.tk, "Menu", FakeMenu)
        patcher.start()
        self.addCleanup(patcher.stop)
        self.logs = []
        self.app = type("App", (), {})()
        self.app.tool_menu = FakeMenu()
        self.app.tool_menu.add_command("環境セットアップ...", lambda: None)
        self.app.tool_menu.add_command("プラグインフォルダを開く", lambda: None)
        self.app._log_threadsafe = self.logs.append
        self.host = m.PluginHost(self.app)

    def add(self, owner, label, command=lambda: None):
        self.host._owner = owner
        self.host.add_tool_menu_item(label, command)

    def test_no_plugin_means_no_submenu(self):
        self.assertEqual(self.app.tool_menu.labels(), ["環境セットアップ...", "プラグインフォルダを開く"])

    def test_items_go_into_one_submenu(self):
        """プラグインがいくつ項目を足しても、「ツール」に増えるのは「プラグイン」の1行だけ"""
        self.add("a.py", "機能A...")
        self.add("b.py", "機能B...")
        self.add("b.py", "機能C...")
        self.assertEqual(self.app.tool_menu.labels(), ["環境セットアップ...", "プラグインフォルダを開く", "プラグイン"])
        self.assertEqual(self.app.plugin_menu.labels(), ["機能A...", "機能B...", "機能C..."])

    def test_item_runs_the_command(self):
        called = []
        self.add("a.py", "機能A...", lambda: called.append(1))
        self.app.plugin_menu.items[0][2]()
        self.assertEqual(called, [1])

    def test_error_inside_a_plugin_command_is_logged_not_raised(self):
        self.add("a.py", "こわれた機能...", lambda: 1 / 0)
        self.app.plugin_menu.items[0][2]()            # 例外が外に出ない(本体を止めない)
        self.assertTrue(any("a.py" in line and "ZeroDivisionError" in line for line in self.logs))

    def test_failed_plugin_items_are_removed(self):
        self.add("a.py", "機能A...")
        self.add("bad.py", "途中まで足した機能...")
        self.host._drop_owner("bad.py")
        self.assertEqual(self.app.plugin_menu.labels(), ["機能A..."])
        self.assertIn("プラグイン", self.app.tool_menu.labels())

    def test_submenu_disappears_when_the_only_plugin_fails(self):
        self.add("bad.py", "途中まで足した機能...")
        self.host._drop_owner("bad.py")
        self.assertEqual(self.app.tool_menu.labels(), ["環境セットアップ...", "プラグインフォルダを開く"])
        self.assertIsNone(self.app.plugin_menu)
        self.add("a.py", "機能A...")                    # そのあとで別のプラグインが足しても、作りなおされる
        self.assertEqual(self.app.plugin_menu.labels(), ["機能A..."])

    def test_non_callable_command_is_rejected(self):
        self.host._owner = "a.py"
        with self.assertRaises(TypeError):
            self.host.add_tool_menu_item("x", "not callable")
        self.assertEqual(self.app.tool_menu.labels(), ["環境セットアップ...", "プラグインフォルダを開く"])


if __name__ == "__main__":
    unittest.main()
