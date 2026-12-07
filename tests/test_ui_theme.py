# -*- coding: utf-8 -*-
"""見た目(色)の切りかえ"""
import unittest

from support import m, Case


class UiTheme(Case):
    def test_every_theme_has_the_same_roles(self):
        roles = set(m.UI_THEMES[m.UI_THEME_DEFAULT])
        for key, palette in m.UI_THEMES.items():
            self.assertEqual(set(palette), roles, key)
        self.assertEqual(sorted(m.UI_THEME_ORDER), sorted(m.UI_THEMES))

    def test_unknown_setting_falls_back_to_the_default(self):
        self.assertEqual(m.normalize_ui_theme("dark"), "dark")
        for broken in (None, "", "むらさき", 3, ["dark"]):
            self.assertEqual(m.normalize_ui_theme(broken), m.UI_THEME_DEFAULT)

    def test_classic_keeps_the_colors_the_app_used_before(self):
        """「これまでの見た目」では、一覧の色が、前の版と同じ(緑・ピンク・黄)"""
        classic = m.UI_THEMES[m.UI_THEME_CLASSIC]
        self.assertEqual((classic["ok_bg"], classic["ok_fg"]), ("#c6efce", "#006100"))
        self.assertEqual((classic["ng_bg"], classic["ng_fg"]), ("#ffc7ce", "#9c0006"))
        self.assertEqual((classic["todo_bg"], classic["todo_fg"]), ("#ffc7ce", "#9c0006"))
        self.assertEqual((classic["warn_bg"], classic["warn_fg"]), ("#fff2cc", "#7f6000"))

    def test_text_is_readable_on_its_background(self):
        """文字と背景の明るさの比が、読みやすい目安(4.5)より大きい"""
        pairs = (("text", "bg"), ("text", "card"), ("text", "field"), ("muted", "bg"), ("text", "head"), ("text", "button"),
                 ("accent_text", "accent"), ("select_text", "select"), ("ok_fg", "ok_bg"), ("ng_fg", "ng_bg"),
                 ("warn_fg", "warn_bg"), ("todo_fg", "todo_bg"), ("tip_fg", "tip_bg"), ("title", "bg"), ("title", "card"), ("busy", "card"), ("danger", "button"))
        for key, palette in m.UI_THEMES.items():
            if key == m.UI_THEME_CLASSIC:
                continue
            for front, back in pairs:
                ratio = m.color_contrast(palette[front], palette[back])
                self.assertGreaterEqual(ratio, 4.5, f"{key}: {front} / {back} = {ratio:.2f}")

    def test_universal_theme_does_not_pair_red_with_green(self):
        """色覚にやさしい見た目: 「できた」は青、「だめ」はオレンジ(赤と緑の組み合わせにしない)。明るさにも差をつける"""
        palette = m.UI_THEMES["universal"]
        r, g, b = m._hex_rgb(palette["ok_fg"])
        self.assertTrue(b > r and b > g)
        r, g, b = m._hex_rgb(palette["ng_fg"])
        self.assertTrue(r > g > b)
        r, g, b = m._hex_rgb(palette["accent"])
        self.assertTrue(b > g > r)

    def test_color_helpers(self):
        self.assertEqual(m.mix_color("#000000", "#ffffff", 0), "#000000")
        self.assertEqual(m.mix_color("#000000", "#ffffff", 1), "#ffffff")
        self.assertEqual(m.mix_color("#000000", "#ffffff", 0.5), "#808080")
        self.assertAlmostEqual(m.color_contrast("#000000", "#ffffff"), 21.0, places=1)
        self.assertAlmostEqual(m.color_contrast("#777777", "#777777"), 1.0, places=3)

    def test_rounded_image_has_soft_corners_and_a_check_mark(self):
        plain = m._rounded_pixels(16, 3.5, "#ffffff", "#000000", "#ff0000")
        self.assertEqual(len(plain), 16)
        self.assertEqual(plain[0][0], "#ff0000")              # 角の外は、まわりの色
        self.assertEqual(plain[8][8], "#ffffff")              # まんなかは、中の色
        self.assertNotIn(plain[0][8], ("#ffffff", "#ff0000"))  # ふちは、枠の色(まざった色)
        checked = m._rounded_pixels(16, 3.5, "#ffffff", "#000000", "#ff0000", "#0000ff")
        self.assertNotEqual(checked, plain)
        self.assertEqual(checked[0][0], "#ff0000")


if __name__ == "__main__":
    unittest.main()
