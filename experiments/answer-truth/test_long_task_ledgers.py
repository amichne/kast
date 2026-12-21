"""Keep observed pilot costs separate from prompt templates and historical source estimates."""

import csv
import unittest
from collections import Counter
from pathlib import Path


DATA = Path(__file__).with_name("agent-navigation")


class LongTaskLedgers(unittest.TestCase):
    @staticmethod
    def read_table(name):
        with (DATA / f"long-{name}.tsv").open(encoding="utf-8", newline="") as handle:
            return list(csv.DictReader(handle, delimiter="\t"))

    def ledger(self, trial, returned, *, submitted):
        with (DATA / f"long-{trial}.tsv").open(encoding="utf-8", newline="") as handle:
            reader = csv.DictReader(handle, delimiter="\t")
            rows = list(reader)
            self.assertEqual(list(rows[0]), reader.fieldnames)
        parts = ["0:setup"]
        for step in range(1, returned + 1):
            parts.extend((f"{step}:in", f"{step}:out"))
        if submitted:
            parts.append("end:ack")
        self.assertEqual([r["part"] for r in rows], parts)
        for row in rows:
            self.assertRegex(row["sha256"], r"^[0-9a-f]{64}$")
            amounts = {k: int(v) for k, v in row.items() if k not in ("part", "category", "sha256")}
            self.assertTrue(all(n >= 0 for n in amounts.values()))
            self.assertEqual(amounts.pop("tokens"), sum(amounts.values()), row["part"])
            if row["category"] in ("setup", "receipt", "ack"):
                self.assertEqual(row["tokens"], row[row["category"]])
        self.assertEqual(rows[0]["category"], "setup")
        replies = {"setup": "setup", "command": "shell_reply", "check_input": "feedback", "handoff": "receipt"}
        for i in range(returned):
            request, reply = rows[2 * i + 1:2 * i + 3]
            self.assertEqual(replies[request["category"]], reply["category"])
        self.assertEqual([r["part"] for r in rows if r["category"] == "handoff"],
                         [f"{returned}:in"] if submitted else [])
        return rows

    def test_formatting_stops_at_the_last_complete_exchange(self):
        rows = self.ledger("p000", 23, submitted=False)
        self.assertEqual(sum(int(r["tokens"]) for r in rows), 59951)
        self.assertEqual(sum(int(r["setup"]) for r in rows), 1214)
        self.assertEqual(sum(int(r["work"]) for r in rows), 56193)

    def test_okhttp_breakdown_matches_the_submitted_pilot(self):
        rows = self.ledger("q000", 64, submitted=True)
        self.assertEqual(rows[-1]["category"], "ack")
        visible, kept = Counter(), Counter()
        for r in rows:
            visible[r["category"]] += int(r["tokens"])
            kept[r["category"]] += int(r["work"])
        self.assertEqual(visible, dict(setup=1048, command=23962, shell_reply=69100, check_input=15,
                                       feedback=15569, handoff=142, receipt=7, ack=2))
        self.assertEqual(kept, Counter(command=23787, shell_reply=17111, check_input=4, feedback=8154, handoff=140))
        self.assertEqual(sum(visible.values()), 109845)
        self.assertEqual(sum(visible.values()) - visible["setup"], 108797)
        self.assertEqual(sum(kept.values()), 49196)
        self.assertEqual(sum(int(r["uncertain"]) for r in rows), 46154)
        self.assertEqual(sum(int(r["tokens"]) for r in rows if r["part"] in {"8:in", "9:in"}), 8612)

    def test_rendering_the_second_template_only_changes_the_issue(self):
        observed = self.read_table("q000")[:3]
        templates = self.read_table("prompts")
        self.assertEqual(len(templates), 3)
        for row, actual in zip(templates, observed, strict=True):
            self.assertEqual(row["part"], actual["part"])
            self.assertEqual(row["source"], actual["tokens"])
            self.assertEqual(row["source_sha256"], actual["sha256"])
            self.assertRegex(row["kast_sha256"], r"^[0-9a-f]{64}$")
            self.assertEqual(row["kast_sha256"] == row["source_sha256"], row["part"] != "1:out")
            self.assertEqual(int(row["kast"]) - int(row["source"]), 44 if row["part"] == "1:out" else 0)

    def test_candidate_history_and_reading_scenarios(self):
        sources = self.read_table("sources")
        screen = self.read_table("screen")
        self.assertEqual([r["project"] for r in screen], [r["project"] for r in sources])
        self.assertEqual(len({r["project"] for r in sources}), 7)
        for r in sources:
            for key in ("ancestor", "head"):
                self.assertRegex(r[key], r"^[0-9a-f]{40}$")
            self.assertNotEqual(r["ancestor"], r["head"])
        self.assertEqual(sum(int(r["changed_kt"]) for r in screen), 2170)
        routes = self.read_table("routes")
        groups = {(r["project"], r["selection"]): r for r in routes}
        self.assertEqual(len(groups), len(routes))
        topology = next(r for r in screen if r["project"] == "topology")
        self.assertEqual(topology["remaining4"], groups["topology", "production additions"]["source"])
        for key, total in (("source", 201005), ("stripped", 182838)):
            scopes = ("production additions", "old affected code", "further explicitly imported types")
            self.assertEqual(sum(int(groups["topology", part][key]) for part in scopes), total)
        for search, total in (("name", 152550), ("expanded", 165583)):
            scopes = ("change and AddDeclaration additions", "Rust additions all", "old Rust names", "old Kotlin " + search)
            self.assertEqual(sum(int(groups["native", part]["source"]) for part in scopes), total)
