#!/usr/bin/env python3
"""Write a local preview of an assembled map with stand-ins for the color tokens Amp injects into a visual.

Usage: python3 docs/project-map/preview.py MAP.html light|dark PREVIEW.html
"""

import sys
from pathlib import Path

if len(sys.argv) != 4 or sys.argv[2] not in ("light", "dark"):
    sys.exit("MISSING_ARGUMENT: pass the assembled map, light or dark, and the preview path")
source, theme, target = Path(sys.argv[1]), sys.argv[2], Path(sys.argv[3])
tokens = (Path(__file__).resolve().parent / "page" / "tokens.css").read_text()
html = source.read_text().replace("<head>", f"<head><style>{tokens}</style>", 1)
if theme == "dark":
    html = html.replace("<html lang=\"en\">", "<html lang=\"en\" class=\"dark\">", 1)
target.write_text(html)
