"""Mutation tests for the offline migration report."""
import json
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import upgrade_check as check


class UpgradeTest(unittest.TestCase):
    def setUp(self):
        card = dict(title="Game", folder="root", uri="uri1", path="1.iso", size=32, kind="IMAGE", modified=123)
        self.cards = [card, dict(card, uri="uri2", path="2.iso")]
        self.prefs = "shared_prefs/x1box_prefs.xml"
        self.initial = {check.LIB: json.dumps(self.cards),
                        self.prefs: '<map><int name="release_notes_version" value="70"/>'
                                    '<int name="frame_rate_limit" value="60"/></map>'}
        self.docs = {check.LIB: json.dumps(self.cards[::-1]),
                     self.prefs: '<map><int name="frame_rate_limit" value="60"/>'
                                 '<int name="release_notes_version" value="72"/></map>'}
        self.files = {check.LIB: "cards", self.prefs: "prefs", "files/native/hdd/game": "data",
                      "files/native/states/game/slot2.hxs": "state", "shared_prefs/library_ui.xml": "ui"}

    def test_metadata_only_and_reordered_cards(self):
        check.first_launch(self.files, self.files, self.initial, self.docs)

    def test_same_count_different_sources(self):
        self.docs[check.LIB] = json.dumps([self.cards[0]] * 2)
        with self.assertRaises(RuntimeError):
            check.first_launch(self.files, self.files, self.initial, self.docs)

    def test_setting_reset_or_type_change(self):
        for changed in ['<int name="frame_rate_limit" value="120"', '<string name="frame_rate_limit" value="60"']:
            docs = dict(self.docs)
            docs[self.prefs] = docs[self.prefs].replace('<int name="frame_rate_limit" value="60"', changed)
            with self.assertRaises(RuntimeError):
                check.first_launch(self.files, self.files, self.initial, docs)

    def test_rewritten_save_slot_or_library(self):
        for name in self.files.keys() - self.docs.keys():
            with self.assertRaises(RuntimeError):
                check.first_launch(self.files, {**self.files, name: "changed"}, self.initial, self.docs)
        with self.assertRaises(RuntimeError):
            check.first_launch(self.files, {}, self.initial, self.docs)

    def test_reinstall(self):
        app = dict(uid="123", code=72, sha="apk", info="firstInstallTime=now")
        now = dict(app=app, production={})
        for change in (dict(uid="124"), dict(info="firstInstallTime=later"), dict(sha="other")):
            with self.assertRaises(RuntimeError):
                check.identity(now, dict(now, app=dict(app, **change)), {"sha256": "apk"}, 72)


if __name__ == "__main__":
    unittest.main()
