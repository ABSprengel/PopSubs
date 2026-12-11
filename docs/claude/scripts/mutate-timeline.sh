#!/usr/bin/env bash
# Mutation check for CueTimeline's overlap resolution: each mutation breaks one rule on purpose,
# and CueTimelineTest must go red for every one of them. The source is restored from a
# byte-identical copy after each run, and on exit whatever happens.
#
# Usage: docs/claude/scripts/mutate-timeline.sh [mutation-id ...]   (default: all)
# Env:   MUTATE_LOG_DIR  where the log and status file go (default: $TMPDIR or /tmp, /popsubs-mutate)
# Exit:  0 if every selected mutation was caught, 1 otherwise, 2 on a setup error.
# Runs Gradle through build-sandboxed.sh, so it works inside and outside the agent sandbox.
set -euo pipefail

root=$(cd "$(dirname "$0")/../../.." && pwd)
src="$root/app/src/main/java/io/github/absprengel/popsubs/CueTimeline.kt"
log_dir=${MUTATE_LOG_DIR:-${TMPDIR:-/tmp}/popsubs-mutate}
mkdir -p "$log_dir"
log="$log_dir/mutate-timeline.log"
status="$log_dir/mutate-timeline.status"
backup="$log_dir/CueTimeline.kt.orig"

# id | literal anchor (must occur exactly once) | replacement
mutations=(
  'no-resolution|        if (limitMs <= 0) return|        return'
  'stack-containment|                if (shownUntil[b] <= shownUntil[a]) continue|'
  'swap-split|((lenA * shownUntil[b] + lenB * shownFrom[a])|((lenB * shownUntil[b] + lenA * shownFrom[a])'
  'limit-exclusive|                if (contestedUntil - contestedFrom > limitMs) continue|                if (contestedUntil - contestedFrom >= limitMs) continue'
  'negative-start|(cues[it].startTimeMs - preRollMs).coerceAtLeast(0)|(cues[it].startTimeMs - preRollMs)'
  'seek-file-start|cues[i].startTimeMs.coerceIn(shownFrom[i], shownUntil[i] - 1)|cues[i].startTimeMs'
  'shared-start|                if (shownFrom[b] <= shownFrom[a]) continue|'
  'no-clamp|                    .coerceIn(contestedFrom, contestedUntil)|'
)

cp -p "$src" "$backup"
restore() { cp -p "$backup" "$src"; }
trap restore EXIT
printf 'verdict: CRASHED (run did not finish)\nwhen: %s\nlog: %s\n' "$(date -Is)" "$log" > "$status"
{ echo "== mutate-timeline $(date -Is)"; echo "src: $src"; } > "$log"

caught=() survived=()
for entry in "${mutations[@]}"; do
  IFS='|' read -r id anchor replacement <<< "$entry"
  if [[ $# -gt 0 && ! " $* " == *" $id "* ]]; then continue; fi
  count=$(grep -cF -- "$anchor" "$src" || true)
  if [[ $count -ne 1 ]]; then
    echo "SETUP ERROR: anchor for '$id' matched $count times" | tee -a "$log" >&2
    printf 'verdict: SETUP ERROR (%s anchor matched %s times)\nwhen: %s\nlog: %s\n' "$id" "$count" "$(date -Is)" "$log" > "$status"
    exit 2
  fi
  ANCHOR=$anchor REPL=$replacement python3 -c '
import os, sys
p = sys.argv[1]; s = open(p).read()
open(p, "w").write(s.replace(os.environ["ANCHOR"], os.environ["REPL"], 1))' "$src"
  if cmp -s "$src" "$backup"; then
    echo "SETUP ERROR: mutation '$id' did not change the file" | tee -a "$log" >&2
    exit 2
  fi
  echo "== mutation $id" >> "$log"
  diff "$backup" "$src" >> "$log" || true
  run_log="$log_dir/mutation-$id.log"
  rc=0
  "$root/docs/claude/scripts/build-sandboxed.sh" testDebugUnitTest --tests '*CueTimelineTest' > "$run_log" 2>&1 || rc=$?
  cat "$run_log" >> "$log"
  if [[ $rc -eq 0 ]]; then
    survived+=("$id"); echo "-- $id SURVIVED (tests stayed green)" | tee -a "$log"
  elif grep -q 'CueTimelineTest > .* FAILED' "$run_log"; then
    caught+=("$id"); echo "-- $id caught" | tee -a "$log"
  else
    # A compile error is red for the wrong reason: it says nothing about the tests.
    survived+=("$id"); echo "-- $id: build failed without a test failure (not a catch)" | tee -a "$log"
  fi
  restore
done

verdict=PASS; [[ ${#survived[@]} -eq 0 ]] || verdict=FAIL
printf 'verdict: %s\nwhen: %s\ncaught: %s\nsurvived: %s\nlog: %s\n' \
  "$verdict" "$(date -Is)" "${caught[*]:-}" "${survived[*]:-}" "$log" > "$status"
cat "$status"
[[ $verdict == PASS ]]
