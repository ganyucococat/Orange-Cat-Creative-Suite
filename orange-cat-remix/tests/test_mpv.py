"""libmpv preview engine tests (mock libmpv on Linux)."""

import os
import shutil
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "src"))

import mpv_player


class TestMpvPlayer(unittest.TestCase):
    def test_candidates_include_bundled_tools(self):
        candidates = mpv_player.libmpv_candidates(ROOT)
        self.assertTrue(any(c.parent.name == "tools" for c in candidates))

    def test_missing_libmpv_raises_unavailable(self):
        with tempfile.TemporaryDirectory() as tmp:
            old = os.environ.get("ETM_LIBMPV")
            os.environ["ETM_LIBMPV"] = str(Path(tmp) / "nope.dll")
            try:
                with self.assertRaises(mpv_player.MpvUnavailable):
                    mpv_player.MpvPlayer.create(123, main_dir=tmp)
            finally:
                if old is None:
                    os.environ.pop("ETM_LIBMPV", None)
                else:
                    os.environ["ETM_LIBMPV"] = old

    def test_mock_libmpv_roundtrip(self):
        gcc = shutil.which("gcc")
        if not gcc or sys.platform.startswith("win"):
            self.skipTest("mock libmpv needs gcc on Linux")
        tmp = Path(tempfile.mkdtemp())
        mock = tmp / "libmpv-mock.so"
        subprocess.run(
            [gcc, "-shared", "-fPIC", "-o", str(mock),
             str(ROOT / "tests" / "mock_libmpv.c"), "-lpthread"],
            check=True, capture_output=True)
        log = tmp / "mock.log"
        log.write_text("")
        old_env = {k: os.environ.get(k)
                   for k in ("ETM_LIBMPV", "MOCK_MPV_LOG")}
        os.environ["ETM_LIBMPV"] = str(mock)
        os.environ["MOCK_MPV_LOG"] = str(log)
        events = []
        try:
            player = mpv_player.MpvPlayer.create(
                424242, main_dir=tmp,
                on_position=lambda t: events.append(("pos", t)),
                on_pause_changed=lambda v: events.append(("pause", v)),
                on_file_loaded=lambda: events.append(("loaded",)))
            try:
                self.assertTrue(player.load("/tmp/ep 13.mkv", paused=True))
                time.sleep(0.3)
                player.play()
                time.sleep(0.2)
                player.seek(123.456, exact=True)
                time.sleep(0.2)
                player.seek(200, exact=False)
                time.sleep(0.2)
                player.set_volume(55)
                player.pause()
                time.sleep(0.2)
            finally:
                player.close()
        finally:
            for key, value in old_env.items():
                if value is None:
                    os.environ.pop(key, None)
                else:
                    os.environ[key] = value
        self.assertIn(("loaded",), events)
        self.assertIn(("pos", 123.456), events)
        self.assertIn(("pause", False), events)
        text = log.read_text()
        for needle in ("option wid 424242", "option hwdec auto-safe",
                       "loadfile|/tmp/ep 13.mkv|replace|",
                       "seek|123.456|absolute+exact|",
                       "seek|200.000|absolute+keyframes|",
                       "property volume 55"):
            self.assertIn(needle, text)


if __name__ == "__main__":
    unittest.main()
