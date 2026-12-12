"""DocumentPublished wire format and Java/Python partition-key compatibility."""

import hashlib
import json
from pathlib import Path
import unittest

from jsonschema import Draft202012Validator, FormatChecker

EVENTS = Path(__file__).resolve().parents[2] / "contracts" / "events"
FIXTURES = EVENTS / "fixtures" / "document-published"


class DocumentPublishedTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        schema = json.loads((EVENTS / "document-published.v1.schema.json").read_text(encoding="utf-8"))
        Draft202012Validator.check_schema(schema)
        cls.validator = Draft202012Validator(schema, format_checker=FormatChecker())
        cls.event = json.loads((FIXTURES / "valid.json").read_text(encoding="utf-8"))

    def test_valid_targets(self):
        self.validator.validate(self.event)
        self.validator.validate(dict(self.event, targetKind="TRACKED_BRANCH",
                                     targetRef="refs/heads/main", sourceLinks=[]))

    def test_invalid_and_unknown_fields(self):
        mutations = json.loads((FIXTURES / "invalid.json").read_text(encoding="utf-8"))["mutations"]
        link = self.event["sourceLinks"][0]
        for mutation in mutations + [{"sourceLinks": [dict(link, token="extra")]},
                                     {"sourceLinks": [dict(link, sourcePath="../secret")]}]:
            with self.subTest(mutation=mutation):
                self.assertFalse(self.validator.is_valid(self.event | mutation))

    def test_required_fields(self):
        for key in self.event:
            with self.subTest(key=key):
                stripped = self.event.copy()
                del stripped[key]
                self.assertFalse(self.validator.is_valid(stripped))

    def test_partition_key_vector(self):
        fields = ("tenantId", "workspaceId", "repositoryConnectionId", "documentId")
        encoded = json.dumps([self.event[f] for f in fields], separators=(",", ":"), ensure_ascii=False)
        self.assertEqual("v1:" + hashlib.sha256(encoded.encode("utf-8")).hexdigest(),
                         "v1:41fd896b5726e077f65e77ff58cde1547983e9e0bc944d215bb45deac76a1500")
