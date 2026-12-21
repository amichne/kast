# Does one example in the skill listing change the first query?

This follow-up was motivated by the first five tasks of the [discovery trial](agent-discovery-plan.md).
Of 20 participants offered Kast, 12 queried it and all 12 began with `find`. We set this
plan during the sixth task, before changing the listing or giving it to any participant.
Finish the original three conditions unchanged. Treat this follow-up as a separate product
experiment on repeated cases.

## One intervention

Use the same 13 tasks, all original source tools, compiler answers, editor, Kotlin builds
and pinned workspace. Offer Kast to both groups. Give each group the local interface
from the discovery study. In the revised group change only the description shown in the
available skills and in the skill's front matter. The new text will be:

> Find Kotlin and Java callers, overrides, implementations and edit impact in Gradle projects. For a known declaration, run `kast uses --name NAME --file PATH --line LINE`. Add `--relation-in DIR` to scope uses. Check calls and callable references. For a name alone, run `kast find NAME`. Read the skill for relations, absence proofs, declared effects or a rejected call.

Use the previous description from [the frozen discovery prompt](agent_discovery.py) as
the other condition. Keep every other byte of both prompts and documents the same.
The local CLI help, recipes and query engine are identical. The example is optional.
No participant sees a filled-in command, suggested answer or compiler feedback.

## Participants and analysis

* Use **52 new sessions**, two conditions for Sol 6.2 low and Luna 6 high on each of
  13 tasks. On odd tasks start with the previous listing for Sol and the revised
  listing for Luna. Reverse on even tasks. Fresh context for every session and no
  access to earlier attempts. Use the [same procedure](agent-discovery-plan.md#three-conditions)
  and checks of the main installation. Do not replace failures or reuse prior responses.
* Primary outcome per session: the first semantic Kast command is a successful `uses`
  lookup of one of the supplied declarations by its name, file and line. Count the
  three flags in any order, accepting separate arguments or `--key=value`. Treat a
  leading `./` on the source path as equivalent. Do not count dispatch expansion.
  Optional relation scope and JSON are allowed. Exclude requests for documentation
  from the sequence of semantic commands. Sessions making no query count as misses.
  Save the matched label with the receipt. Count a command as successful only on exit 0.
* Use exact two-sided McNemar tests with Holm correction across both runners. Report
  disagreements and ties. An operational lookup measures tool use. It gives no credit
  toward an edit and cannot by itself show a better answer.
* Also report successful lookups of **both** targets during a session, attempts and
  failures, sessions making a query, and exact edits passing all 540 tests. Report
  inspection tokens by total, median and number of pairs with less output. Also
  include task and answer text in a separate sensitivity check. Count help and skill
  reads. Use the same tokenizer and exclusions as in discovery. An improvement in
  adoption with worse edits must be reported as such.
* Keep this targeted check separate from the source comparisons and the natural-task
  protocol. Do not combine sessions across trials, infer costs from inspection text or
  generalize beyond this controlled presentation of the listing.
