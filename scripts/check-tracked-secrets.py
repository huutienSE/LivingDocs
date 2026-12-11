#!/usr/bin/env python3
"""Reject sensitive paths and recognizable secret material in the Git index."""

from pathlib import PurePosixPath
import json
import subprocess
import sys

SECRET_DIRECTORY = "infrastructure/livingdocs-secrets/"
S01_SECRET_FILENAMES = {
    "s01_jwt_private.pem",
    "s01_jwt_public.pem",
    "s01_login_rate_pepper",
}
SECRET_PATTERNS = (
    r"^-----BEGIN ([A-Z0-9]+ )*PRIVATE KEY-----[[:space:]]*$",
    r"-----BEGIN ([A-Z0-9]+ )*PRIVATE KEY-----\\[nr][A-Za-z0-9+/]{32,}",
    r"(^|[^[:alnum:]_])(gh[pousr]_[[:alnum:]_]{30,}|github_pat_[[:alnum:]_]{40,})([^[:alnum:]_]|$)",
    r"(^|[^[:alnum:]])(AKIA|ASIA)[A-Z0-9]{16}([^[:alnum:]]|$)",
    r"eyJ[A-Za-z0-9_-]+\.eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]{40,}",
)


def git_paths(*args: str, allow_no_matches: bool = False) -> set[str]:
    result = subprocess.run(["git", *args], capture_output=True, check=False)
    if result.returncode == 1 and allow_no_matches:
        return set()
    if result.returncode != 0:
        raise RuntimeError(f"Git index inspection failed (exit {result.returncode})")
    return {path.decode("utf-8", errors="surrogateescape")
            for path in result.stdout.split(b"\0") if path}


def main() -> int:
    tracked = git_paths("ls-files", "-z")
    blocked_paths = {
        path for path in tracked
        if path.startswith(SECRET_DIRECTORY) or PurePosixPath(path).name in S01_SECRET_FILENAMES
    }
    grep = ["grep", "--cached", "--no-textconv", "-I", "-l", "-z", "-E"]
    for pattern in SECRET_PATTERNS:
        grep.extend(("-e", pattern))
    content_matches = git_paths(*grep, "--", allow_no_matches=True)
    findings = sorted(blocked_paths | content_matches)
    if findings:
        print("Tracked secret candidates. Paths only:", file=sys.stderr)
        for path in findings:
            print(f"  {json.dumps(path)}", file=sys.stderr)
        return 1
    print(f"Tracked secrets check passed ({len(tracked)} paths).")
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (OSError, RuntimeError) as failure:
        sys.exit(str(failure))
