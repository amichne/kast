"""Token reports count the entire conversation and explicitly identify cache hits."""

import unittest

import local_trial as trial


def response(prompt, cached, completion):
    return {"model": trial.MODEL,
            "usage": {"prompt_tokens": prompt, "completion_tokens": completion, "total_tokens": prompt + completion,
                      "prompt_tokens_details": {"cached_tokens": cached}}}


class LocalTrialTest(unittest.TestCase):
    def test_cache_hits_are_part_of_input_and_totals_include_previous_prompts(self):
        rows = [trial.usage(response(200, 0, 6), 1), trial.usage(response(240, 205, 10), 2)]
        self.assertEqual({"turns": 2, "input": 440, "cached": 205, "uncached": 235, "output": 16, "total": 456},
                         trial.totals(rows))
        with self.assertRaises(ValueError):
            trial.totals([rows[-1]])

    def test_refuses_partial_receipts_cross_session_cache_and_different_models(self):
        wrong = response(10, 0, 5)
        wrong["usage"]["total_tokens"] = 0
        for result in (wrong, {"model": trial.MODEL, "usage": {}}, response(10, 11, 1), response(10, 1, 1),
                       dict(response(10, 0, 1), model="different"), response(-1, 0, 5)):
            with self.subTest(result=result), self.assertRaises(ValueError):
                trial.usage(result, 1)
        with self.assertRaises(ValueError):
            trial.totals([])
