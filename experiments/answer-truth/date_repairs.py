"""Compare adding Kast to the same search advice on fresh date and time repairs."""

import agent_repairs as study
from screened_repairs import Sample

# The exact source parent and subtree IDs for each JVM build are in date-prompts.json.
BASES = {
    "isoweek": "e9acf58a3d318e65742efa349b3772ecc7a11b59",
    "construct": "e7cd77c108caa5c2dcbc838dfdcd1e12a8c5a3ab",
    "parse": "009fb30eb1759716d89e281801628534aaf7c54f",
    "arithmetic": "ca061720270024015e48e3f56ded281c00a5ee6e",
    "transition": "fa17a4881425682c259f06765512a7864f657253",
    "injection": "e48fd89af5e57928587cec00d73252a75f16a2a7",
    "tzcontext": "2e02e60b5767b38512d73af27118f3cf709b0f07",
}
TASKS = tuple(BASES)
BASELINE = dict(zip(TASKS, (542, 561, 574, 586, 593, 596, 602), strict=True))
CONTRASTS = (("checklist", "assisted"), ("source", "assisted"), ("source", "checklist"))


def check_control(task: study.Task) -> None:
    if task.task not in BASES:
        raise ValueError(f"Unexpected date and time issue {task.task}")
    if task.skipped != 1 or task.passed < BASELINE[task.task]:
        raise ValueError(f"Check the size of the regression suite for {task.task}")
    task.check_control("kotlinx-datetime", BASES[task.task])


sample = Sample("date", TASKS, "q", "z", ("source", "checklist", "assisted"), check_control)
screen_slots = sample.screen_slots
trial_slots = sample.trial_slots
load = sample.load

if __name__ == "__main__":
    sample.report(CONTRASTS)
