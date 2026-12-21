"""Trace literal file names in the measured exchange without inferring an agent's intent."""

import unittest

from repair_history import first_appearance, Trace, check_traces


def response(tool, output, command="work sh"):
    return {"mode": tool, "input": command, "shown": output, "args": []}


class History(unittest.TestCase):
    def setUp(self):
        self.file = "lib/src/pkg/Writer.kt"
        self.search = response("kast", "- method at lib/src/pkg/Writer.kt line 12", "work kast find write")
        self.before = response("sh", "lib/src/pkg/Writer.kt:3")
        self.path = Trace("r171c", "alias", self.file, 1, "kast", 2, "kast", 2, 2)

    def test_the_request_precedes_its_reply(self):
        lookup = dict(self.search, input="work kast uses --file " + self.file)
        self.assertEqual(first_appearance(self.file, [lookup]), ("request", 1, "request", 1))
        self.assertEqual(first_appearance(self.file, [self.before, self.search]), ("shell", 1, "shell", 1))
        self.assertEqual(first_appearance(self.file, [response("start", "Check Writer.kt"), self.search]),
                         ("kast", 2, "task", 1))

    def test_the_wrong_path_can_have_the_right_filename(self):
        wrong = response("sh", "src/Writer.kt not found")
        self.assertEqual(first_appearance(self.file, [wrong, self.search]), ("kast", 2, "shell", 1))
        other = response("sh", "src/OtherWriter.kt and lib/src/pkg/Writer.kt.orig")
        self.assertEqual(first_appearance(self.file, [other, self.search]), ("kast", 2, "kast", 2))
        for prefix in ("./", "/repo/"):
            self.assertEqual(first_appearance(self.file, [response("sh", prefix + self.file)]),
                             ("shell", 1, "shell", 1))

    def test_ignore_later_checks_and_do_not_fill_evidence_gaps(self):
        unknown = {"mode": "sh", "input": "work sh", "omission": "restricted_paths"}
        self.assertEqual(first_appearance(self.file, [unknown, self.search]), ("unknown", 0, "unknown", 0))
        self.assertEqual(first_appearance(self.file, [self.before, unknown]), ("shell", 1, "shell", 1))
        for stop in ("check", "submit"):
            self.assertEqual(first_appearance(self.file, [response(stop, self.file), self.search]),
                             ("unseen", 0, "unseen", 0))

    def test_only_first_mentions_in_a_resolved_result_that_was_edited_qualify(self):
        from dataclasses import replace
        self.assertTrue(self.path.introduced)
        for change in ({"edited": 0}, {"name_by": "shell", "name_op": 1}, {"site_op": 4},
                       {"site_op": 0}, {"path_by": "request", "name_by": "request"}):
            self.assertFalse(replace(self.path, **change).introduced)

    def test_invalid_link_to_the_query_or_duplicate_file_is_rejected(self):
        from dataclasses import replace
        sites = {self.file: 2}
        edited = {self.file}
        check_traces([self.path], sites, edited)
        for bad in [[self.path, self.path], [replace(self.path, site_op=3)], [replace(self.path, edited=0)],
                    [replace(self.path, name_op=3)], [replace(self.path, name_by="unseen")],
                    [replace(self.path, path_op=1)], [], [replace(self.path, path_by="shell")]]:
            with self.assertRaises(ValueError):
                check_traces(bad, sites, edited)

    def test_first_visible_and_unknown_are_disjoint_across_files(self):
        from dataclasses import replace
        from repair_history import origin
        prior = replace(self.path, path_by="shell", name_by="shell", path_op=1, name_op=1)
        omitted = replace(self.path, path_by="unknown", name_by="unknown", path_op=0, name_op=0)
        for observations, expected in [([], "no_match"), ([replace(self.path, edited=0)], "no_match"),
                                       ([prior], "prior"), ([prior, omitted], "unknown"),
                                       ([prior, omitted, self.path], "first")]:
            self.assertEqual(origin(observations), expected)
