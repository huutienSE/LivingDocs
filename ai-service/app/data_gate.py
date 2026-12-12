"""Bounded content validation before any provider request."""
import hashlib
import re
import unicodedata
from dataclasses import dataclass

from .context_contracts import ContextFailure, Snapshot

MAX_SOURCE_BYTES = 262144
MAX_CHUNK_BYTES = 2048
MAX_CHUNKS = 256
POLICY_VERSION = "s05-context-policy-v1"
CHUNKING_VERSION = "s05-markdown-sections-v1"

DENIED = re.compile(
    r"-----BEGIN [A-Z ]*PRIVATE KEY-----"
    r"|\b(?:gh[pousr]_[a-z0-9]{20,}|github_pat_[a-z0-9_]{20,}|AKIA[A-Z0-9]{16}|sk-[a-z0-9_-]{15,})\b"
    r"|\beyJ[a-zA-Z0-9_-]{8,}\.[a-zA-Z0-9_-]{8,}\.[a-zA-Z0-9_-]{8,}\b"
    r"|\b(?:bearer|basic)\s+[a-z0-9_./+=-]{16,}\b"
    r"|\b(?:password|passwd|pwd|client[_-]?secret|api[_-]?key|access[_-]?token|"
    r"private[_-]?key|secret[_-]?key|database[_-]?url|db[_-]?password|aws[_-]?secret[_-]?access[_-]?key)"
    r"""\s*["']{0,2}\s*[:=]\s*\S"""
    r"|\b[a-z0-9._%+-]+@[a-z0-9.-]+\.[a-z]{2,}\b"
    r"|\b\d{3}-\d{2}-\d{4}\b"
    r"|\b(?:ssn|national\s+id|credit\s+card|phone\s+number|customer\s+id|patient\s+id)\s*[:=]\s*\S"
    r"|(?<!\w)(?:\.env(?:\.[\w-]+)?|application\.properties|config\.ya?ml)(?!\w)"
    r"|<\s*(?:script|iframe|object|embed)\b",
    re.IGNORECASE,
)


@dataclass(frozen=True)
class Chunk:
    section_path: list[str]
    text: str


def allowed_text(text: str, limit: int):
    if not isinstance(text, str) or not text.strip():
        raise ContextFailure(422, "AI_POLICY_BLOCKED")
    try:
        oversized = len(text.encode("utf-8")) > limit
    except UnicodeError as error:
        raise ContextFailure(422, "AI_POLICY_BLOCKED") from error
    if oversized:
        raise ContextFailure(413, "CONTENT_LIMIT_EXCEEDED")
    normalized = unicodedata.normalize("NFKC", text)
    detectable = "".join(ch for ch in normalized if unicodedata.category(ch) != "Cf")
    if any(ch not in "\n\r\t" and unicodedata.category(ch) == "Cc" for ch in text) or DENIED.search(detectable):
        raise ContextFailure(422, "AI_POLICY_BLOCKED")


def content_chunks(snapshot: Snapshot) -> list[Chunk]:
    text = snapshot.text
    allowed_text(text, MAX_SOURCE_BYTES)
    fmt = snapshot.format.encode("ascii")
    raw = text.encode("utf-8")
    digest = hashlib.sha256(b"LD-CONTENT-v1\0" + len(fmt).to_bytes(4, "big") + fmt
                            + len(raw).to_bytes(8, "big") + raw).hexdigest()
    if digest != snapshot.content_hash or snapshot.hash_algorithm != "LD-CONTENT-v1/SHA-256":
        raise ContextFailure(422, "PUBLISHED_CONTENT_HASH_MISMATCH")
    headings: list[tuple[int, str]] = []
    path: list[str] = []
    buffer = ""
    byte_count = 0
    chunks: list[Chunk] = []
    fenced = False

    def flush():
        nonlocal buffer, byte_count
        if buffer.strip():
            chunks.append(Chunk(path.copy(), buffer))
            if len(chunks) > MAX_CHUNKS:
                raise ContextFailure(413, "CONTENT_LIMIT_EXCEEDED")
        buffer = ""
        byte_count = 0

    for line in text.splitlines(keepends=True):
        if snapshot.format == "MARKDOWN":
            if line.lstrip().startswith(("```", "~~~")):
                fenced = not fenced
            heading = None if fenced else re.fullmatch(r"(#{1,6})[ \t]+([^\r\n]+)", line.rstrip("\r\n"))
            if heading:
                flush()
                level = len(heading[1])
                headings = [(old_level, name) for old_level, name in headings if old_level < level]
                headings.append((level, heading[2][:160]))
                path = [name for _, name in headings]
        line_size = len(line.encode("utf-8"))
        if line_size <= MAX_CHUNK_BYTES:
            if byte_count + line_size > MAX_CHUNK_BYTES:
                flush()
            buffer += line
            byte_count += line_size
        else:
            for char in line:
                char_size = len(char.encode("utf-8"))
                if byte_count + char_size > MAX_CHUNK_BYTES:
                    flush()
                buffer += char
                byte_count += char_size
    flush()
    return chunks


def execution_evidence(payload):
    """Allow only structured facts from relative Java source paths for the v1 analyzer."""
    allowed_text(payload.source_binding.target_ref, 512)
    for candidate in payload.candidates:
        for heading in candidate.section_path:
            allowed_text(heading, 640)
        for fact in candidate.source_facts:
            parts = fact.path.split("/")
            if (not fact.path.endswith(".java") or "\\" in fact.path
                    or any(not part or part.startswith(".") or not re.fullmatch(r"[A-Za-z0-9_$.-]+", part)
                           for part in parts)):
                raise ContextFailure(422, "AI_POLICY_BLOCKED")
            allowed_text(fact.path, 512)
            allowed_text(fact.symbol, 512)
            for side in (fact.before, fact.after):
                if side is not None:
                    allowed_text(side.value, 800)
                    if side.signature is not None:
                        allowed_text(side.signature, 800)
