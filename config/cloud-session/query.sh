# shellcheck shell=bash
# Shared by seed preparation and both Control entry points.
query() {
  local timing=$1 answer start=$SECONDS
  shift
  answer=$("$@" query --workspace "$PWD" --name KastDirectToolSession --in kotlin/apps/control/src/main \
    --source-set main --fields name,location --max-results 2 --json) \
    || { echo "KAST_QUERY_FAILED: $timing=$((SECONDS - start)) $answer" >&2; exit 1; }
  echo "cloud-session:verify $timing=$((SECONDS - start))"
  # Empty failure and omission lists only describe this page. Check the whole answer too.
  jq -se --arg root "$PWD" "
    def full_window: .type == \"FINAL\" and .start == 0 and .end == .total and .total != null;
    def complete_rows:
      .next_cursor == null and (.row_window != null or .invocation != null) and
      (.row_window == null or (.row_window | full_window and .total == 1)) and
      (.invocation == null or (.invocation |
        .stop.type == \"COMPLETED\" and .accumulated_row_count == 1 and
        .preview.type == \"INLINE\" and .preview.row_count == 1));
    length == 1 and .[0].type == \"COMPLETE\" and
    (.[0].document |
      .status == \"COMPLETE\" and .live.root == \$root and .coverage.exhaustive == true and
      .original_evidence_summary.failure_count == 0 and .original_evidence_summary.omission_count == 0 and
      .failures == [] and .omissions == [] and complete_rows and
      (.evidence_window | full_window) and
      (.deferred_evidence == null or .deferred_evidence == []) and
      (.items | length == 1 and .[0].name == \"KastDirectToolSession\" and
        .[0].location.file == \"kotlin/apps/control/src/main/kotlin/io/github/amichne/kast/cli/direct/KastDirectToolSession.kt\"))" \
    <<< "$answer" > /dev/null || { echo "KAST_QUERY_INCOMPLETE: $answer" >&2; exit 1; }
}
