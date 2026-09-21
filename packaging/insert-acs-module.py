#!/usr/bin/env python3
"""Insert plugins/backup/alletra into an ACS plugins/pom.xml if missing."""
from pathlib import Path
import sys

pom = Path(sys.argv[1] if len(sys.argv) > 1 else "plugins/pom.xml")
text = pom.read_text()
if "backup/alletra" in text:
    sys.exit(0)
needle = "<module>backup/nas</module>"
insert = needle + "\n        <module>backup/alletra</module>"
if needle not in text:
    sys.stderr.write(f"{pom}: no backup/nas module line to insert after\n")
    sys.exit(1)
pom.write_text(text.replace(needle, insert, 1))
print(f"inserted backup/alletra module in {pom}")
