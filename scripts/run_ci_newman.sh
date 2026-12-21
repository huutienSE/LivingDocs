#!/usr/bin/env bash
set -euo pipefail
umask 077

suite="$1"
shift
raw="$(mktemp "$RUNNER_TEMP/newman.XXXXXX.json")"
trap 'rm -f "$raw"' EXIT

status=0
npx --yes newman@6.2.3 run "$@" --reporters cli,json --reporter-json-export "$raw" || status=$?
python3 "$GITHUB_WORKSPACE/scripts/ci_test_evidence.py" newman "$raw" \
  "$RUNNER_TEMP/ci-evidence/$suite.json" --suite "$suite"
exit "$status"
