from datetime import date, timedelta
import json
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "scripts"))
import update_gist as app
from wallpaper_schedule import collection_for, load_config


class EditableScheduleTests(unittest.TestCase):
    def test_initial_calendar_matches_legacy_calendar_every_day(self):
        config = load_config(app.CONFIG_PATH, app.validate_playlist)
        day = date(2024, 1, 1)
        while day < date(2036, 1, 1):
            self.assertEqual(collection_for(config, day), app.season_for(day), day)
            day += timedelta(days=1)

    def test_first_match_wraparound_and_fallback(self):
        config = {"fallback": "fall", "rules": [
            {"collection": "holiday", "start": "12-24", "end": "12-26"},
            {"collection": "winter", "start": "12-01", "end": "02-29"},
        ]}
        for value, expected in (("2026-12-25", "holiday"), ("2027-02-28", "winter"),
                                ("2028-02-29", "winter"), ("2027-03-01", "fall")):
            self.assertEqual(collection_for(config, date.fromisoformat(value)), expected)

    def test_job_publishes_selected_custom_collection_to_existing_updater(self):
        playlist = [{"title": "Snow", "url_1080p": "https://media.test/snow.mp4"}]
        config = {"version": 1, "fallback": "my-clips", "rules": [],
                  "collections": {"my-clips": {"name": "My clips", "items": playlist}}}
        with TemporaryDirectory() as directory:
            path = Path(directory) / "settings.json"
            path.write_text(json.dumps(config))
            with patch.object(app, "CONFIG_PATH", path), patch.dict(app.os.environ, {"GIST_TOKEN": "mock-token"}):
                with patch.object(app, "update_gist") as update:
                    self.assertEqual(app.main(["--apply"]), 0)
                    update.assert_called_once_with(playlist, "mock-token", None)
                config["collections"]["my-clips"]["items"] = []
                path.write_text(json.dumps(config))
                with patch.object(app, "update_gist") as update, self.assertRaisesRegex(ValueError, "empty"):
                    app.main(["--apply"])
                update.assert_not_called()
