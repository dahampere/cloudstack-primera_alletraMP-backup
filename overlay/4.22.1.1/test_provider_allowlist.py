#!/usr/bin/env python3
"""Regression: alletramp must be in the BackupManager allow-list overlay."""
from pathlib import Path

here = Path(__file__).resolve().parent
text = (here / "BackupManager.java").read_text()
orig = (here / "BackupManager.java.orig").read_text()

assert 'List.of("dummy", "veeam", "networker", "nas", "alletramp")' in text, text
assert "nas and alletramp" in text
assert "alletramp" not in orig
assert 'List.of("dummy", "veeam", "networker", "nas")' in orig
print("ok: alletramp allow-list overlay")
