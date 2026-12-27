"""Admission, result readback and grounding for the C3 execution contract."""
from datetime import datetime, timezone
from decimal import Decimal
from hashlib import sha256
from math import isfinite
import re

from .context_contracts import ContextFailure, ScopedRetrievalRequest, Target
from .data_gate import CHUNKING_VERSION, allowed_text, content_chunks, execution_evidence, is_chain, safe_edit, chain_target
from .execution_contracts import (Assessment, BehavioralEdit, Citation, Confidence, ExecutionRequest, ExecutionResult,
                                  ExecutionState, GroundedClaim, PublishedStamp, SectionReplacement)
from .execution_repository import execution_view, fingerprint
from .workload_auth import Authority

PROMPT_VERSION = "s05-execution-prompt-v5"
CHAIN_PROMPT_VERSION = "s05-execution-chain-v2"
BEHAVIOR_PROMPT_VERSION = "s05-execution-trigger-v1"
SCHEMA_VERSION = "s05-execution-result-v1"
DATA_POLICY = "s05-execution-java-facts-v1"
BEHAVIOR_DATA_POLICY = "s05-execution-pinned-js-trigger-v1"
CONFIDENCE_POLICY = "ld-dec-020-v1"


def data_policy_for(payload):
    if any(is_chain(c) for c in payload.candidates):
        if payload.source_binding.target_kind == "TRACKED_BRANCH":
            return "s05-execution-tracked-chain-v1"
        return "s05-execution-pinned-chain-v1"
    if any(fact.path.endswith((".js", ".jsx")) for candidate in payload.candidates for fact in candidate.source_facts):
        return BEHAVIOR_DATA_POLICY
    return DATA_POLICY


def stamp(row):
    return Authority(row["binding_revision"], row["authz_revision"])


def current_time():
    return datetime.now(timezone.utc)


def valid_component(value):
    return type(value) in (int, float) and isfinite(value) and 0 <= value <= 1


def normalize_similarity(cosine_distance):
    if type(cosine_distance) not in (int, float) or not isfinite(cosine_distance):
        return None
    return max(0.0, min(1.0, 1.0 - cosine_distance))


def confidence(grounding=None, similarity=None, self_score=None, *, reason=None):
    components = (grounding, similarity, self_score)
    if reason is None:
        if any(value is not None and not valid_component(value) for value in components):
            reason = "CONFIDENCE_INVALID_COMPONENT"
        elif any(value is None for value in components):
            reason = "CONFIDENCE_COMPONENT_MISSING"
    score, band = None, "NOT_EVALUATED"
    if reason is None:
        # Decimal arithmetic preserves the approved cutoffs for decimal-valued inputs.
        weights = (Decimal("0.55"), Decimal("0.30"), Decimal("0.15"))
        score = float(sum(weight * Decimal(str(value)) for weight, value in zip(weights, components, strict=True)))
        band = "HIGH" if score >= 0.85 else "MEDIUM" if score >= 0.60 else "LOW"
    safe = [value if valid_component(value) else None for value in components]
    return Confidence(score=score, band=band, policy_version=CONFIDENCE_POLICY,
                      grounding_match=safe[0], semantic_similarity=safe[1], model_self_score=safe[2],
                      reason_codes=[reason] if reason else [])


class ExecutionService:
    def __init__(self, repository, context, auth, max_duration):
        self.repository = repository
        self.context = context
        self.auth = auth
        self.max_duration = max_duration

    def require_current(self, scope, authority):
        _, current = self.auth.current(scope)
        authority.require_current(current)

    def admit(self, payload, key, authority, correlation):
        self.require_current(payload.scope, authority)
        digest = fingerprint(payload)
        row = self.repository.replay(payload, key, digest)
        if row is not None:
            return execution_view(row)
        if payload.source_binding.binding_revision != authority.binding_revision:
            raise ContextFailure(409, "SOURCE_BINDING_REVISION_CHANGED")
        remaining = (payload.deadline_at - current_time()).total_seconds()
        if not 0 < remaining <= self.max_duration:
            raise ContextFailure(422, "INVALID_EXECUTION_DEADLINE")
        execution_evidence(payload)
        return execution_view(self.repository.admit(payload, key, digest, authority, correlation))

    def status(self, scope, execution_id, authority):
        self.require_current(scope, authority)
        return execution_view(self.repository.get(scope, execution_id))

    def result(self, scope, execution_id, authority):
        self.require_current(scope, authority)
        row = self.repository.get(scope, execution_id)
        if ExecutionState(row["status"]).pending:
            raise ContextFailure(409, "EXECUTION_NOT_READY")
        if row["result"] is None:
            raise ContextFailure(409, "EXECUTION_RESULT_UNAVAILABLE")
        stamp(row).require_current(authority)
        result = ExecutionResult.model_validate(row["result"])
        payload = ExecutionRequest.model_validate(row["request"])
        if self.snapshots(payload, authority) != result.published_targets:
            raise ContextFailure(409, "PUBLISHED_SNAPSHOT_CHANGED")
        return result

    def cancel(self, scope, execution_id, authority, reason):
        self.require_current(scope, authority)
        return execution_view(self.repository.cancel(scope, execution_id, reason))

    def snapshots(self, payload, authority):
        docs = {item.document_id: item for item in payload.candidates}
        snapshots = self.context.clients.snapshots(payload.scope, list(docs), authority)
        result = []
        for snapshot in snapshots:
            target = docs[snapshot.document_id]
            if (snapshot.document_version_id != target.document_version_id
                    or snapshot.source_sha != target.document_bound_sha):
                raise ContextFailure(409, "PUBLISHED_SNAPSHOT_CHANGED")
            result.append(PublishedStamp(
                document_id=snapshot.document_id, document_version_id=snapshot.document_version_id,
                content_revision_id=snapshot.content_revision_id, snapshot_fingerprint=snapshot.snapshot_fingerprint,
                source_sha=snapshot.source_sha,
            ))
        return result

    def evidence_for(self, payload, candidate, authority, published):
        # Only deterministic identifiers enter the retrieval query. Data Gate runs again in PR1.
        query = " ".join(f"{fact.symbol} {fact.facet}" for fact in candidate.source_facts)
        allowed_text(query, 4096)
        response = self.context.retrieve(ScopedRetrievalRequest(
            scope=payload.scope, targets=[Target(document_id=candidate.document_id,
                                                 document_version_id=candidate.document_version_id)],
            query_text=query, top_k=8,
        ), authority)
        if any(entry.status == "NOT_INDEXED" for entry in response.coverage):
            return [], "INDEX_SYNC_REQUIRED"
        hits = []
        for hit in response.context_refs:
            if (hit.content_revision_id == published.content_revision_id and hit.content_hash
                    and hit.section_path == candidate.section_path and hit.source_sha == published.source_sha):
                hits.append(hit)
        return hits, None if hits else "INSUFFICIENT_CONTEXT_COVERAGE"

    def replacement(self, payload, candidate, hits, authority, model, grounded):
        chain = is_chain(candidate)
        if payload.task_kind != "DOCUMENT_UPDATE_SUGGESTION" or (not chain and not model.replacement_markdown):
            return None
        text = None if chain else model.replacement_markdown
        if not chain:
            allowed_text(text, 2048)
        behavior = any(f.facet == "BEHAVIOR" for f in candidate.source_facts)
        if model.verdict != "BEHAVIOR_MISMATCH" or not grounded:
            return None
        if not behavior and not all(claim.observed_value in text for claim in grounded):
            return None
        if not candidate.section_path or len(hits) != 1:
            return None
        snapshot, = self.context.clients.snapshots(
            payload.scope, [candidate.document_id], authority, candidate.document_version_id,
        )
        chunks = [chunk for chunk in content_chunks(snapshot) if chunk.section_path == candidate.section_path]
        hit = hits[0]
        if (len(chunks) != 1 or chunks[0].text != hit.text or snapshot.content_revision_id != hit.content_revision_id):
            return None
        expected = hit.text
        facts = {fact.evidence_id: fact for fact in candidate.source_facts}
        behavioral_edits = None
        if chain:
            edits, _ = validate_edits(candidate, hit, model)
            if (not edits or not chain_target(payload, candidate)
                    or snapshot.content_hash != hit.content_hash or len(grounded) != len(facts)
                    or {c.evidence_id for c in grounded} != set(facts)):
                return None
            if payload.source_binding.target_kind == "TRACKED_BRANCH":
                behavioral_edits = [
                    BehavioralEdit(document_quote=old, replacement=new,
                                   evidence_ids=[candidate.source_facts[i - 1].evidence_id for i in refs])
                    for old, new, refs in edits
                ]
            rebuilt, cursor = [], 0
            for old, new, refs in edits:
                start = hit.text.index(old)
                rebuilt.extend((hit.text[cursor:start], new))
                cursor = start + len(old)
            expected = "".join(rebuilt) + hit.text[cursor:]
            allowed_text(expected, 2048)
            text = expected
        for claim in (() if chain else grounded):
            fact = facts[claim.evidence_id]
            before = fact.before
            quote = claim.document_quote
            if behavior:
                trigger = trigger_change(fact, hit.text, quote)
                if (not trigger or len(grounded) != 1 or len(facts) != 1
                        or payload.source_binding.target_kind != "PULL_REQUEST"
                        or text != trigger[1]):
                    return None
                # The model supplies only the trigger. Never let it rewrite the section.
                expected = expected.replace(quote, quote.replace(*trigger, 1), 1)
                allowed_text(expected, 2048)
                text = expected
                continue
            if (before is None or before.value not in quote or quote.count(before.value) != 1
                    or expected.count(quote) != 1):
                return None
            expected = expected.replace(quote, quote.replace(before.value, claim.observed_value, 1), 1)
        if (text.rstrip("\n") != expected.rstrip("\n")
                or expected.splitlines()[0] != hit.text.splitlines()[0]):
            return None
        return SectionReplacement(
            base_document_version_id=hit.document_version_id, base_content_revision_id=hit.content_revision_id,
            base_content_hash=hit.content_hash, section_path=hit.section_path, base_chunk_id=hit.chunk_id,
            base_chunk_ordinal=hit.chunk_ordinal, base_section_sha256=sha256(hit.text.encode()).hexdigest(),
            replacement_markdown=expected, behavioral_edits=behavioral_edits,
        )


def inconclusive(candidate, reason, hits=(), published=None):
    return build_assessment(candidate, "INCONCLUSIVE", reason=reason, hits=hits, published=published,
                            confidence_value=confidence(reason=reason))


def build_assessment(candidate, verdict, *, reason=None, rationale=None, claims=(), hits=(),
                     published=None, confidence_value, suggestion=None):
    citations = [Citation(
        chunk_id=hit.chunk_id, document_id=hit.document_id, document_version_id=hit.document_version_id,
        content_revision_id=hit.content_revision_id, source_sha=hit.source_sha, content_hash=hit.content_hash,
        snapshot_fingerprint=published.snapshot_fingerprint, section_path=hit.section_path,
        chunk_ordinal=hit.chunk_ordinal, embedding_model_version=hit.embedding_model_version,
        similarity=normalize_similarity(hit.distance),
    ) for hit in hits]
    return Assessment(
        candidate_id=candidate.candidate_id, document_id=candidate.document_id,
        document_version_id=candidate.document_version_id, document_bound_sha=candidate.document_bound_sha,
        binding_id=candidate.binding_id, claim_id=candidate.claim_id, section_path=candidate.section_path,
        verdict=verdict, reason_code=reason, rationale=rationale, grounded_claims=list(claims),
        source_facts=candidate.source_facts,
        context_refs=citations, confidence=confidence_value, suggestion=suggestion,
    )


def sentences(text):
    # Keep the original bytes for reconstruction. Never patch code, tables or headings.
    if "```" in text or "~~~" in text:
        return []
    return [s for line in text.splitlines() if line and line[0].isalpha()
            for s in re.split(r"(?<=[.!?]) +", line) if s.endswith(".") and len(s) <= 400]


def edit_targets(candidate, hit):
    """Index unambiguous contradictions independently of position. Preserve exact Published quotes."""
    if not is_chain(candidate) or hit.section_path != candidate.section_path:
        return []
    selected = []
    for i, quote in enumerate(sentences(hit.text), 1):
        if (i > 32 or hit.text.count(quote) != 1 or any(c in quote for c in "[]<>|`_")
                or re.search(r"(?i)\b(nếu|trừ|không phải|có thể|đôi khi|unless|maybe|if|except)\b", quote)):
            continue
        kinds = []
        if (re.search(r"(?i)\b(mở|tải lại|opens?|load|loads|mount)\b", quote)
                and re.search(r"(?i)\b(tạo|khởi tạo|creates?|starts?)\b.*\b(mới|new)\b", quote)
                and not re.search(r"(?i)\b(chưa|không|never|not)\b", quote)):
            kinds.append(("entry", [1, 2, 3, 7, 8]))
        if re.search(r"(?i)\b(chưa|không|does not|cannot|never)\b.*\b(tìm|tra cứu|phục hồi|khôi phục|restore|find|look up)\b", quote):
            kinds.append(("restore", [4, 5, 6]))
        if (re.search(r"(?i)\b(quay lại|trở lại|on return|returning)\b", quote)
                and re.search(r"(?i)\b(mã|identifier|id)\b", quote)
                and re.search(r"(?i)\b(mới|new)\b", quote)
                and not re.search(r"(?i)\b(không|chưa|not|never)\b", quote)):
            kinds.append(("identity", [3, 4]))
        if len(kinds) == 1:
            kind, refs = kinds[0]
            selected.append({"quoteRef": i, "changeType": kind, "documentQuote": quote, "evidenceRefs": refs})
    return selected if len(selected) <= 8 else []


def supported_change(kind, quote, new):
    """Check the positive action and its relation to the original subject, separately from the citation."""
    def has(pattern):
        return re.search(r"\b(?:" + pattern + r")\b", new, re.I) is not None

    if (quote in new or has("chưa tìm|không tìm|không thể|không khôi phục|does not|never|cannot|unconditionally")
            or has("không tiếp tục|không dùng lại|không phục hồi|không giữ|không chọn|đang đóng|do not|not saved")):
        return False
    vi = bool(re.search(r"[ăâđêôơưạ-ỹ]", quote, re.I))
    if vi != bool(re.search(r"[ăâđêôơưạ-ỹ]", new, re.I)):
        return False
    if kind == "entry":
        return (has("kiểm tra|tra cứu|tìm|tìm kiếm|checks?|looks? up|finds?|searches?")
                and has("đang dở|chưa hoàn thành|chưa kết thúc|đang diễn ra|unfinished|in progress|existing")
                and has("tiếp tục|resume|reuse") and has("tạo|create") and has("mới|new")
                and has("hoặc|hay|lựa chọn|or|choose")
                and not has("tự động tạo|automatically creates?"))
    if kind == "restore":
        return (has("khôi phục|phục hồi|nạp lại|dùng lại|restores?|loads?|reuses?")
                and has("đã lưu|đã trả lời|đã nộp|saved|stored|previous")
                and has("đầu tiên|first") and has("chưa trả lời|chưa được trả lời|chưa có|missing|unanswered")
                and has("cuối|cuối cùng|last") and has("nếu|khi|hoặc|else|otherwise|if|or"))
    if kind == "identity":
        return (has("mã|ID|identifier") and has("tiếp tục|resume|resuming|reuse|resumed")
                and has("cũ|đã chọn|hiện có|đang dở|dùng lại|giữ nguyên|hiện tại|trước đó|existing|same|original")
                and not has("mới|new"))
    return False


def validate_edits(candidate, hit, decision):
    if decision.verdict != "BEHAVIOR_MISMATCH":
        return [], "MODEL_INCONCLUSIVE"
    targets = {q["quoteRef"]: q for q in edit_targets(candidate, hit)}
    requested = [edit.quote_ref for edit in decision.grounded_edits]
    if not requested or len(set(requested)) != len(requested) or set(requested) != set(targets):
        return [], "CHAIN_CITATION_MISMATCH"
    edits = []
    for edit in decision.grounded_edits:
        target = targets[edit.quote_ref]
        old, new = target["documentQuote"], edit.replacement_markdown
        if not safe_edit(old, new):
            return [], "CHAIN_UNSAFE_MARKDOWN"
        if not supported_change(target["changeType"], old, new):
            return [], "CHAIN_UNSUPPORTED_CLAIM"
        edits.append((old, new, target["evidenceRefs"]))
    if {i for _, _, refs in edits for i in refs} != set(range(1, len(candidate.source_facts)+1)):
        return [], "CHAIN_EVIDENCE_INCOMPLETE"
    edits.sort(key=lambda edit: hit.text.index(edit[0]))
    cursor = 0
    for old, _, _ in edits:
        start = hit.text.index(old)
        if start < cursor:
            return [], "CHAIN_OVERLAPPING_EDITS"
        cursor = start + len(old)
    return edits, None


def chain_assessment(candidate, hits, published, decision):
    if len(hits) != 1:
        return inconclusive(candidate, "INSUFFICIENT_CONTEXT_COVERAGE", hits, published)
    hit = hits[0]
    edits, reason = validate_edits(candidate, hit, decision)
    if reason:
        return inconclusive(candidate, reason, hits, published)
    citations = {ref: old for old, _, refs in edits for ref in refs}
    claims = [GroundedClaim(evidence_id=f.evidence_id, chunk_id=hit.chunk_id,
                            observed_value=f.after.value, document_quote=citations[i])
              for i, f in enumerate(candidate.source_facts, 1)]
    similarity = normalize_similarity(hit.distance)
    return build_assessment(candidate, decision.verdict, rationale="Verified flow contradicts the cited Published statements.",
                            claims=claims, hits=hits, published=published,
                            confidence_value=confidence(1.0, similarity, decision.model_confidence,
                                reason="CONFIDENCE_INVALID_SIMILARITY" if similarity is None else None))


def provider_candidate(candidate, hits, number):
    if is_chain(candidate):
        quotes = edit_targets(candidate, hits[0]) if len(hits) == 1 else []
        vi = any(re.search(r"[ăâđêôơưạ-ỹ]", q["documentQuote"], re.I) for q in quotes)
        session = vi and all(re.search(r"\bphiên\b", q["documentQuote"], re.I) for q in quotes)
        answers = session and re.search(r"\bcâu trả lời\b", hits[0].text, re.I)
        observations = (
            ("Tạo mới chuyển từ tự động sang thao tác trên giao diện", "Creation moved from automatic to explicit"),
            ("Khi mở, tìm phiên chưa hoàn thành" if session else "Khi mở, tra cứu dữ liệu đang dở", "Look up unfinished data on opening"),
            ("Có thể tiếp tục nếu tìm thấy hoặc tạo mới", "Resume if found or choose to create"),
            ("Khi tiếp tục, dùng lại mã phiên cũ" if session else "Khi tiếp tục, dùng lại mã cũ",
             "Reuse the existing identifier on resume"),
            ("Chọn câu đầu tiên chưa trả lời" if answers else "Chọn mục đầu tiên chưa có dữ liệu", "Select the first unanswered item"),
            ("Nếu đã trả lời hết, hiển thị câu cuối" if answers else "Nếu đã đủ, hiển thị mục cuối", "If none missing, show the last item"),
            ("Ưu tiên kết quả mới nhất theo người dùng và tham số tra cứu", "Scoped descending lookup"),
            ("Kết quả có thể trống", "Return record or null"),
        )
        facts = [{"factRef": i, "facet": f.facet, "symbol": f.symbol, "observation": pair[0 if vi else 1]}
                 for i, (f, pair) in enumerate(zip(candidate.source_facts, observations, strict=True), 1)]
        # RESTORE_FIELDS_AND_KEYED_ITEMS supports two distinct claims. Bind each to its own edit.
        facts[3]["restore"] = (("Khôi phục câu trả lời đã lưu" if answers else "Khôi phục dữ liệu đã lưu")
                               if vi else "Restore saved entries")
        return {"candidateRef": number, "language": "vi" if vi else "en", "facts": facts,
                "quotes": quotes}
    facts = []
    for ref, fact in enumerate(candidate.source_facts, 1):
        before = fact.before.model_dump(mode="json", exclude_none=True) if fact.before else None
        after = fact.after.model_dump(mode="json", exclude_none=True) if fact.after else None
        if fact.facet == "API_ROUTE":
            # The server pins commit SHA before inference. Route comparisons use the verified literals.
            for side in (before, after):
                if side is not None:
                    side.pop("sha", None)
        facts.append({"factRef": ref, "path": fact.path, "symbol": fact.symbol, "facet": fact.facet,
                      "before": before, "after": after})
    return {"candidateRef": number, "facts": facts,
            "context": [{"contextRef": ref, "text": hit.text} for ref, hit in enumerate(hits, 1)]}


def trigger_change(fact, section, quote):
    """Recognize only an affirmative load trigger and an action matching the pinned call."""
    if (fact.facet != "BEHAVIOR" or not fact.path.endswith((".js", ".jsx"))
            or not fact.before or not fact.after or fact.before.value != "REACT_EFFECT"
            or fact.after.value != "JSX_CALLBACK" or section.count(quote) != 1
            or not quote.endswith(".") or any(c in quote[:-1] for c in ".!?;\n\r`<>[]")
            or "```" in section or "~~~" in section):
        return None
    prefix, sep, action = quote.partition(", ")
    offset = section.index(quote)
    if (not sep or not offset or section[offset - 1] != "\n"
            or re.search(r"\b(?:không|chưa|nếu|khi nào|chỉ|có thể|trừ|khi có|sau khi|"
                         r"not|never|unless|except|only|may|if|when prompted|without)\b", quote, re.I)):
        return None
    verb = re.split(r"(?=[A-Z])|_", fact.symbol.split(".")[-1], maxsplit=1)[0].lower()
    actions = {"start": (r"khởi tạo|bắt đầu", r"starts?|initiates?"),
               "create": (r"tạo", r"creates?"), "open": (r"mở", r"opens?"),
               "load": (r"tải", r"loads?"), "fetch": (r"truy xuất|lấy", r"fetches?")}
    if verb not in actions:
        return None
    vi, en = actions[verb]
    if (re.fullmatch(r"Khi (?:mở|tải lại) (?:màn hình|trang)(?: [\w -]{1,60})?"
                     r"|Khi (?:màn hình|trang)(?: [\w -]{1,60})? được (?:mở|tải)(?: hoặc tải lại)?", prefix, re.I)
            and re.match(rf"(?:frontend|ứng dụng|hệ thống|giao diện) (?:tự động )?(?:gọi (?:luồng |hàm )?)?(?:{vi})\b",
                         action, re.I)):
        return prefix, "Trong hàm xử lý sự kiện trên giao diện"
    if (re.fullmatch(r"On (?:page |screen )?(?:open|load|mount)|When the (?:page|screen) (?:opens|loads)", prefix, re.I)
            and re.match(rf"(?:the )?(?:frontend|app|application|client|system) (?:automatically )?(?:{en})\b",
                         action, re.I)):
        return prefix, "In a UI event handler"
    return None


def ground(candidate, hits, published, model):
    """Validate claims against exact source values and quotes; free-text reasoning remains advisory."""
    if model.verdict == "INCONCLUSIVE":
        return inconclusive(candidate, "MODEL_INCONCLUSIVE", hits, published)
    if not model.claims:
        return inconclusive(candidate, "MANDATORY_EVIDENCE_MISSING", hits, published)
    grounded = []
    seen = set()
    cited = {}
    for claim in model.claims:
        if claim.fact_ref > len(candidate.source_facts) or claim.context_ref > len(hits):
            raise ContextFailure(422, "INVALID_MODEL_CITATION")
        fact = candidate.source_facts[claim.fact_ref - 1]
        hit = hits[claim.context_ref - 1]
        if (claim.fact_ref in seen or not fact.after or claim.observed_value != fact.after.value
                or claim.document_quote not in hit.text):
            return inconclusive(candidate, "CLAIM_NOT_SUPPORTED", hits, published)
        # A mismatch needs a demonstrable old-to-new fact. A consistent claim needs a literal match.
        if fact.facet == "BEHAVIOR":
            if (model.verdict != "BEHAVIOR_MISMATCH" or len(candidate.source_facts) != 1
                    or len(hits) != 1 or hit.section_path != candidate.section_path
                    or not trigger_change(fact, hit.text, claim.document_quote)):
                return inconclusive(candidate, "CLAIM_NOT_SUPPORTED", hits, published)
        elif model.verdict == "BEHAVIOR_MISMATCH":
            if (not fact.before or fact.before.value == fact.after.value
                    or fact.before.value not in claim.document_quote or fact.after.value in claim.document_quote):
                return inconclusive(candidate, "CLAIM_NOT_SUPPORTED", hits, published)
        elif fact.after.value not in claim.document_quote:
            return inconclusive(candidate, "CLAIM_NOT_SUPPORTED", hits, published)
        allowed_text(claim.observed_value, 800)
        allowed_text(claim.document_quote, 800)
        seen.add(claim.fact_ref)
        cited[hit.chunk_id] = hit
        grounded.append(GroundedClaim(evidence_id=fact.evidence_id, chunk_id=hit.chunk_id,
                                     observed_value=claim.observed_value, document_quote=claim.document_quote))
    if len(seen) != len(candidate.source_facts):
        return inconclusive(candidate, "MANDATORY_EVIDENCE_MISSING", hits, published)
    allowed_text(model.rationale, 1200)
    similarities = [normalize_similarity(hit.distance) for hit in cited.values()]
    invalid_similarity = any(value is None for value in similarities)
    average = None if invalid_similarity else sum(similarities) / len(similarities)
    metrics = confidence(len(seen) / len(candidate.source_facts), average, model.model_confidence,
                         reason="CONFIDENCE_INVALID_SIMILARITY" if invalid_similarity else None)
    verified_rationale = (
        "Verified source facts differ from the cited Published text."
        if model.verdict == "BEHAVIOR_MISMATCH"
        else "Verified source facts match the cited Published text."
    )
    return build_assessment(candidate, model.verdict, rationale=verified_rationale, claims=grounded,
                            hits=cited.values(), published=published, confidence_value=metrics)
