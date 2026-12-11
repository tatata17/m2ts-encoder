"""「おまかせ」の自動判定のうち、映像が2本以上入っている録画(本チャンネルとサブチャンネルの映像が並んで入っている形)"""
import json
import unittest

from support import m, Case

AUTO = {"auto": True, "auto_select": True}


def stream(index, kind, pid, packets, **more):
    codec = {"video": "mpeg2video", "audio": "aac", "subtitle": "arib_caption"}[kind]
    base = {"index": index, "pid": pid, "type": kind, "codec": codec, "packets": packets, "in_program": True,
            "width": None, "height": None, "field_order": "", "fps": 0.0, "channels": None, "sample_rate": None,
            "first_time": 0.0, "last_time": 181.0, "max_gap": 1.0, "container_start": 0.0}
    if kind == "video":
        base.update(width=1440, height=1080, field_order="tt", fps=29.97)
    if kind == "audio":
        base.update(channels=2, sample_rate="48000")
    base.update(more)
    return base


def two_sets(hd_packets=(90, 81, 4), sd_packets=(5400, 8352, 212), pids=(0x100, 0x110, 0x130, 0x200, 0x210, 0x230)):
    """HD(1440x1080)の組と、SD(720x480)の組が、1つのファイルに入っている録画"""
    return [
        stream(0, "video", pids[0], hd_packets[0]),
        stream(1, "audio", pids[1], hd_packets[1]),
        stream(2, "subtitle", pids[2], hd_packets[2]),
        stream(5, "video", pids[3], sd_packets[0], width=720, height=480),
        stream(6, "audio", pids[4], sd_packets[1]),
        stream(7, "subtitle", pids[5], sd_packets[2]),
    ]


def judge(streams, options=AUTO):
    resolved, notes = m.resolve_auto_options(options, streams, "チャンネルX")
    return resolved, notes, m.build_ffmpeg_command(resolved)[0]


def plain(sub_more):
    """映像1本・音声1本・字幕1本の、ふつうの録画(約100分)"""
    return [
        stream(0, "video", 0x100, 360000, last_time=6004.0),
        stream(1, "audio", 0x110, 280000, last_time=6004.0),
        stream(2, "subtitle", 0x130, 4885, **sub_more),
    ]


class SparseSubtitles(Case):
    def test_regular_broadcast_is_encoded_together(self):
        """放送そのままの録画(字幕の管理データが15秒以内の間隔で入っている)は、これまでどおり同時に入れる"""
        o, notes, command = judge(plain({"last_time": 6004.0, "max_gap": 15.0}))
        self.assertFalse(o.get("sub_postmux"))
        self.assertIn("-map 0:s", command)

    def test_two_minute_gap_is_merged_afterwards(self):
        """字幕が2分空く録画は、字幕を後から合体する(同時に入れると、空いている間、映像がメモリにたまる)"""
        o, notes, command = judge(plain({"last_time": 6004.0, "max_gap": 119.9}))
        self.assertTrue(o["sub_postmux"])
        self.assertNotIn("0:s", command)
        self.assertTrue(any("最大で約2分" in note for note in notes))

    def test_gap_just_under_five_minutes(self):
        """5分にわずかに足りない空き(299.9秒)も、後から合体する(以前は5分を超えたときだけだった)"""
        o, _notes, _command = judge(plain({"last_time": 6004.0, "max_gap": 299.9}))
        self.assertTrue(o["sub_postmux"])

    def test_thirty_second_gap(self):
        o, notes, _command = judge(plain({"last_time": 6004.0, "max_gap": 29.9}))
        self.assertTrue(o["sub_postmux"])
        self.assertTrue(any("最大で30秒" in note for note in notes))

    def test_gap_format(self):
        self.assertEqual([m._fmt_gap(v) for v in (29.9, 119.4, 119.9, 299.9)], ["30秒", "119秒", "約2分", "約5分"])


WRAP = (1 << 33) / 90000.0            # 時刻の折り返し(約26時間半)


def around_wrap(start, length=885.0, sub_more=None):
    """start 秒から始まる、15分ほどの録画(字幕は1秒おき)"""
    sub = {"first_time": start + 1.0, "last_time": start + length - 1.0, "max_gap": 1.0}
    sub.update(sub_more or {})
    streams = [
        stream(0, "video", 0x100, 26500, first_time=start, last_time=start + length),
        stream(1, "audio", 0x110, 41000, first_time=start, last_time=start + length),
        stream(2, "subtitle", 0x130, 1180, **sub),
    ]
    for st in streams:
        st["container_start"] = start
    return streams


class TimestampWrap(Case):
    """録画の途中で、時刻の折り返しをまたぐとき: 字幕はあとから合体して、時刻を直す"""

    def test_recording_that_crosses_the_wrap(self):
        o, notes, command = judge(around_wrap(WRAP - 120.3))
        self.assertTrue(o["sub_ts_wrap"] and o["sub_postmux"])
        self.assertNotIn("0:s", command)                         # エンコードには、字幕を入れない
        merge = m.build_postmux_command(o)
        self.assertIn('-bsf:s "' + m.SUBTITLE_WRAP_FIX + '"', merge)
        self.assertIn("-copyts -itsoffset -%.6f" % (WRAP - 120.3), merge)
        self.assertTrue(any("折り返し" in note for note in notes))
        self.assertTrue(any("字幕の時刻を直します" in note for note in notes))

    def test_recording_before_or_after_the_wrap_is_left_alone(self):
        for start in (WRAP - 1020.1, 100.0, WRAP + 5.0, 3600.0):
            o, notes, command = judge(around_wrap(start))
            self.assertFalse(o.get("sub_ts_wrap"), start)
            self.assertFalse(o.get("sub_postmux"), start)
            self.assertIn("-map 0:s", command)
            self.assertFalse(any("折り返し" in note for note in notes))

    def test_wrap_is_noticed_even_when_ffprobe_did_not_fix_the_subtitle_times(self):
        """ffprobe も字幕の時刻を直しそこねて、折り返したあとの字幕が 0 秒あたりに見えているとき"""
        streams = around_wrap(WRAP - 120.3, sub_more={"first_time": 0.4, "last_time": WRAP - 1.0})
        streams[0]["last_time"] = streams[1]["last_time"] = None      # 映像・音声の終わりが分からなくても、気づく
        self.assertTrue(m.crosses_pts_wrap(streams))

    def test_sparse_subtitles_on_a_wrap_get_one_merge_with_the_fix(self):
        o, notes, _command = judge(around_wrap(WRAP - 400.0, sub_more={"max_gap": 45.0}))
        self.assertTrue(o["sub_ts_wrap"] and o["sub_postmux"])
        self.assertEqual(m.build_postmux_command(o).count("-bsf:s"), 1)

    def test_fix_is_not_added_without_the_wrap(self):
        o, _notes, _command = judge(plain({"last_time": 6004.0, "max_gap": 119.9}))       # まばらな字幕(折り返しは無い)
        self.assertTrue(o["sub_postmux"])
        self.assertNotIn("setts", m.build_postmux_command(o))

    def test_wrap_constant(self):
        self.assertAlmostEqual(m.PTS_WRAP_SECONDS, 95443.7176889, places=6)
        self.assertIn("8589934592", m.SUBTITLE_WRAP_FIX)                 # 2^33

class TwoVideos(Case):
    def test_content_on_the_second_set(self):
        """本編がサブチャンネル(2本目の映像)にあるとき、その映像と、同じ組の音声・字幕だけを入れる"""
        o, notes, command = judge(two_sets())
        self.assertEqual((o["video_ordinal"], o["audio_ordinals"], o["sub_ordinals"]), (1, [1], [1]))
        self.assertIn("-map 0:v:1 -map 0:a:1 -map 0:s:1 ", command)
        self.assertNotIn("-map 0:v ", command)
        self.assertNotIn("language=eng", command)                 # 音声は1本。二か国語あつかいにしない
        self.assertFalse(o["aspect"])                             # 縦横比の判断も、選んだ映像(SD)で行う
        self.assertTrue(any("本編は v:1" in note for note in notes))

    def test_content_on_the_first_set(self):
        """本編が1本目の映像にあるときも、中身のほとんど無い2本目の映像は入れない"""
        o, _notes, command = judge(two_sets(hd_packets=(5400, 8352, 212), sd_packets=(90, 81, 4)))
        self.assertEqual((o["video_ordinal"], o["audio_ordinals"], o["sub_ordinals"]), (0, [0], [0]))
        self.assertIn("-map 0:v:0 -map 0:a:0 -map 0:s:0 ", command)
        self.assertTrue(o["aspect"])

    def test_both_sets_have_content(self):
        """どちらの映像にも中身があるときは、選び分けない(これまでどおり、全部入れる)"""
        o, notes, command = judge(two_sets(hd_packets=(5400, 8352, 212)))
        self.assertNotIn("video_ordinal", o)
        self.assertNotIn("0:v:", command)
        self.assertIn("-map 0:v ", command)
        self.assertTrue(any("選び分けずに全部入れます" in note for note in notes))

    def test_unknown_pids_keep_all_audio(self):
        """PIDが分からないときは、映像だけを選ぶ。音声や字幕を、当て推量で落とさない"""
        o, _notes, command = judge(two_sets(pids=(None,) * 6, hd_packets=(90, 8000, 200)))
        self.assertEqual(o["video_ordinal"], 1)
        self.assertEqual((o["audio_ordinals"], o["sub_ordinals"]), ([0, 1], [0, 1]))
        self.assertIn("-map 0:v:1 -map 0:a:0 -map 0:a:1 ", command)

    def test_pids_in_the_same_group_keep_all_audio(self):
        o, _notes, _command = judge(two_sets(pids=(0x100, 0x110, 0x130, 0x101, 0x111, 0x131), hd_packets=(90, 8000, 200)))
        self.assertEqual((o["video_ordinal"], o["audio_ordinals"]), (1, [0, 1]))

    def test_audio_is_never_reduced_to_nothing(self):
        """本編の映像の組に音声が1本も無いときは、組の見分けが外れているとみて、音声を落とさない"""
        streams = [s for s in two_sets() if s["index"] != 6]
        o, _notes, command = judge(streams)
        self.assertEqual((o["video_ordinal"], o["audio_ordinals"]), (1, [0]))
        self.assertIn("-map 0:v:1 -map 0:a:0 ", command)

    def test_late_bilingual_audio_in_the_main_set_is_kept(self):
        """本編の組の2本目の音声(途中から始まる二か国語など)は、パケットが少なくても落とさない"""
        streams = two_sets() + [stream(8, "audio", 0x211, 500, first_time=150.0)]
        o, _notes, _command = judge(streams)
        used = sorted(o["audio_ordinals"] + o.get("audio_post_ordinals", []))
        self.assertEqual(used, [1, 2])

    def test_first_audio_only_setting(self):
        o, _notes, command = judge(two_sets(), dict(AUTO, audio_tracks="first"))
        self.assertEqual(o["audio_ordinals"], [1])
        self.assertIn("-map 0:v:1 -map 0:a:1 ", command)

    def test_manual_preset_with_auto_check_also_selects(self):
        """音声・字幕だけを自動で確かめる設定(auto_select なし)でも、映像を選ぶ"""
        o, _notes, command = judge(two_sets(), {"auto": True, "subs": True})
        self.assertEqual((o["video_ordinal"], o["audio_ordinals"], o["sub_ordinals"]), (1, [1], [1]))
        self.assertIn("-map 0:v:1 ", command)


class OneVideo(Case):
    """ふつうの録画(映像は1本)の判定は、変えない"""

    def test_single_video_is_mapped_as_before(self):
        streams = [stream(0, "video", 0x100, 5400), stream(1, "audio", 0x110, 8352), stream(2, "subtitle", 0x130, 212)]
        o, notes, command = judge(streams)
        self.assertNotIn("video_ordinal", o)
        self.assertNotIn("0:v:", command)
        self.assertIn("-map 0:v -map 0:a -map 0:s:0 ", command)
        self.assertFalse(any(note.startswith("映像 ") and "本 (" in note for note in notes))

    def test_bilingual_is_still_bilingual(self):
        streams = [stream(0, "video", 0x100, 5400), stream(1, "audio", 0x110, 8352), stream(2, "audio", 0x111, 8350)]
        o, _notes, command = judge(streams)
        self.assertNotIn("audio_ordinals", o)
        self.assertIn("language=eng", command)

    def test_cover_art_like_stream_without_size_is_not_a_second_video(self):
        streams = [stream(0, "video", 0x100, 5400), stream(1, "video", 0x101, 1, width=None, height=None),
                   stream(2, "audio", 0x110, 8352)]
        self.assertEqual(m.pick_main_video(streams), (None, [], set()))


class ProbeJson(Case):
    def test_pid_is_read_from_ffprobe_output(self):
        text = json.dumps({"programs": [{"streams": [{"index": 0}, {"index": 1}]}], "streams": [
            {"index": 0, "id": "0x100", "codec_type": "video", "codec_name": "mpeg2video", "nb_read_packets": "10",
             "width": 1440, "height": 1080, "avg_frame_rate": "30000/1001", "field_order": "tt"},
            {"index": 1, "id": "0x210", "codec_type": "audio", "codec_name": "aac", "nb_read_packets": "20"},
            {"index": 2, "codec_type": "audio", "codec_name": "aac"},                 # id が無い入れ物(mkv など)
            {"index": 3, "id": "なにか", "codec_type": "subtitle", "codec_name": "arib_caption"},
        ]})
        streams = m.parse_probe_json(text)
        self.assertEqual([s["pid"] for s in streams], [0x100, 0x210, None, None])
        self.assertEqual([s["packets"] for s in streams], [10, 20, 0, 0])

    def test_noise_check_uses_the_selected_video(self):
        """エンコード後のノイズ検査も、選んだ映像を調べる(1本目に固定しない)"""
        import inspect
        source = inspect.getsource(m.App._run_noise_inspection)
        self.assertIn('f"0:v:{video_ordinal}"', source)
        self.assertNotIn('"0:v:0"', source)


if __name__ == "__main__":
    unittest.main()
