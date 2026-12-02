"""エンコード後の診断(ffmpegのログの読み取り)のうち、壊れたパケットの「場所」の求めかた"""
import unittest

from support import m, Case

START = 3979.139033            # 録画のtsは、0秒からではなく、放送の時計の途中から始まる
DURATION = "00:25:03.74"       # 1503.74 秒


def dts_at(seconds):
    return int(round((START + seconds) * 90000))


def encode_pass(corrupt_at, last_progress="00:25:02.69"):
    """1回目(エンコード)のログ。入力を開いたときと、変換の途中の2回、同じ壊れたパケットの知らせが出る"""
    return [
        f"[mpegts @ 000001] Packet corrupt (stream = 1, dts = {dts_at(corrupt_at)}).",
        "Input #0, mpegts, from 'H:\\rec\\00001.m2ts':",
        f"  Duration: {DURATION}, start: {START}, bitrate: 13595 kb/s",
        "frame=  100 fps=489 q=31.0 size=    1024kB time=00:00:04.00 bitrate=1396.2kbits/s speed=8.16x",
        f"frame=90011 fps=489 q=35.0 size=  254720kB time={last_progress} bitrate=1388.6kbits/s speed=8.16x",
        "[mpegts @ 000001] PES packet size mismatch",
        f"[mpegts @ 000001] Packet corrupt (stream = 1, dts = {dts_at(corrupt_at)}).",
        "frame=90086 fps=489 q=31.0 Lsize=  254988kB time=00:25:03.66 bitrate=1389.2kbits/s speed=8.16x",
    ]


def merge_pass(corrupt_at, last_progress="00:20:01.31"):
    """2回目(音声・字幕の合体)のログ。速いので、進みぐあいは数分ぶんに1回しか出ない"""
    return [
        "Input #0, matroska,webm, from 'H:\\rec\\00001.m2ts.mkv':",
        f"  Duration: {DURATION}, start: 0.000000, bitrate: 1389 kb/s",
        f"[mpegts @ 000002] Packet corrupt (stream = 1, dts = {dts_at(corrupt_at)}).",
        "Input #1, mpegts, from 'H:\\rec\\00001.m2ts':",
        f"  Duration: {DURATION}, start: {START}, bitrate: 13595 kb/s",
        "frame=67429 fps=19096 q=-1.0 size=  217856kB time=00:16:56.69 bitrate=1755.4kbits/s speed= 288x",
        f"frame=78506 fps=19454 q=-1.0 size=  251648kB time={last_progress} bitrate=1716.0kbits/s speed= 298x",
        "[mpegts @ 000002] PES packet size mismatch",
        f"[mpegts @ 000002] Packet corrupt (stream = 3, dts = {dts_at(corrupt_at - 0.5)}).",
        "frame=90086 fps=19901 q=-1.0 Lsize=  279733kB time=00:21:43.11 bitrate=1758.5kbits/s speed= 288x",
    ]


class PacketCorruptTime(Case):
    def test_end_of_recording_is_not_reported_as_mid_program(self):
        """録画の最後の切れ目(終わりの0.3秒前)の壊れたパケットは、合体のときの進みぐあいが20分の所でも、末尾として無視する"""
        label, issues = m.analyze_ffmpeg_log(encode_pass(1503.4) + merge_pass(1503.4), 0)
        self.assertEqual(label, "OK", issues)

    def test_real_damage_in_the_middle_is_still_reported_at_its_own_time(self):
        """本編の途中(10分の所)の壊れたパケットは、これまでどおり要確認。場所は、進みぐあいではなく、パケットの時刻"""
        label, issues = m.analyze_ffmpeg_log(encode_pass(600.0) + merge_pass(600.0), 0)
        self.assertEqual(label, "要確認")
        times = [t for _category, _count, entries in issues for t, _text in entries]
        self.assertTrue(times and all(abs(t - 600.0) < 2.0 for t in times), times)

    def test_without_start_time_falls_back_to_progress(self):
        """入力の始まりの時刻が分からないとき(形式がtsでない など)は、これまでどおり、進みぐあいの時刻を使う"""
        lines = [
            "Input #0, matroska,webm, from 'x.mkv':",
            f"  Duration: {DURATION}, start: 0.000000, bitrate: 1389 kb/s",
            "frame=  100 fps=489 q=31.0 size=    1024kB time=00:10:00.00 bitrate=1396.2kbits/s speed=8.16x",
            "[mpegts @ 000001] PES packet size mismatch",
            f"[mpegts @ 000001] Packet corrupt (stream = 1, dts = {dts_at(1503.4)}).",
            "frame=90086 fps=489 q=31.0 Lsize=  254988kB time=00:25:03.66 bitrate=1389.2kbits/s speed=8.16x",
        ]
        label, issues = m.analyze_ffmpeg_log(lines, 0)
        self.assertEqual(label, "要確認")
        times = [t for _category, _count, entries in issues for t, _text in entries]
        self.assertTrue(all(abs(t - 600.0) < 1.0 for t in times), times)

    def test_wrapped_clock_value_is_not_used(self):
        """時計が1周した・別の入力の値、のように、録画の長さから大きく外れる時刻は使わない"""
        lines = encode_pass(1503.4)
        lines[-2] = "[mpegts @ 000001] Packet corrupt (stream = 1, dts = 12345)."
        lines[0] = "[mpegts @ 000001] Probing"
        label, issues = m.analyze_ffmpeg_log(lines, 0)
        times = [t for _category, _count, entries in issues for t, _text in entries]
        self.assertTrue(all(abs(t - 1502.69) < 1.0 for t in times), (label, times))


class StreamEnd(Case):
    """2番組が地続きの録画: 2本目の音声が、映像より90秒早く終わる。その最後のパケットは切れていて、
    ffmpegは、録画を読み終えたときに、それを「壊れている」と知らせる(合体のときの進みぐあいは、20分の所)"""

    def lines(self):
        merge = merge_pass(1503.4)
        merge[-2] = f"[mpegts @ 000002] Packet corrupt (stream = 3, dts = {dts_at(1413.03)})."
        return encode_pass(1503.4) + merge

    def test_last_packet_of_an_early_ending_stream_is_ignored(self):
        label, issues = m.analyze_ffmpeg_log(self.lines(), 0, stream_ends=[1503.5, 1503.4, 1413.0, 1412.2])
        self.assertEqual(label, "OK", issues)

    def test_without_stream_info_it_is_reported_at_the_packet_time(self):
        """ストリームの終わりが分からないとき(おまかせ以外)は要確認のまま。ただし場所は、進みぐあい(20:01)ではなく、パケットの時刻(23:33)"""
        label, issues = m.analyze_ffmpeg_log(self.lines(), 0)
        self.assertEqual(label, "要確認")
        times = [t for _category, _count, entries in issues for t, _text in entries]
        self.assertTrue(times and all(abs(t - 1413.03) < 1.0 for t in times), times)

    def test_damage_elsewhere_in_that_stream_is_still_reported(self):
        """同じストリームでも、終わりから離れた所(10分の所)の壊れたパケットは、要確認"""
        lines = self.lines()
        lines[-2] = f"[mpegts @ 000002] Packet corrupt (stream = 3, dts = {dts_at(600.0)})."
        label, _issues = m.analyze_ffmpeg_log(lines, 0, stream_ends=[1503.5, 1503.4, 1413.0, 1412.2])
        self.assertEqual(label, "要確認")

    def test_stream_end_times_are_relative_to_the_recording_start(self):
        streams = [{"container_start": START, "first_time": START + 0.3, "last_time": START + 1503.4},
                   {"container_start": START, "first_time": START + 0.1, "last_time": START + 1413.0},
                   {"container_start": START, "first_time": None, "last_time": None}]
        ends = m.stream_end_times(streams)
        self.assertEqual([round(t, 1) for t in ends], [1503.4, 1413.0])
        self.assertEqual(m.stream_end_times(None), [])


if __name__ == "__main__":
    unittest.main()
