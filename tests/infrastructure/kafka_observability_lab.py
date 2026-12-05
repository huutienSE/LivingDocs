#!/usr/bin/env python3
"""Interactive, isolated Kafka transport lab. Never targets business topics/groups."""

from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import re
import sys
import tempfile
import time
import uuid

from kafka import KafkaAdminClient, KafkaConsumer, KafkaProducer, TopicPartition
from kafka.admin import NewTopic
from kafka.structs import OffsetAndMetadata

EXPECTED_CLUSTER_ID = "4L6g3nShT-eMCtK--X86sw"
PREFIX = "livingdocs.lab."
STATE_DEFAULT = Path(tempfile.gettempdir()) / "livingdocs-kafka-lab-state.json"
RUN_PATTERN = re.compile(r"^[0-9a-f]{12}$")
LOCAL_BOOTSTRAP = re.compile(r"^(?:localhost|127\.0\.0\.1):[1-9][0-9]{0,4}$")


def names(run_id: str) -> tuple[str, str]:
    if not RUN_PATTERN.fullmatch(run_id):
        raise ValueError("run ID must be 12 lowercase hex characters")
    topic = PREFIX + run_id
    return topic, topic + ".consumer"


def validate_state(state: dict) -> None:
    topic, group = names(state["runId"])
    if state["topic"] != topic or state["group"] != group:
        raise ValueError("state topic/group does not match lab run ID")
    if state["clusterId"] != EXPECTED_CLUSTER_ID:
        raise ValueError("state cluster ID mismatch")
    if not LOCAL_BOOTSTRAP.fullmatch(state["bootstrap"]):
        raise ValueError("lab only accepts a local host bootstrap address")
    if not isinstance(state["partitions"], int) or not 1 <= state["partitions"] <= 8:
        raise ValueError("invalid lab partition count")
    if any(not g.startswith(topic + ".replay.") or not g[len(topic + ".replay."):].isdigit()
           for g in state["replayGroups"]):
        raise ValueError("state contains a non-lab replay group")


def load_state(path: Path) -> dict:
    state = json.loads(path.read_text(encoding="utf-8"))
    validate_state(state)
    return state


def save_state(path: Path, state: dict, *, create: bool = False) -> None:
    validate_state(state)
    payload = json.dumps(state, indent=2, sort_keys=True) + "\n"
    if create:
        with path.open("x", encoding="utf-8") as stream:
            os.chmod(path, 0o600)
            stream.write(payload)
    else:
        temporary = path.with_suffix(path.suffix + ".tmp")
        with temporary.open("x", encoding="utf-8") as stream:
            os.chmod(temporary, 0o600)
            stream.write(payload)
        os.replace(temporary, path)


def admin_for(bootstrap: str, expected_cluster_id: str) -> KafkaAdminClient:
    if not LOCAL_BOOTSTRAP.fullmatch(bootstrap):
        raise ValueError("only localhost/127.0.0.1 bootstrap is allowed")
    admin = KafkaAdminClient(bootstrap_servers=bootstrap, request_timeout_ms=10000)
    try:
        actual = admin.describe_cluster().get("cluster_id")
        if actual != expected_cluster_id:
            raise ValueError(f"broker cluster ID mismatch: expected {expected_cluster_id}, got {actual}")
    except BaseException:
        admin.close()
        raise
    return admin


def consumer_for(state: dict, group: str) -> KafkaConsumer:
    return KafkaConsumer(
        bootstrap_servers=state["bootstrap"], group_id=group,
        enable_auto_commit=False, auto_offset_reset="none", request_timeout_ms=10000,
    )


def partitions(state: dict) -> list[TopicPartition]:
    return [TopicPartition(state["topic"], number) for number in range(state["partitions"])]


def initialize_group(state: dict, group: str) -> None:
    consumer = consumer_for(state, group)
    try:
        tps = partitions(state)
        consumer.assign(tps)
        consumer.commit({tp: OffsetAndMetadata(0, "") for tp in tps})
        if any(consumer.committed(tp) != 0 for tp in tps):
            raise AssertionError("initial group offsets were not committed")
    finally:
        consumer.close()


def setup(args: argparse.Namespace) -> dict:
    if args.state.exists():
        raise FileExistsError(f"active lab state exists: {args.state}; use cleanup first")
    run_id = uuid.uuid4().hex[:12]
    topic, group = names(run_id)
    state = {
        "runId": run_id, "topic": topic, "group": group, "replayGroups": [],
        "clusterId": EXPECTED_CLUSTER_ID, "bootstrap": args.bootstrap,
        "partitions": args.partitions, "messages": [],
        "committed": {str(n): 0 for n in range(args.partitions)},
    }
    validate_state(state)
    admin = admin_for(args.bootstrap, EXPECTED_CLUSTER_ID)
    created = False
    try:
        if topic in admin.list_topics():
            raise ValueError("random lab topic already exists; refusing to reuse it")
        admin.create_topics([NewTopic(topic, num_partitions=args.partitions, replication_factor=1)], wait_for_metadata=True)
        created = True
        initialize_group(state, group)
        save_state(args.state, state, create=True)
    except BaseException:
        if created and not args.state.exists():
            try:
                for result in admin.delete_groups([group]).values():
                    if result not in ("OK", "GroupIdNotFoundError"):
                        raise RuntimeError(f"group cleanup: {result}")
                admin.delete_topics([topic])
            except Exception as cleanup_error:
                print(f"RESIDUAL lab topic/group {topic}/{group}: {cleanup_error}", file=sys.stderr)
        elif topic in admin.list_topics() and not args.state.exists():
            print(f"RESIDUAL lab topic {topic}; creation outcome uncertain, inspect manually", file=sys.stderr)
        raise
    finally:
        admin.close()
    print(f"PASS setup topic={topic} group={group} runId={run_id} state={args.state}")
    return state


def produce(state: dict, path: Path, count: int) -> None:
    if not 1 <= count <= 50:
        raise ValueError("count must be 1..50")
    producer = KafkaProducer(
        bootstrap_servers=state["bootstrap"], acks="all", retries=0,
        key_serializer=lambda key: key.encode("utf-8"),
        value_serializer=lambda value: json.dumps(value, sort_keys=True, separators=(",", ":")).encode("utf-8"),
    )
    try:
        for index in range(len(state["messages"]), len(state["messages"]) + count):
            message = {
                "labRunId": state["runId"], "sequence": index,
                "eventId": str(uuid.uuid5(uuid.NAMESPACE_DNS, f"livingdocs.lab.{state['runId']}.{index}")),
                "correlationId": state["runId"],
                "sourceSha": format(index + 1, "040x"),
                "note": "synthetic transport demonstration; not a production C1 event",
            }
            key = "lab:" + state["runId"]
            metadata = producer.send(state["topic"], key=key, value=message).get(timeout=15)
            state["messages"].append({"partition": metadata.partition, "offset": metadata.offset, "key": key, "value": message})
        producer.flush(timeout=15)
        save_state(path, state)
    finally:
        producer.close(timeout=5)
    print(f"PASS produce acknowledged={count} total={len(state['messages'])} topic={state['topic']}")


def status(state: dict, expected_lag: int | None = None) -> int:
    consumer = consumer_for(state, state["group"])
    try:
        tps = partitions(state)
        consumer.assign(tps)
        end = consumer.end_offsets(tps)
        committed = {tp: consumer.committed(tp) for tp in tps}
        if any(offset is None for offset in committed.values()):
            raise AssertionError("group has no committed offset; lag is not evidence yet")
        if any(committed[tp] != state["committed"][str(tp.partition)] for tp in tps):
            raise AssertionError("broker committed offset differs from lab state")
        lag = sum(end[tp] - committed[tp] for tp in tps)
        if lag < 0 or (expected_lag is not None and lag != expected_lag):
            raise AssertionError(f"unexpected lag={lag}; expected={expected_lag}")
        print(f"PASS status committed={list(committed.values())} end={list(end.values())} lag={lag}")
        return lag
    finally:
        consumer.close()


def contiguous_next_offsets(offsets: dict[int, int], locations: set[tuple[int, int]]) -> dict[int, int]:
    next_offsets = dict(offsets)
    for partition, committed in offsets.items():
        positions = sorted(offset for part, offset in locations if part == partition)
        if positions != list(range(committed, committed + len(positions))):
            raise AssertionError("noncontiguous processed prefix; refusing offset commit")
        next_offsets[partition] += len(positions)
    return next_offsets


def read_exact(state: dict, group: str, expected: list[dict], offsets: dict[int, int]) -> dict[int, int]:
    consumer = consumer_for(state, group)
    try:
        tps = partitions(state)
        consumer.assign(tps)
        for tp in tps:
            committed = consumer.committed(tp)
            if committed != offsets[tp.partition]:
                raise AssertionError(f"committed offset mismatch on partition {tp.partition}")
            consumer.seek(tp, committed)
        expected_by_location = {(row["partition"], row["offset"]): row for row in expected}
        received: dict[tuple[int, int], dict] = {}
        deadline = time.monotonic() + 20
        while len(received) < len(expected) and time.monotonic() < deadline:
            for tp, records in consumer.poll(timeout_ms=1000).items():
                for record in records:
                    location = (tp.partition, record.offset)
                    if location not in expected_by_location or location in received:
                        raise AssertionError(f"unexpected/duplicate lab record {location}")
                    actual = {"partition": tp.partition, "offset": record.offset,
                              "key": record.key.decode(), "value": json.loads(record.value)}
                    if actual != expected_by_location[location]:
                        raise AssertionError(f"payload/key mismatch at {location}")
                    received[location] = actual
        if len(received) != len(expected):
            raise AssertionError(f"received {len(received)}/{len(expected)} expected records")
        next_offsets = contiguous_next_offsets(offsets, set(received))
        consumer.commit({tp: OffsetAndMetadata(next_offsets[tp.partition], "") for tp in tps})
        if any(consumer.committed(tp) != next_offsets[tp.partition] for tp in tps):
            raise AssertionError("offset commit not persisted")
        return next_offsets
    finally:
        consumer.close()


def consume(state: dict, path: Path) -> None:
    current = {int(k): v for k, v in state["committed"].items()}
    expected = [row for row in state["messages"] if row["offset"] >= current[row["partition"]]]
    next_offsets = read_exact(state, state["group"], expected, current)
    state["committed"] = {str(k): v for k, v in next_offsets.items()}
    save_state(path, state)
    print(f"PASS consume exact={len(expected)} committed={list(next_offsets.values())}; messages retained")


def replay(state: dict, path: Path) -> None:
    group = state["topic"] + f".replay.{len(state['replayGroups']) + 1}"
    state["replayGroups"].append(group)
    save_state(path, state)
    initialize_group(state, group)
    next_offsets = read_exact(state, group, state["messages"], {n: 0 for n in range(state["partitions"])})
    print(f"PASS replay exact={len(state['messages'])} group={group} offsets={list(next_offsets.values())}")


def cleanup(state: dict, path: Path) -> None:
    validate_state(state)
    admin = admin_for(state["bootstrap"], state["clusterId"])
    try:
        groups = [state["group"], *state["replayGroups"]]
        for group, result in admin.delete_groups(groups).items():
            if result not in ("OK", "GroupIdNotFoundError"):
                raise RuntimeError(f"failed deleting lab group {group}: {result}")
        admin.delete_topics([state["topic"]])
        deadline = time.monotonic() + 15
        while state["topic"] in admin.list_topics() and time.monotonic() < deadline:
            time.sleep(0.5)
        if state["topic"] in admin.list_topics():
            raise RuntimeError("lab topic deletion not yet visible; retry cleanup")
    finally:
        admin.close()
    path.unlink()
    print(f"PASS cleanup topic={state['topic']} groups={groups}")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["setup", "produce", "status", "consume", "offline", "recover", "replay", "cleanup", "verify"])
    parser.add_argument("--state", type=Path, default=STATE_DEFAULT)
    parser.add_argument("--bootstrap", default="127.0.0.1:9092")
    parser.add_argument("--partitions", type=int, default=1)
    parser.add_argument("--count", type=int, default=3)
    args = parser.parse_args()
    try:
        if args.command in ("setup", "verify"):
            state = setup(args)
        else:
            state = load_state(args.state)
            admin = admin_for(state["bootstrap"], state["clusterId"])
            admin.close()
        if args.command == "verify":
            try:
                produce(state, args.state, 3)
                status(state, 3)
                consume(state, args.state)
                status(state, 0)
                produce(state, args.state, 2)
                status(state, 2)
                consume(state, args.state)
                status(state, 0)
                replay(state, args.state)
            finally:
                try:
                    cleanup(load_state(args.state), args.state)
                except Exception as exc:
                    print(f"RESIDUAL resources: {state['topic']}; cleanup failed: {exc}", file=sys.stderr)
                    raise
        elif args.command == "produce":
            produce(state, args.state, args.count)
        elif args.command == "offline":
            status(state, 0)
            produce(state, args.state, 2)
            status(state, 2)
        elif args.command in ("consume", "recover"):
            consume(state, args.state)
        elif args.command == "status":
            status(state)
        elif args.command == "replay":
            replay(state, args.state)
        elif args.command == "cleanup":
            cleanup(state, args.state)
        return 0
    except Exception as exc:
        print(f"FAIL {type(exc).__name__}: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
