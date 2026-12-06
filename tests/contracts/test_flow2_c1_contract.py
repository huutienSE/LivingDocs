"""Schema, semantic identity and cross-language C1 vectors (no business E2E)."""

import copy
import json
from pathlib import Path
import sys
import unittest

from jsonschema import ValidationError

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import validate_flow2_c1 as c1  # noqa: E402


class C1ContractTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.events = json.loads(c1.VALID.read_text(encoding="utf-8"))["events"]
        cls.check = c1.validator()

    def test_all_positive_fixtures(self):
        for name, event in self.events.items():
            with self.subTest(name=name):
                c1.validate_event(event, self.check)

    def test_all_negative_fixtures(self):
        specifications = json.loads(c1.INVALID.read_text(encoding="utf-8"))["mutations"]
        for spec in specifications:
            with self.subTest(name=spec["name"]):
                with self.assertRaises((ValidationError, ValueError)):
                    c1.validate_event(c1.mutate(self.events[spec["base"]], spec), self.check)

    def test_pr_number_and_target_ref_must_match(self):
        event = copy.deepcopy(self.events["pr"])
        event["source"]["targetRef"] = "refs/pull/43/head"
        with self.assertRaisesRegex(ValueError, "disagree"):
            c1.validate_event(event, self.check)

    def test_equal_base_head_is_not_a_change(self):
        event = copy.deepcopy(self.events["push"])
        event["source"]["comparison"]["baseSha"] = event["source"]["comparison"]["headSha"]
        with self.assertRaisesRegex(ValueError, "no change"):
            c1.validate_event(event, self.check)

    def test_stable_retry_and_payload_conflict(self):
        original = self.events["push"]
        self.assertEqual("RETRY", c1.classify_duplicate(original, copy.deepcopy(original)))
        changed = copy.deepcopy(original)
        changed["scope"]["policyRevision"] += 1
        self.assertEqual("CONFLICT", c1.classify_duplicate(original, changed))

    def test_pr_and_official_do_not_dedupe_same_head(self):
        pr, push = self.events["pr"], self.events["push"]
        self.assertEqual(pr["source"]["comparison"]["headSha"], push["source"]["comparison"]["headSha"])
        self.assertNotEqual(c1.occurrence_key(pr), c1.occurrence_key(push))

    def test_distinct_comparisons_and_recurring_transition(self):
        push, reverse, recur = (self.events[name] for name in ("push", "reverse", "recur"))
        self.assertNotEqual(c1.semantic_fingerprint(push), c1.semantic_fingerprint(reverse))
        self.assertEqual(c1.semantic_fingerprint(push), c1.semantic_fingerprint(recur))
        self.assertNotEqual(c1.occurrence_key(push), c1.occurrence_key(recur))
        self.assertEqual("DISTINCT", c1.classify_duplicate(push, recur))

    def test_same_occurrence_new_event_id_is_not_same_event(self):
        event = copy.deepcopy(self.events["push"])
        event["eventId"] = "99999999-9999-4999-8999-999999999999"
        self.assertEqual("SAME_OCCURRENCE", c1.classify_duplicate(self.events["push"], event))

    def test_canonical_cross_language_vector(self):
        push = self.events["push"]
        self.assertEqual(
            '["22222222-2222-4222-8222-222222222222","33333333-3333-4333-8333-333333333333",'
            '"44444444-4444-4444-8444-444444444444","OFFICIAL_PROCESSING","TRACKED_BRANCH",'
            '"refs/heads/main","PUSH_BEFORE_AFTER","' + 'a' * 40 + '","' + 'b' * 40 + '"]',
            c1.canonical_bytes(c1.identity_fields(push)).decode("utf-8"),
        )
        self.assertEqual("ae0a7ea70c3e9e067cf34faf048f2945abb647bab86c3984a266ed27d40f797b", c1.semantic_fingerprint(push))
        self.assertEqual("2b81c5c6c108ddc9acca98895bfe4b9fd5d406be500c2cc70201f10efdca62b7", c1.occurrence_key(push))
        self.assertEqual("v1:15719200805fc04bb229bfec543eeb177195f51a83576343501ad1cd4099942a", c1.partition_key(push))

    def test_partition_key_ignores_generation_but_tracks_target(self):
        self.assertEqual(c1.partition_key(self.events["push"]), c1.partition_key(self.events["recur"]))
        self.assertNotEqual(c1.partition_key(self.events["pr"]), c1.partition_key(self.events["push"]))

    def test_stale_currentness_is_not_inferred_from_offset_or_timestamp(self):
        older = self.events["push"]
        newer = copy.deepcopy(older)
        newer["eventId"] = "99999999-9999-4999-8999-999999999999"
        newer["source"]["targetGeneration"] = 5
        newer["occurredAt"] = "2020-01-01T00:00:00Z"
        self.assertNotEqual(c1.occurrence_key(older), c1.occurrence_key(newer))
        # C1 can carry a generation but cannot prove authoritative source currentness.
        self.assertEqual(c1.semantic_fingerprint(older), c1.semantic_fingerprint(newer))


if __name__ == "__main__":
    unittest.main()
