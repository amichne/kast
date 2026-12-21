"""Reconcile the two published source pilots without counting the interrupted request."""

import csv
import unittest
from collections import Counter
from pathlib import Path


DATA = Path(__file__).with_name("agent-navigation")


class LongTaskLedgers(unittest.TestCase):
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
