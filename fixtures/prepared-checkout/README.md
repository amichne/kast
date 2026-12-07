# Prepared checkout fixture

The success case for reusing prepared state: a project prepares `main`, and a branch adds one
caller of `Ledger.record` (`Added.kt`) and removes another (`Removed.kt` now calls `total`).
The first caller query on the branch must return `expected.json`'s `branch` callers, which also
match a clean import of the branch.

`main/` and `branch/` are complete trees. `config/prepared-checkout/prepared-checkout materialize`
commits them, in that order, into a new repository; `check` compares one workspace's caller answer
with `expected.json`.
