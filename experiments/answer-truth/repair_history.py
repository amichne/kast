"""Where did an existing reference path first appear before the first public check?"""

import re
from dataclasses import dataclass
from pathlib import PurePosixPath


@dataclass(frozen=True)
class Trace:
    id: str
    task: str
    path: str
    edited: int
    path_by: str
    path_op: int
    name_by: str
    name_op: int
    site_op: int

    @property
    def introduced(self) -> bool:
        """Require the filename and path to first appear at a resolved site in a submitted file."""
        return (self.edited == 1 and self.path_by == self.name_by == "kast"
                and self.site_op == self.path_op == self.name_op > 0)


def first_appearance(path: str, events: list[dict]) -> tuple[str, int, str, int]:
    """Search requests before replies. A missing reply can hide the first appearance."""
    file = PurePosixPath(path).name
    full = re.compile(r"(?<![\w./-])(?:\./|/repo/)?" + re.escape(path) + r"(?![\w.-])")
    name = re.compile(r"(?<![\w.-])" + re.escape(file) + r"(?![\w.-])")
    name_hit = None
    for number, event in enumerate(events, 1):
        tool = event["mode"]
        if tool in ("check", "submit"):
            break
        origin = {"sh": "shell", "kast": "kast", "start": "task"}[tool]
        if tool == "kast" and any(x in ("help", "--help") for x in event["args"]):
            origin = "help"
        for source, text in (("request", event["input"]), (origin, event.get("shown"))):
            if text is None:
                if event.get("omission") != "restricted_paths":
                    raise ValueError("Unexpected missing response")
                return "unknown", 0, *(name_hit or ("unknown", 0))
            if file not in text:
                continue
            if not name_hit and name.search(text):
                name_hit = source, number
            if full.search(text):
                return source, number, *name_hit
    return "unseen", 0, *(name_hit or ("unseen", 0))


def check_traces(traces: list[Trace], sites: dict[str, int], changed: set[str]) -> None:
    """Reconcile first sightings with independent resolved sites and reference-file edits."""
    if len({t.path for t in traces}) != len(traces):
        raise ValueError("Repeated path in one repair")
    if ({t.path: t.site_op for t in traces if t.site_op} != sites
            or {t.path for t in traces if t.site_op and t.edited} != changed):
        raise ValueError("The timeline differs from the resolved sites or submitted edits")
    for t in traces:
        if t.edited not in (0, 1) or t.site_op < 0:
            raise ValueError(f"Invalid edit or site in {t.id}")
        for origin, operation in ((t.path_by, t.path_op), (t.name_by, t.name_op)):
            if origin in ("unknown", "unseen") and operation == 0:
                continue
            if origin not in ("task", "request", "shell", "help", "kast") or operation < 1:
                raise ValueError(f"Invalid origin for {t.id}")
        if (t.path_op and not 0 < t.name_op <= t.path_op
                or t.site_op and (t.path_by == "unseen" or t.site_op < t.path_op)
                or t.site_op and t.site_op == t.path_op and t.path_by not in ("kast", "request")
                or t.path_op and t.path_op == t.name_op and t.name_by not in (t.path_by, "request")):
            raise ValueError(f"Impossible order for {t.id}")


def origin(traces: list[Trace]) -> str:
    """One category per attempt. Unknown history cannot negate an observed first mention."""
    matches = [t for t in traces if t.site_op and t.edited]
    if any(t.introduced for t in matches):
        return "first"
    if any(t.name_by == "unknown" for t in matches):
        return "unknown"
    return "prior" if matches else "no_match"
