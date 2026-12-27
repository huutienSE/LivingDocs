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


CHAIN_VALUES = (
    "JSX_CALLBACK", "EFFECT_GET_DEFAULT_BASE", "CONDITIONAL_REUSE_OR_CREATE",
    "RESTORE_FIELDS_AND_KEYED_ITEMS", "FIRST_MISSING_KEY", "NO_GAP_LAST_ITEM",
    "PRINCIPAL_PARAMETER_NULL_FILTER_DESC_FIRST", "RETURN_RECORD_OR_NULL",
)


def is_chain(candidate):
    return (len(candidate.source_facts) == len(CHAIN_VALUES)
            and all(f.facet == "BEHAVIOR" and f.after and f.after.value == value
                    for f, value in zip(candidate.source_facts, CHAIN_VALUES, strict=True)))


def chain_target(payload, candidate):
    source = payload.source_binding
    if source.target_kind == "PULL_REQUEST":
        return True  # SourceBinding validates PR number and PR base at admission.
    return (source.target_kind == "TRACKED_BRANCH" and source.target_ref.startswith("refs/heads/")
            and source.pr_base_sha is None and source.comparison_sha == candidate.document_bound_sha
            and source.head_sha != source.comparison_sha and candidate.claim_id == "link:" + candidate.binding_id
            and re.fullmatch(r"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}", candidate.binding_id) is not None)


def check_chain(payload, facts):
    def require(condition):
        if not condition:
            raise ContextFailure(422, "AI_POLICY_BLOCKED")

    def production(path, symbol, java):
        require(path.endswith(".java") if java else path.endswith((".js", ".jsx")))
        require(re.fullmatch(r"(?:[A-Za-z0-9_@-][A-Za-z0-9_@.-]*/)*[A-Za-z0-9_-][A-Za-z0-9_.-]*", path))
        require(not re.search(r"(?i)(^|/)(tests?|__tests__|specs?|__specs__)/|(?:Tests?|Spec)\.java$|\.(test|spec)\.jsx?$", path))
        require(re.fullmatch(r"[A-Za-z_$][A-Za-z0-9_$.]{0,255}", symbol))
        allowed_text(path, 512)
        allowed_text(symbol, 512)

    require(len(payload.candidates) == 1 and chain_target(payload, payload.candidates[0])
            and payload.task_kind == "DOCUMENT_UPDATE_SUGGESTION")
    require(facts[0].before and facts[0].before.value == "REACT_EFFECT"
            and facts[0].before.sha == payload.source_binding.comparison_sha)
    expected = [(), (False, False, True), (False, False), (True,), (False,), (False,), (True, True, True), (True,)]
    for i, fact in enumerate(facts):
        production(fact.path, fact.symbol, i >= 6)
        require(i == 0 or fact.before is None)
        require(fact.after.sha == payload.source_binding.head_sha and len(fact.supports) == len(expected[i]))
        for side in (fact.before, fact.after):
            if side:
                require(side.start_line and side.end_line and side.start_line <= side.end_line and side.signature is None)
        for loc, java in zip(fact.supports, expected[i], strict=True):
            production(loc.path, loc.symbol, java)
            require(loc.sha == payload.source_binding.head_sha and loc.start_line <= loc.end_line)
    require(facts[1].supports[0].symbol == facts[1].symbol and facts[1].supports[2] == facts[6].supports[0])
    require(facts[3].supports[0] == facts[7].supports[0])
    require(facts[0].path == facts[1].path == facts[3].path == facts[5].path)
    for loc, fact in ((facts[4].supports[0], facts[3]), (facts[5].supports[0], facts[4]), (facts[6].supports[2], facts[7])):
        require((loc.path, loc.symbol, loc.start_line, loc.end_line) ==
                (fact.path, fact.symbol, fact.after.start_line, fact.after.end_line))
    creator = facts[2].supports[1]
    require(creator.path == facts[0].path and creator.start_line <= facts[0].after.start_line
            <= facts[0].after.end_line <= creator.end_line)


def safe_edit(quote, replacement):
    """Generated edits are plain prose with exact preservation of existing emphasis."""
    allowed_text(quote, 800)
    allowed_text(replacement, 800)
    if (not replacement.strip() or replacement != replacement.strip() or replacement == quote
            or any(unicodedata.category(c) in {"Cf", "Cc", "Zl", "Zp"} for c in replacement)
            or re.search(r"(?i)[<>\[\]{}#_|~`\\]|https?:|www\.|javascript:|data:|\d|[:;=]", replacement)
            or re.search(r"(?i)\b(admin|permissions?|password|token|access|billing|payment|delete|automatically submits?|"
                         r"scores?|grading|guarantee|always|quyền|xóa|xoá|mật khẩu|thanh toán|tính điểm|điểm|"
                         r"bảo đảm|luôn luôn|tự động nộp|vĩnh viễn|bắt buộc)\b", replacement)):
        return False
    emphasis = r"\*\*[^*\n]+\*\*"
    return (re.findall(emphasis, quote) == re.findall(emphasis, replacement)
            and all("*" not in re.sub(emphasis, "", s) for s in (quote, replacement)))


def execution_evidence(payload):
    """Admit only typed facts from scoped production paths."""
    allowed_text(payload.source_binding.target_ref, 512)
    for candidate in payload.candidates:
        chain = is_chain(candidate)
        if chain:
            check_chain(payload, candidate.source_facts)
        elif any(f.supports for f in candidate.source_facts):
            raise ContextFailure(422, "AI_POLICY_BLOCKED")
        for heading in candidate.section_path:
            allowed_text(heading, 640)
        for fact in candidate.source_facts:
            if chain:
                continue
            parts = fact.path.split("/")
            script = fact.path.endswith((".js", ".jsx"))
            allowed_script = script and fact.facet == "BEHAVIOR" and fact.before is not None and fact.after is not None
            if allowed_script:
                allowed_script = (
                    payload.source_binding.target_kind == "PULL_REQUEST"
                    and fact.before.value == "REACT_EFFECT"
                    and fact.after.value == "JSX_CALLBACK"
                    and all(side.start_line is not None and side.end_line is not None and side.signature is None
                            for side in (fact.before, fact.after))
                    and re.fullmatch(r"[A-Za-z_$][A-Za-z0-9_$.]{1,160}", fact.symbol) is not None
                    and not any(part.lower() in {"test", "tests", "__tests__", "spec", "specs", "__specs__"}
                                for part in parts)
                    and re.search(r"\.(test|spec)\.jsx?$", fact.path, re.IGNORECASE) is None
                )
            if (not (fact.path.endswith(".java") or allowed_script) or "\\" in fact.path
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
