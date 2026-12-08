#!/usr/bin/env python3
"""Check local Markdown links without requiring third-party dependencies."""

from __future__ import annotations

import re
import sys
from pathlib import Path
from urllib.parse import unquote


ROOT = Path(__file__).resolve().parents[1]
SKIP_PARTS = {".git", "node_modules", "target", "dist", ".tools"}
LINK_PATTERN = re.compile(r"\[[^\]]+\]\(([^)]+)\)")


def markdown_files() -> list[Path]:
    files: list[Path] = []
    for path in ROOT.rglob("*.md"):
        if any(part in SKIP_PARTS for part in path.relative_to(ROOT).parts):
            continue
        files.append(path)
    return files


def is_external(link: str) -> bool:
    return link.startswith(("http://", "https://", "#", "mailto:"))


def main() -> int:
    failures: list[str] = []
    files = markdown_files()
    for source in files:
        text = source.read_text(encoding="utf-8")
        for match in LINK_PATTERN.finditer(text):
            raw_link = match.group(1).strip()
            if not raw_link or is_external(raw_link):
                continue
            link = unquote(raw_link.split("#", 1)[0])
            if not link:
                continue
            target = (source.parent / link).resolve()
            if not target.exists():
                failures.append(f"{source.relative_to(ROOT)}: missing {raw_link}")

    if failures:
        print("\n".join(failures))
        return 1

    print(f"Markdown local links OK ({len(files)} files)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
