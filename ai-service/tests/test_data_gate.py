import hashlib
import unittest
from uuid import uuid4

from app.context_contracts import ContextFailure, Snapshot
from app.data_gate import allowed_text, content_chunks


def snapshot(text, **changes):
    fmt = b"MARKDOWN"
    raw = text.encode()
    digest = hashlib.sha256(b"LD-CONTENT-v1\0" + len(fmt).to_bytes(4, "big") + fmt
                            + len(raw).to_bytes(8, "big") + raw).hexdigest()
    return Snapshot(document_id=uuid4(), eligibility="INDEXABLE", document_version_id=uuid4(),
                    version_no=1, version_revision=6, content_revision_id=uuid4(), content_hash=digest,
                    hash_algorithm="LD-CONTENT-v1/SHA-256", source_sha="a" * 40, source_target_kind="TRACKED_BRANCH",
                    source_target_ref="refs/heads/main", source_config_revision="test", format="MARKDOWN",
                    snapshot_fingerprint="b" * 64, text=text).model_copy(update=changes)


class DataGateTest(unittest.TestCase):
    def test_chunker_is_utf8_bounded_and_exact(self):
        text = "# Overview\n" + "đ" * 1400 + "\n## Retry\nThe retry limit is five."
        chunks = content_chunks(snapshot(text))
        self.assertTrue(all(len(chunk.text.encode()) <= 2048 for chunk in chunks))
        self.assertEqual(chunks[-1].section_path, ["Overview", "Retry"])
        self.assertEqual("".join(chunk.text for chunk in chunks), text)

    def test_blocks_before_embedding(self):
        for text in ("password: ExampleOnly", "person@example.test", "Read the .env file",
                     "client_secret = harmless-example", "a\x00b", "<script>something</script>",
                     '"access_token": "test-only-secret"'):
            with self.subTest(text=text), self.assertRaises(ContextFailure) as rejected:
                allowed_text(text, 4096)
            self.assertEqual(rejected.exception.code, "AI_POLICY_BLOCKED")

    def test_content_hash_mismatch_fails_closed(self):
        with self.assertRaises(ContextFailure) as rejected:
            content_chunks(snapshot("Guide").model_copy(update={"text": "Modified guide"}))
        self.assertEqual(rejected.exception.code, "PUBLISHED_CONTENT_HASH_MISMATCH")
