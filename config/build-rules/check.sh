#!/usr/bin/env bash
# The check that `rule_evals.py` runs in a copy of the repository. A copy has no Git metadata, no build output and
# no configuration cache.
set -euo pipefail

# The settings and one resource task ask Git for the revision.
export GIT_AUTHOR_NAME=eval GIT_AUTHOR_EMAIL=eval@example.invalid GIT_AUTHOR_DATE=2000-01-01T00:00:00Z
export GIT_COMMITTER_NAME=$GIT_AUTHOR_NAME GIT_COMMITTER_EMAIL=$GIT_AUTHOR_EMAIL GIT_COMMITTER_DATE=$GIT_AUTHOR_DATE
git init --quiet
git add --all
# The settings of the caller do not belong to the inputs.
git -c commit.gpgsign=false -c core.hooksPath=/dev/null commit --quiet --message=eval

# The first line has the checks of the whole repository. A result from the build cache would not show that this copy
# gives it. Each module gets its Detekt and compiler settings from one plugin, so the modules that a case changes stand
# for the others.
./gradlew --console=plain --continue \
  verifyClosedFlow --rerun verifyJsonContracts --rerun verifyKastArchitecture --rerun verifyFileLengthBaseline --rerun \
  :coordinator:verifyPublicQueryGeneration checkMainKotlinFileLength checkTestKotlinFileLength \
  :change:mutation:detekt :distribution:contract:detekt :distribution:output:detekt :symbol:service:detekt

# Detekt and the compiler report nothing when they pass. The counts of the Detekt baselines show what they read.
find . -path '*/build/reports/*' \( \
  -path './build/reports/closed-flow/*' -o -path './build/reports/json-contracts/*' \
  -o -path './build/reports/kast-architecture/*' -o -path './build/reports/kotlin-file-length/*' \
  -o -path '*/reports/detekt/baseline-*.txt' \) -type f -print0 |
  LC_ALL=C sort --zero-terminated |
  xargs -0 tail --verbose --lines=+1 >build/rule-evals.txt
