"""Select earlier KotlinPoet issues on separate source attempts and compare only fresh runs."""

import agent_repairs as study
from screened_repairs import Sample

# Local commits use the original kotlinpoet/src trees and a common build setup.
# The upstream revisions and source tree IDs are in the prompt record.
EARLY = "0fc62a68c122faf827bb9e50d324dc34279be571"
LATE = "66fca6ab45c1a2dbdea77b535c99e2f23806fca6"
SNAPSHOTS = {
    EARLY: ("contexts", "reflection", "statements"),
    LATE: ("annotated", "field", "value", "recursive", "blocks"),
}
TASKS = tuple(name for group in SNAPSHOTS.values() for name in group)
CONTRASTS = (("source", "focused"), ("source", "brief"), ("focused", "brief"))


def check_control(task: study.Task) -> None:
    if task.task not in SNAPSHOTS.get(task.base, ()):
        raise ValueError(f"Unexpected source for {task.task}")
    if task.skipped != 40 or task.passed < (890 if task.base == EARLY else 929):
        raise ValueError(f"Check the size of the regression suite for {task.task}")
    task.check_control("KotlinPoet", task.base)


sample = Sample("screen", TASKS, "x", "y", ("source", "brief", "focused"), check_control)
screen_slots = sample.screen_slots
trial_slots = sample.trial_slots
load = sample.load

if __name__ == "__main__":
    sample.report(CONTRASTS)
