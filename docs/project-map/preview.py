#!/usr/bin/env python3
"""Write a local preview of an assembled map with stand-ins for the color tokens Amp injects into a visual.

Usage: python3 docs/project-map/preview.py MAP.html light|dark PREVIEW.html
"""

import sys
from pathlib import Path

if len(sys.argv) != 4 or sys.argv[2] not in ("light", "dark"):
    sys.exit("MISSING_ARGUMENT: pass the assembled map, light or dark, and the preview path")
source, theme, target = Path(sys.argv[1]), sys.argv[2], Path(sys.argv[3])
light = dict(bg="#ffffff", fg="#18181b", mf="#71717a", border="#e4e4e7", grid="#f1f1f3", muted="rgba(0,0,0,.07)", c1="#2563eb", c2="#a1a1aa", c3="#d97706", link="#2563eb")
dark = dict(bg="#111113", fg="#ededef", mf="#9a9aa3", border="#2e2e33", grid="#1f1f23", muted="rgba(255,255,255,.07)", c1="#60a5fa", c2="#6b6b75", c3="#f59e0b", link="#60a5fa")
t = light if theme == "light" else dark
shim = f"""<style>
:root{{--background:{t['bg']};--foreground:{t['fg']};--muted-foreground:{t['mf']};--border:{t['border']};--grid:{t['grid']};--muted:{t['muted']};
--chart-1:{t['c1']};--chart-2:{t['c2']};--chart-3:{t['c3']};--chart-context:{t['c2']};
--series-1:#8b8b94;--series-2:#22a06b;--series-3:#e2a03f;--series-4:#9f6bff;--series-5:#e5484d;--series-6:#12a5b8;--series-7:#d6409f;--series-8:#6e9f18;--series-9:#3e63dd;--series-10:#f76b15;--link:{t['link']};--radius:8px;--font-sans:-apple-system,system-ui,sans-serif;--font-mono:ui-monospace,Menlo,monospace}}
body{{margin:0;padding:16px;background:var(--background);color:var(--foreground);font:13px/20px var(--font-sans)}}
.ui-header{{margin-bottom:16px}}.ui-title{{font-size:13px;font-weight:500}}.ui-sub,.ui-label{{font-size:12px;color:var(--muted-foreground)}}
.ui-caption{{font-size:11px;color:var(--muted-foreground)}}.ui-muted{{color:var(--muted-foreground)}}
.ui-btn{{font:inherit;font-size:12px;display:inline-flex;gap:4px;align-items:center;padding:2px 8px;border-radius:6px;border:0;background:transparent;color:var(--foreground);box-shadow:0 0 0 1px var(--border) inset;cursor:pointer}}
.ui-btn:disabled{{color:var(--muted-foreground)}}
</style>"""
target.write_text(source.read_text().replace("<head>", "<head>" + shim, 1))
