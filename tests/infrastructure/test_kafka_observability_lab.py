"""Lab safety tests; real broker round-trip is the separate verify command."""

import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
import kafka_observability_lab as lab  # noqa: E402


class LabSafetyTest(unittest.TestCase):
    def make_state(self):
        topic, group = lab.names("abcdef123456")
        return {"runId": "abcdef123456", "topic": topic, "group": group,
                "replayGroups": [], "clusterId": lab.EXPECTED_CLUSTER_ID,
                "bootstrap": "127.0.0.1:9092", "partitions": 1,
                "messages": [], "committed": {"0": 0}}

    def test_only_lab_namespace(self):
        state = self.make_state()
        lab.validate_state(state)
        state["topic"] = "livingdocs.repository.events.v1"
        with self.assertRaisesRegex(ValueError, "lab run"):
            lab.validate_state(state)

    def test_replay_group_guard(self):
        state = self.make_state()
        state["replayGroups"] = ["livingdocs.s03.repository-events.v1"]
        with self.assertRaisesRegex(ValueError, "non-lab"):
            lab.validate_state(state)

    def test_cluster_and_bootstrap_guard(self):
        state = self.make_state()
        state["clusterId"] = "another-cluster"
        with self.assertRaisesRegex(ValueError, "cluster ID"):
            lab.validate_state(state)
        state = self.make_state()
        state["bootstrap"] = "remote.example.com:9092"
        with self.assertRaisesRegex(ValueError, "local"):
            lab.validate_state(state)

    def test_state_cannot_overwrite_active_run(self):
        state = self.make_state()
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "state.json"
            lab.save_state(path, state, create=True)
            with self.assertRaises(FileExistsError):
                lab.save_state(path, state, create=True)
            self.assertEqual(state, json.loads(path.read_text()))

    def test_cleanup_refuses_non_lab_state_before_network(self):
        state = self.make_state()
        state["topic"] = "business-topic"
        with patch.object(lab, "admin_for") as admin:
            with self.assertRaises(ValueError):
                lab.cleanup(state, Path("unused"))
            admin.assert_not_called()

    def test_wrong_live_cluster_rejected(self):
        with patch.object(lab, "KafkaAdminClient") as constructor:
            constructor.return_value.describe_cluster.return_value = {"cluster_id": "other"}
            with self.assertRaisesRegex(ValueError, "mismatch"):
                lab.admin_for("127.0.0.1:9092", lab.EXPECTED_CLUSTER_ID)
            constructor.return_value.close.assert_called_once()

    def test_only_contiguous_processed_prefix_can_be_committed(self):
        self.assertEqual({0: 3, 1: 1}, lab.contiguous_next_offsets(
            {0: 1, 1: 0}, {(0, 1), (0, 2), (1, 0)}
        ))
        with self.assertRaisesRegex(AssertionError, "noncontiguous"):
            lab.contiguous_next_offsets({0: 1}, {(0, 1), (0, 3)})


if __name__ == "__main__":
    unittest.main()
