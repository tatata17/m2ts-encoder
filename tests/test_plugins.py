"""プラグインが足すメニュー(「ツール」→「プラグイン」にまとめる)と、プラグインを1つの画面にまとめて開くしくみ"""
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

    def add_checkbutton(self, label, variable=None, command=None):
        self.items.append(("check", label, command))

    def add_separator(self):
        self.items.append(("separator", "", None))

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

    def plugin_labels(self):
        """プラグインが足した項目だけ(先頭の「プラグインの画面を開く」「まとめて開く」と線を除く)"""
        return [item[1] for item in self.items[HEAD:]]


HEAD = 3      # 「プラグイン」の先頭に、本体が置く項目の数(画面を開く / まとめて開く / 線)


class FakeVar:
    """tk.BooleanVar の代わり"""
    def __init__(self, value=False):
        self.value = value

    def get(self):
        return self.value

    def set(self, value):
        self.value = value


class FakeWidget:
    """ウインドウや部品の代わり。子の一覧と、部品の種類だけを持つ"""
    def __init__(self, kind="Frame"):
        self.kind, self.children_list = kind, []

    def winfo_children(self):
        return list(self.children_list)

    def winfo_class(self):
        return self.kind


class PluginMenu(Case):
    def setUp(self):
        super().setUp()
        for name, fake in (("Menu", FakeMenu), ("BooleanVar", FakeVar)):
            patcher = mock.patch.object(m.tk, name, fake)
            patcher.start()
            self.addCleanup(patcher.stop)
        self.logs = []
        self.hub_calls = []
        self.app = type("App", (FakeWidget,), {})()
        self.app.settings = {m.PLUGIN_HUB_SETTING: "0"}          # ここでは、まとめない(これまでどおり)で確かめる
        self.app._open_plugin_hub = lambda label=None: self.hub_calls.append(label)
        self.app._toggle_plugin_hub = lambda: None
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
        self.assertEqual(self.app.plugin_menu.plugin_labels(), ["機能A...", "機能B...", "機能C..."])
        self.assertEqual(self.app.plugin_menu.labels()[0], m.PLUGIN_HUB_MENU_LABEL)

    def test_item_runs_the_command(self):
        called = []
        self.add("a.py", "機能A...", lambda: called.append(1))
        self.app.plugin_menu.items[HEAD][2]()
        self.assertEqual(called, [1])
        self.assertEqual(self.hub_calls, [])

    def test_error_inside_a_plugin_command_is_logged_not_raised(self):
        self.add("a.py", "こわれた機能...", lambda: 1 / 0)
        self.app.plugin_menu.items[HEAD][2]()         # 例外が外に出ない(本体を止めない)
        self.assertTrue(any("a.py" in line and "ZeroDivisionError" in line for line in self.logs))

    def test_failed_plugin_items_are_removed(self):
        self.add("a.py", "機能A...")
        self.add("bad.py", "途中まで足した機能...")
        self.host._drop_owner("bad.py")
        self.assertEqual(self.app.plugin_menu.plugin_labels(), ["機能A..."])
        self.assertIn("プラグイン", self.app.tool_menu.labels())

    def test_submenu_disappears_when_the_only_plugin_fails(self):
        self.add("bad.py", "途中まで足した機能...")
        self.host._drop_owner("bad.py")
        self.assertEqual(self.app.tool_menu.labels(), ["環境セットアップ...", "プラグインフォルダを開く"])
        self.assertIsNone(self.app.plugin_menu)
        self.add("a.py", "機能A...")                    # そのあとで別のプラグインが足しても、作りなおされる
        self.assertEqual(self.app.plugin_menu.plugin_labels(), ["機能A..."])

    def test_non_callable_command_is_rejected(self):
        self.host._owner = "a.py"
        with self.assertRaises(TypeError):
            self.host.add_tool_menu_item("x", "not callable")
        self.assertEqual(self.app.tool_menu.labels(), ["環境セットアップ...", "プラグインフォルダを開く"])


class PluginHub(PluginMenu):
    """プラグインを、1つの画面にまとめて開く"""

    def test_menu_item_opens_the_hub_when_enabled(self):
        """「まとめて開く」がオンのとき、メニューの項目は、プラグインをじかに呼ばず、プラグインの画面に、その名前で開かせる"""
        called = []
        self.add("a.py", "機能A...", lambda: called.append(1))
        self.app.plugin_hub_var.set(True)
        self.app.plugin_menu.items[HEAD][2]()
        self.assertEqual((called, self.hub_calls), ([], ["機能A..."]))

    def test_open_in_lends_the_pane_as_host_app_only_during_the_call(self):
        """プラグインがウインドウを作る間だけ、host.app が画面の中の置き場所になり、終わったら本体に戻る"""
        pane = FakeWidget()
        seen = []

        def command():
            seen.append(self.host.app)
            pane.children_list.append(FakeWidget("Toplevel"))      # tk.Toplevel(host.app) にあたる
        self.add("a.py", "機能A...", command)
        window, outside = self.host._open_in(pane, "機能A...")
        self.assertIs(seen[0], pane)
        self.assertIs(self.host.app, self.app)
        self.assertIs(window, pane.children_list[0])
        self.assertFalse(outside)

    def test_open_in_restores_host_app_when_the_plugin_fails(self):
        self.add("a.py", "こわれた機能...", lambda: 1 / 0)
        window, outside = self.host._open_in(FakeWidget(), "こわれた機能...")
        self.assertIs(self.host.app, self.app)
        self.assertEqual((window, outside), (None, False))
        self.assertTrue(any("ZeroDivisionError" in line for line in self.logs))

    def test_open_in_reports_a_window_opened_outside(self):
        """host.app を使わずに、本体じかの子としてウインドウを作るプラグインは、「別のウインドウで開いた」と分かる"""
        self.add("a.py", "古い作りの機能...", lambda: self.app.children_list.append(FakeWidget("Toplevel")))
        window, outside = self.host._open_in(FakeWidget(), "古い作りの機能...")
        self.assertEqual((window, outside), (None, True))

    def test_open_in_ignores_an_already_open_window(self):
        """すでに開いているプラグイン(新しいウインドウを作らない)は、中にも外にも、何もできていない"""
        self.add("a.py", "機能A...", lambda: None)
        self.assertEqual(self.host._open_in(FakeWidget(), "機能A..."), (None, False))
        self.assertEqual(self.host._open_in(FakeWidget(), "無い名前..."), (None, False))

    def test_dropped_plugin_cannot_be_opened(self):
        self.add("bad.py", "途中まで足した機能...")
        self.host._drop_owner("bad.py")
        self.assertNotIn("途中まで足した機能...", self.host._commands)


class PluginHubList(Case):
    def test_favorites_come_first_in_the_order_they_were_added(self):
        labels = ["機能A...", "機能B...", "機能C...", "機能D..."]
        order = m.plugin_list_order(labels, ["機能C...", "機能A..."])
        self.assertEqual(order, ["機能C...", "機能A...", m.PLUGIN_HUB_SEPARATOR, "機能B...", "機能D..."])

    def test_no_separator_when_one_side_is_empty(self):
        self.assertEqual(m.plugin_list_order(["機能A...", "機能B..."], []), ["機能A...", "機能B..."])
        self.assertEqual(m.plugin_list_order(["機能A..."], ["機能A..."]), ["機能A..."])

    def test_favorite_of_a_removed_plugin_is_not_listed(self):
        self.assertEqual(m.plugin_list_order(["機能A..."], ["もう無い機能...", "機能A..."]), ["機能A..."])

    def test_favorites_setting_is_read_safely(self):
        self.assertEqual(m.parse_plugin_favorites("機能A...\n\n機能B...\n機能A..."), ["機能A...", "機能B..."])
        for broken in (None, 3, ["機能A..."], {}):
            self.assertEqual(m.parse_plugin_favorites(broken), [])

    def test_display_name_drops_the_trailing_dots(self):
        self.assertEqual(m.plugin_display_name("CMを収集する..."), "CMを収集する")
        self.assertEqual(m.plugin_display_name("うさぎの旅…"), "うさぎの旅")
        self.assertEqual(m.plugin_display_name("..."), "...")


class EmbeddedWindowMethods(Case):
    """中に入れたプラグインの画面で、ウインドウにしか効かない命令を呼んでも、止まらない"""

    def test_window_only_calls_do_nothing(self):
        window = type("W", (), {})()
        m.soften_window_methods(window)
        window.geometry("900x500")
        window.minsize(100, 100)
        window.protocol("WM_DELETE_WINDOW", lambda: None)
        window.wm_attributes("-topmost", True)
        self.assertEqual(window.geometry(), "")

    def test_title_is_remembered_and_reported(self):
        window, seen = type("W", (), {})(), []
        m.soften_window_methods(window, seen.append)
        window.title("うさぎの旅 - 処理中")
        self.assertEqual((window.title(), seen), ("うさぎの旅 - 処理中", ["うさぎの旅 - 処理中"]))


if __name__ == "__main__":
    unittest.main()
