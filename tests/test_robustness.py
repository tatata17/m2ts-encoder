"""想定外のエラー・空き容量・スリープ防止・ごみ箱・メニュー「設定」のON/OFF

ごみ箱とスリープ防止は、Windows の機能を使う。ほかの OS では、呼びかただけを確かめる。
"""
import os
import re
import sys
import tempfile
import unittest
from collections import namedtuple
from unittest import mock

from encode_helpers import FakeProcess, LOG_CUDA_FAIL, LOG_CUDA_SURFACES, LOG_FAIL, LOG_OK
from support import m, Case, bare_app, drain, logs_of

PRESET = m.PRESET_PREFIX + "テスト設定"
Usage = namedtuple("Usage", "total used free")


class QueueCase(Case):
    """エンコードのキューを、ffmpeg を動かさずに回すための土台"""

    def make(self, count=2, reencode=False):
        app = bare_app()
        app.settings = {"tssplitter_split": "0"}
        for n in range(1, count + 1):
            row = {"path": self.write(f"rec{n}.m2ts"), "bat_path": PRESET, "bat_name": "x"}
            if reencode:
                row["reencode_plan"] = self.write(f"番組{n}.mkv", b"old")
            app.row_data[str(n)] = row
        self.ran = []

        def run(path, bat, iid):
            self.ran.append(iid)
            app._last_diag_label = "OK"
            return 0
        app._run_bat = run
        return app

    def finish(self, app):
        app._encode_worker(list(app.row_data))
        items = drain(app.encode_queue)
        self.assertEqual(items[-1], ("all_done",))       # 画面に「終わった」が届かないと、「エンコード中」のまま固まる
        return items

    def statuses(self, items):
        return {item[1]: item[2] for item in items if item[0] == "status"}


class Crash(QueueCase):
    """キューの途中で、想定外のエラーが起きたとき"""

    def test_crash_while_encoding_puts_the_old_file_back_and_goes_on(self):
        app = self.make(reencode=True)
        good = app._run_bat

        def run(path, bat, iid):
            if iid == "1":
                raise OSError("ディスクのエラー")
            return good(path, bat, iid)
        app._run_bat = run
        items = self.finish(app)
        self.assertEqual(self.ran, ["2"])
        self.assertEqual(self.statuses(items), {"1": "エラー", "2": "完了"})
        with open(os.path.join(self.dir, "番組1.mkv"), "rb") as f:
            self.assertEqual(f.read(), b"old")
        self.assertNotIn("番組1.mkv.old", self.tree())
        self.assertIn(("converted", "1", True), items)
        diag = [item for item in items if item[0] == "diag" and item[1] == "1"]
        self.assertEqual([(d[2], os.path.basename(d[4])) for d in diag], [("失敗", "番組1.mkv")])   # 「問題なし」と案内しない

    def test_crash_before_encoding_goes_on(self):
        """エンコードの前の検査(切替を探す)で失敗しても、残りを続ける"""
        app = self.make(reencode=True)
        app.settings = {}
        calls = []

        def detect(path):
            calls.append(path)
            if len(calls) == 1:
                raise ValueError("読めないデータ")
            return False, ""
        self.patch("detect_ts_service_change", detect)
        self.patch("detect_head_timestamp_reset", lambda path: (False, ""))
        items = self.finish(app)
        self.assertEqual(self.ran, ["2"])
        self.assertEqual(self.statuses(items), {"1": "エラー", "2": "完了"})
        self.assertIn("番組1.mkv", self.tree())

    def test_failure_before_start_puts_the_old_file_back(self):
        """設定が見つからないなど、ffmpeg を動かす前に失敗を返したとき"""
        app = self.make(count=1, reencode=True)
        app._run_bat = lambda path, bat, iid: 1
        self.finish(app)
        self.assertEqual(self.tree(), ["rec1.m2ts", "番組1.mkv"])

    def test_stop_still_reports_stopped(self):
        app = self.make()
        app.stop_requested = True
        app._encode_worker(["1", "2"])
        self.assertEqual(drain(app.encode_queue), [("stopped",)])

    def test_gpu_deinterlace_failure_retries_on_cpu_once(self):
        app = self.make(count=1)
        seen = []

        def run(path, bat, iid):
            seen.append(bool(app.row_data[iid].get("no_gpu_deint")))
            app._last_gpu_deint = not seen[-1]
            app._last_diag_label = "失敗"
            return 1
        app._run_bat = run
        self.finish(app)
        self.assertEqual(seen, [False, True])


class RetryKeepsOldFile(Case):
    """再エンコードが失敗して、やりなおしても失敗したとき。前の変換済みファイルも、ほかのファイルも、無くならないこと"""
    KINDS = {"GPUの縞取り": LOG_FAIL, "CUDAのデコード": LOG_CUDA_FAIL, "CUDAの作業領域": LOG_CUDA_SURFACES}

    def reencode(self, old_name, logs, others=(), makes_output=True, succeed_at=None):
        """old_name を再エンコードする。succeed_at 回目だけ成功する(None なら、ぜんぶ失敗)。戻り値: (動かした回数, 残ったファイル {名前: 中身})"""
        folder = tempfile.mkdtemp(dir=self.dir)
        source, old = os.path.join(folder, "rec.m2ts"), os.path.join(folder, old_name)
        for path in (source, old, *(os.path.join(folder, name) for name in others)):
            with open(path, "wb") as f:
                f.write(os.path.basename(path).encode())
        app = bare_app()
        app.plugin_host = type("Host", (), {"_output_name_fallbacks": []})()
        app.settings = {"tssplitter_split": "0", "encoder": "nvenc", "gpu_deint": "1" if logs is LOG_FAIL else "0",
                        "user_presets": {"テスト設定": {"cuda": True, "deint": "bwdif"}}}
        app.row_data = {"1": {"path": source, "bat_path": PRESET, "bat_name": "x", "reencode_plan": old,
                              "program_name": "番組X", "broadcast_date": "2026/11/07"}}
        app._noise_inspect_and_record = lambda path, iid, out, label, issues: (label, issues)
        self.patch("ffmpeg_has_filter", lambda name: True)
        self.patch("get_program_name_with_date", lambda rpls, path: ("番組X", "20261107"))
        runs = []

        def popen(command, **kwargs):
            good = len(runs) + 1 == succeed_at
            creates = {source + ".mkv": b"new" if good else b"broken"} if makes_output or good else {}
            self.patch("iter_process_lines", lambda stream: iter(LOG_OK if good else logs))
            return FakeProcess(creates, 0 if good else 1, runs)(command, **kwargs)
        with mock.patch.object(m.subprocess, "Popen", popen):
            app._encode_worker(["1"])
        self.assertEqual(drain(app.encode_queue)[-1], ("all_done",))
        left = {}
        for name in os.listdir(folder):
            with open(os.path.join(folder, name), "rb") as f:
                left[name] = f.read()
        return len(runs), left

    def test_every_retry_fails(self):
        """旧ファイルの名前が、変換の出力と同じ(録画の名前.mkv)でも、番組名でも、元の名前と中身で残る"""
        for old in ("rec.m2ts.mkv", "番組X,20261107.mkv"):
            for kind, logs in self.KINDS.items():
                with self.subTest(old=old, kind=kind):
                    runs, left = self.reencode(old, logs)
                    self.assertGreaterEqual(runs, 2)              # やりなおしている
                    self.assertEqual(left, {"rec.m2ts": b"rec.m2ts", old: old.encode()})

    def test_retry_succeeds(self):
        """やりなおしで成功したら、旧ファイルは「.old」に残り、新しいファイルが、連番なしの名前になる"""
        old = "番組X,20261107.mkv"
        for kind, logs in self.KINDS.items():
            with self.subTest(kind=kind):
                _runs, left = self.reencode(old, logs, succeed_at=2)
                self.assertEqual(left, {"rec.m2ts": b"rec.m2ts", old: b"new", old + ".old": old.encode()})

    def test_other_files_of_the_same_program_are_kept(self):
        """出力ができる前に失敗したとき、同じ番組の別のファイルを、失敗した出力とまちがえて消さない・名前を変えない"""
        old = "番組X,20261107.mkv"
        for other in ("番組X,20261107(2).mkv", "番組X.mkv", "番組X,20261107.mp4"):
            with self.subTest(other=other):
                _runs, left = self.reencode(old, LOG_FAIL, others=(other,), makes_output=False)
                self.assertEqual(left, {name: name.encode() for name in ("rec.m2ts", old, other)})


class Space(QueueCase):
    def free(self, size):
        patcher = mock.patch.object(m.shutil, "disk_usage", lambda folder: Usage(10 ** 12, 0, size))
        patcher.start()
        self.addCleanup(patcher.stop)

    def big(self, count=1, **kwargs):
        app = self.make(count, **kwargs)
        for row in app.row_data.values():
            with open(row["path"], "wb") as f:
                f.write(b"x" * 1000)
        return app

    def test_shortage_is_reported_per_drive(self):
        app = self.big(3)
        paths = [(row["path"], 0.5) for row in app.row_data.values()]
        self.free(1999)                                      # 目安 = (3000 + 1000) の半分 = 2000
        self.assertEqual(m.find_space_shortages(paths), [(self.dir, 1999, 2000)])
        self.free(2000)
        self.assertEqual(m.find_space_shortages(paths), [])
        self.assertEqual(m.find_space_shortages([(os.path.join(self.dir, "無い.m2ts"), 0.5)]), [])

    def test_estimate_follows_the_quality(self):
        """画質が高い設定・無変換では、目安を大きくする"""
        self.assertEqual([m.output_ratio_for_qp(qp) for qp in (40, 32, 26, 20, 0)], [0.5, 0.5, 1.0, 2.0, 2.0])
        for text, ratio in (("ffmpeg -i a -c:v hevc_nvenc -qp 32 b", 0.5), ("ffmpeg -i a -c copy -c:v hevc_nvenc -qp 26 b", 1.0),
                            ("ffmpeg -i a -c copy b", 1.0), ("ffmpeg -i a -c:v copy -c:a aac b", 1.0),
                            ('"C:\\x y\\ffmpeg.exe" -i a -c:v libx265 -crf 16 b', 2.0), ("ffmpeg -i a -b:v 5M b", 0.5),
                            ("rem ffmpeg -c copy", 0.5), ("", 0.5)):
            with self.subTest(text=text):
                self.assertEqual(m.output_ratio_for_batch(text), ratio)
        for name, text in m.DEFAULT_BAT_SCRIPTS.items():
            with self.subTest(name=name):
                self.assertEqual(m.output_ratio_for_batch(text), 0.5)       # 内蔵のバッチは、どれも QP 32

    def test_estimate_uses_the_assigned_setting(self):
        app = self.big()
        app.settings = {"user_presets": {"テスト設定": {"qp": 26}}}
        self.assertEqual(app._output_ratio(PRESET), 1.0)
        self.assertEqual(app._output_ratio(self.write("自作.bat", b"ffmpeg -i %1 -c copy out.mkv")), 1.0)
        self.assertEqual(app._output_ratio(os.path.join(self.dir, "無い.bat")), 0.5)
        self.free(1999)                                      # 目安 = 1000 + 作業用 1000
        with mock.patch.object(m.messagebox, "askyesno", return_value=False) as ask:
            self.assertFalse(app._confirm_free_space(["1"]))
        self.assertIn("録画と同じフォルダ", ask.call_args[0][1])

    def test_user_can_cancel(self):
        app = self.big()
        self.free(10)
        with mock.patch.object(m.messagebox, "askyesno", return_value=False) as ask:
            self.assertFalse(app._confirm_free_space(["1"]))
            ask.assert_called_once()
        self.free(10 ** 9)
        with mock.patch.object(m.messagebox, "askyesno") as ask:
            self.assertTrue(app._confirm_free_space(["1"]))
            ask.assert_not_called()

    def test_no_room_does_not_start_and_keeps_the_old_output(self):
        app = self.big(reencode=True)
        self.free(99)
        items = self.finish(app)
        self.assertEqual(self.ran, [])
        self.assertEqual(self.tree(), ["rec1.m2ts", "番組1.mkv"])
        self.assertEqual(self.statuses(items), {"1": "空き容量不足"})

    def test_maybe_short_only_warns(self):
        app = self.big()
        self.free(300)
        items = self.finish(app)
        self.assertEqual(self.ran, ["1"])
        self.assertTrue(any("空きが少なく" in line for line in logs_of(items)))


class Awake(QueueCase):
    def states(self, app, result=True):
        seen = []
        self.patch("set_execution_state", lambda flags: seen.append(flags) or result)
        self.finish(app)
        return seen

    def test_on_by_default_and_released_after_a_crash(self):
        app = self.make(1)
        app._run_bat = mock.Mock(side_effect=RuntimeError("x"))
        self.assertEqual(self.states(app), [0x80000001, 0x80000000])

    def test_off(self):
        app = self.make(1)
        app.settings["keep_awake"] = "0"
        self.assertEqual(self.states(app), [])

    @unittest.skipUnless(sys.platform == "win32", "Windows だけ")
    def test_windows_accepts_the_call(self):
        with m.keep_awake(True) as active:
            self.assertTrue(active)


class RecycleBin(Case):
    def test_off_deletes_as_before(self):
        path = self.write("a.m2ts")
        self.patch("send_to_recycle_bin", lambda *a, **k: self.fail("ごみ箱を使いました"))
        m.delete_file(path, to_bin=False)
        self.assertEqual(self.tree(), [])

    def test_file_that_does_not_fit_is_kept(self):
        """ごみ箱に入らないものを、だまって完全に削除しない"""
        path = self.write("a.m2ts")
        self.patch("send_to_recycle_bin", lambda *a, **k: self.fail("入らないのに、入れようとしました"))
        for state, interactive in (("none", True), ("none", False), ("big", True), ("full", True), ("full", False), ("unknown", False)):
            self.patch("recycle_bin_state", lambda p, value=state: value)
            with self.assertRaisesRegex(OSError, "削除していません"):
                m.delete_file(path, to_bin=True, interactive=interactive)
        self.assertEqual(self.tree(), ["a.m2ts"])

    def test_windows_asks_only_when_someone_is_there(self):
        path = self.write("a.m2ts")
        warned = []
        self.patch("recycle_bin_state", lambda p: "ok")
        self.patch("send_to_recycle_bin", lambda p, warn=False: warned.append(warn) or True)
        m.delete_file(path, to_bin=True)
        m.delete_file(path, to_bin=True, interactive=False)
        self.assertEqual(warned, [True, False])

    def test_failure_is_an_error(self):
        self.patch("recycle_bin_state", lambda p: "ok")
        self.patch("send_to_recycle_bin", lambda p, warn=False: False)
        with self.assertRaises(OSError):
            m.delete_file(self.write("a.m2ts"), to_bin=True)

    def test_default_capacity(self):
        """大きさを決めていないドライブの、Windows の初期値(実際の Windows で確かめた値: 153483 MB のドライブで 9722 MB)"""
        self.assertEqual(m.default_bin_capacity(153483 * 1024 ** 2) // 1024 ** 2, 9722)
        self.assertEqual(m.default_bin_capacity(2046 * 1024 ** 2) // 1024 ** 2, 204)

    @unittest.skipUnless(sys.platform == "win32" and os.environ.get("GITHUB_ACTIONS"), "GitHub Actions の Windows だけ")
    def test_real_recycle_bin(self):
        """使う人の PC のごみ箱を汚さないように、自動ビルドの Windows でだけ、本当に入れてみる"""
        import winreg
        path = self.write("ごみ箱の確認.m2ts", b"x" * 3000)
        drive = os.path.splitdrive(os.path.abspath(path))[0] + "\\"
        before = m._recycle_bin_used(drive)
        self.assertEqual(m.recycle_bin_state(path), "ok")
        m.delete_file(path, to_bin=True, interactive=False)
        self.assertEqual(self.tree(), [])
        used = m._recycle_bin_used(drive)
        self.assertGreater(used, before)

        big = self.write("b.m2ts")
        size = 100 * 1024 ** 3
        with mock.patch.object(m.os.path, "getsize", lambda p: size):            # ごみ箱より大きい
            self.assertEqual(m.recycle_bin_state(big), "big")
        with mock.patch.object(m, "_recycle_bin_used", lambda root: size):       # もういっぱい
            self.assertEqual(m.recycle_bin_state(big), "full")
        with mock.patch.object(winreg, "OpenKey", side_effect=FileNotFoundError):   # 大きさの記録が無いドライブ
            self.assertEqual(m.recycle_bin_state(big), "ok")
            with mock.patch.object(m, "_recycle_bin_used", lambda root: size):
                self.assertEqual(m.recycle_bin_state(big), "full")
        self.assertEqual(self.tree(), ["b.m2ts"])


class Options(Case):
    """「壊れたデータを捨てる」「縞取りもGPUで行う」で、ffmpeg のコマンドがどう変わるか"""

    def test_drop_corrupt_goes_before_the_input(self):
        off, _ = m.build_ffmpeg_command({})
        on, _ = m.build_ffmpeg_command({"drop_corrupt": True})
        self.assertIn('-i "%1" -fflags +discardcorrupt', off)        # OFF のときは、これまでと同じ
        self.assertIn('-fflags +discardcorrupt -i "%1"', on)
        self.assertEqual(on.count("discardcorrupt"), 1)

    def test_drop_corrupt_applies_to_the_merged_streams_too(self):
        options = {"container": "mkv", "subs": True, "sub_postmux": True, "drop_corrupt": True}
        self.assertIn('-fflags +discardcorrupt -i "%1" -map 0', m.build_postmux_command(options))

    def test_every_builtin_batch_can_drop_corrupt(self):
        for name, text in m.DEFAULT_BAT_SCRIPTS.items():
            if not re.search(r"(?m)^ffmpeg .*discardcorrupt", text):
                continue
            with self.subTest(name=name):
                changed = m.enable_drop_corrupt_in_batch(text)
                for line in re.findall(r"(?m)^ffmpeg .*discardcorrupt.*$", changed):
                    self.assertLess(line.index("discardcorrupt"), line.index(" -i "))
                self.assertEqual(sorted(changed.split()), sorted(text.split()))    # 位置のほかは、変えない

    def test_gpu_deinterlace(self):
        self.addCleanup(m.set_active_encoder, m.get_active_encoder())
        m.set_active_encoder("nvenc")
        base = {"cuda": True, "deint": "bwdif"}
        self.assertIn('-vf "hwdownload,format=nv12,bwdif=1,format=yuv420p"', m.build_ffmpeg_command(base)[0])
        self.assertIn('-vf "bwdif_cuda=1,hwdownload,format=nv12,format=yuv420p"',
                      m.build_ffmpeg_command(dict(base, gpu_deint=True))[0])
        for other in ({"cuda": False, "deint": "bwdif"}, {"cuda": True, "deint": "none"}):
            self.assertNotIn("_cuda=1", m.build_ffmpeg_command(dict(other, gpu_deint=True))[0])
        m.set_active_encoder("qsv")
        self.assertNotIn("_cuda=1", m.build_ffmpeg_command(dict(base, gpu_deint=True))[0])

    def batch_for(self, settings, has_filter=True, row=None):
        app = bare_app()
        app.settings = dict({"encoder": "nvenc", "user_presets": {"テスト設定": {"cuda": True, "deint": "bwdif"}}}, **settings)
        path = self.write("rec.m2ts")
        app.row_data = {"R": dict({"path": path}, **(row or {}))}
        self.patch("ffmpeg_has_filter", lambda name: has_filter)
        seen = {}

        def capture(m2ts_path, bat, bat_dir, name, iid):
            with open(bat, encoding="utf-8") as f:
                seen["body"] = f.read()
            return 0
        app._run_bat_process = capture
        app._run_bat_inner(path, PRESET, "R")
        return seen["body"]

    def test_settings_reach_the_batch(self):
        body = self.batch_for({})
        self.assertNotIn("bwdif_cuda", body)
        self.assertNotRegex(body, r"discardcorrupt -i")
        body = self.batch_for({"gpu_deint": "1", "drop_corrupt": "1"})
        self.assertIn("bwdif_cuda=1", body)
        self.assertRegex(body, r"discardcorrupt -i")

    def test_gpu_deinterlace_is_skipped_when_it_cannot_work(self):
        self.assertNotIn("bwdif_cuda", self.batch_for({"gpu_deint": "1"}, has_filter=False))
        self.assertNotIn("bwdif_cuda", self.batch_for({"gpu_deint": "1"}, row={"no_gpu_deint": True}))

    def test_every_toggle_has_a_description(self):
        for _key, label, default in m.SETTING_TOGGLES:
            with self.subTest(label=label):
                self.assertIn(default, ("0", "1"))
                self.assertTrue(any(label.startswith(tip) for tip in m.MENU_TIPS))


if __name__ == "__main__":
    unittest.main()
