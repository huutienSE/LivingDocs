#!/usr/bin/env python3
"""Validate frozen C1 v1 fixtures and compute language-neutral identity vectors."""

from __future__ import annotations

import argparse
import copy
from datetime import datetime
import hashlib
import json
from pathlib import Path
import re
import sys

from jsonschema import Draft202012Validator, FormatChecker, ValidationError

ROOT = Path(__file__).resolve().parents[1]
EVENTS = ROOT / "contracts" / "events"
SCHEMA = EVENTS / "repository-source-event.v1.schema.json"
VALID = EVENTS / "fixtures" / "repository-source-event.v1.valid.json"
INVALID = EVENTS / "fixtures" / "repository-source-event.v1.invalid.json"


def canonical_bytes(values: list[object]) -> bytes:
    """UTF-8 JSON array, no spaces, ASCII escapes, or delimiter ambiguity."""
    return json.dumps(values, ensure_ascii=False, separators=(",", ":"), allow_nan=False).encode("utf-8")


def digest(values: list[object]) -> str:
    return hashlib.sha256(canonical_bytes(values)).hexdigest()


def identity_fields(event: dict) -> list[object]:
    scope, source = event["scope"], event["source"]
    comparison = source["comparison"]
    return [
        scope["tenantId"], scope["workspaceId"], scope["repositoryConnectionId"],
        source["processingMode"], source["targetKind"], source["targetRef"],
        comparison["kind"], comparison.get("baseSha"), comparison["headSha"],
    ]


def semantic_fingerprint(event: dict) -> str:
    """Comparison fingerprint; never use alone as a permanent dedupe key."""
    return digest(identity_fields(event))


def occurrence_key(event: dict) -> str:
    """Target lifecycle identity including S02's authoritative generation."""
    return digest(identity_fields(event) + [event["source"]["targetGeneration"]])


def partition_key(event: dict) -> str:
    scope, source = event["scope"], event["source"]
    return "v1:" + digest([
        scope["tenantId"], scope["workspaceId"], scope["repositoryConnectionId"],
        source["targetKind"], source["targetRef"],
    ])


def payload_digest(event: dict) -> str:
    return hashlib.sha256(json.dumps(
        event, ensure_ascii=False, sort_keys=True, separators=(",", ":"), allow_nan=False
    ).encode("utf-8")).hexdigest()


def validator() -> Draft202012Validator:
    schema = json.loads(SCHEMA.read_text(encoding="utf-8"))
    Draft202012Validator.check_schema(schema)
    checker = FormatChecker()

    @checker.checks("date-time")
    def is_rfc3339_date_time(value: object) -> bool:
        if not isinstance(value, str) or not re.fullmatch(
            r"\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?(?:Z|[+-]\d{2}:\d{2})", value
        ):
            return False
        try:
            return datetime.fromisoformat(value.replace("Z", "+00:00")).tzinfo is not None
        except ValueError:
            return False

    return Draft202012Validator(schema, format_checker=checker)


def validate_event(event: dict, schema_validator: Draft202012Validator) -> None:
    schema_validator.validate(event)
    source = event["source"]
    if source["targetKind"] == "PULL_REQUEST":
        expected = f"refs/pull/{source['pullRequest']['number']}/head"
        if source["targetRef"] != expected:
            raise ValueError("PR number and targetRef disagree")
    comparison = source["comparison"]
    if comparison.get("baseSha") == comparison["headSha"]:
        raise ValueError("source comparison has no change")


def mutate(event: dict, spec: dict) -> dict:
    result = copy.deepcopy(event)
    parts = spec["path"].split(".")
    target = result
    for part in parts[:-1]:
        target = target[part]
    if spec["op"] == "remove":
        del target[parts[-1]]
    elif spec["op"] == "set":
        target[parts[-1]] = spec["value"]
    else:
        raise ValueError(f"unsupported fixture mutation: {spec['op']}")
    return result


def classify_duplicate(existing: dict, incoming: dict) -> str:
    if existing["eventId"] == incoming["eventId"]:
        return "RETRY" if payload_digest(existing) == payload_digest(incoming) else "CONFLICT"
    if occurrence_key(existing) == occurrence_key(incoming):
        return "SAME_OCCURRENCE"
    return "DISTINCT"


def verify_fixtures() -> None:
    check = validator()
    fixture = json.loads(VALID.read_text(encoding="utf-8"))
    events = fixture["events"]
    for name, event in events.items():
        validate_event(event, check)
        print(f"PASS valid/{name}")
    for spec in json.loads(INVALID.read_text(encoding="utf-8"))["mutations"]:
        try:
            validate_event(mutate(events[spec["base"]], spec), check)
        except (ValidationError, ValueError):
            print(f"PASS invalid/{spec['name']}")
        else:
            raise AssertionError(f"invalid fixture accepted: {spec['name']}")
    assert classify_duplicate(events[fixture["retryOf"]], copy.deepcopy(events[fixture["retryOf"]])) == "RETRY"
    print("PASS retry identity")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--file", type=Path, help="Validate one JSON event; default checks all fixtures")
    args = parser.parse_args()
    try:
        if args.file:
            validate_event(json.loads(args.file.read_text(encoding="utf-8")), validator())
            print("PASS event")
        else:
            verify_fixtures()
    except (AssertionError, ValueError, ValidationError, OSError) as exc:
        print(f"FAIL {exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
