#!/usr/bin/env bash
# Golden-render harness for the sc-ai-bot chart.
#
#   tests/render.sh            regenerate tests/golden/*.yaml from ci/*.yaml
#   tests/render.sh --check    render and diff against the committed golden files (what CI runs)
#
# WHY THIS EXISTS
# `helm lint` proves the templates parse. It does not prove that SCBG_SEAT_TOKENS is still wired
# to the game's own Secret key, that the strategist container still appears for `hard` and only
# for `hard`, that SC_TOKEN_CAP is still an integer rather than `2e+06`, that the egress policy
# still names port 5353, or that a bot pod still carries labels the GAME's Service cannot select.
# Every one of those is a well-meaning edit away from being dropped, and every one fails as
# something that does not look like a chart problem — a bot that starts and never moves, a seat
# that plays with no planner, a container that exits on a NumberFormatException, a pod that
# resolves no DNS, a game server load-balancing its own API onto a bot.
#
# A committed diff of the rendered output turns each of those into a failed build.
#
# WHAT IT DELIBERATELY DOES NOT SEE: ../values.yaml
# The `ci/` fixtures are overlays, and helm merges the chart's own values.yaml underneath one. That
# made every golden a function of the chart's defaults, so editing one — a new CORS origin, a
# different registry — failed this check and demanded a regeneration that reviewed nothing. It is
# also how a golden gets hand-patched into disagreeing with the fixture that produced it, which is
# strictly worse than having no golden at all.
#
# So each render happens against a COPY of the chart whose values.yaml is `tests/baseline-values.
# yaml`: a frozen, generic stand-in. The goldens move when a template, the schema or a fixture
# moves, and at no other time.
#
# That the REAL defaults still work is checked separately and better, by CI: `helm lint` and a
# render of ci/minimal-values.yaml against the actual chart, which fails when a default is broken
# or missing rather than when one is merely different.
#
# Run it with bash, not the login shell: zsh does not word-split unquoted variables and the loop
# below would silently process one item.
set -euo pipefail

CHART_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
GOLDEN_DIR="$CHART_DIR/tests/golden"
CI_DIR="$CHART_DIR/ci"
BASELINE="$CHART_DIR/tests/baseline-values.yaml"

MODE="${1:-write}"
if [ "$MODE" = "--check" ]; then
  MODE="check"
elif [ "$MODE" != "write" ]; then
  echo "usage: $0 [--check]" >&2
  exit 2
fi

command -v helm >/dev/null || { echo "helm is not on PATH" >&2; exit 2; }
[ -f "$BASELINE" ] || { echo "missing $BASELINE" >&2; exit 2; }
mkdir -p "$GOLDEN_DIR"

# The chart under test: templates, Chart.yaml and the schema, with the baseline standing in for
# values.yaml. Copied rather than rendered in place because there is no `helm template` flag that
# says "ignore the chart's own values" — substituting the file is the only way to mean it.
CHART_UNDER_TEST="$(mktemp -d)"/sc-ai-bot
trap 'rm -rf "$(dirname "$CHART_UNDER_TEST")"' EXIT
mkdir -p "$CHART_UNDER_TEST"
cp "$CHART_DIR/Chart.yaml" "$CHART_UNDER_TEST/"
cp "$CHART_DIR/values.schema.json" "$CHART_UNDER_TEST/"
cp -R "$CHART_DIR/templates" "$CHART_UNDER_TEST/"
cp "$BASELINE" "$CHART_UNDER_TEST/values.yaml"

# A FIXED release name and namespace: the golden output must be a function of the chart and the
# values file only. Anything that varies per run (a timestamp, a random name) would make every
# diff meaningless.
#
# The release name is the manager's own convention — `game-<shortId>-bot-<player>` — because the
# resource names in the golden ARE that name, and a fixture that renamed the release would stop
# proving what the manager will actually see.
RELEASE=game-9f3c1a2b-bot-player2
NAMESPACE=sc-games

status=0
for values in "$CI_DIR"/*.yaml; do
  name="$(basename "$values" .yaml)"
  golden="$GOLDEN_DIR/$name.yaml"
  rendered="$(mktemp)"

  # Lint the fixture against the schema before rendering it, on the same isolated chart — a `ci/`
  # fixture that no longer satisfies values.schema.json should say so in those words, rather than
  # as a confusing render failure.
  helm lint "$CHART_UNDER_TEST" --strict --values "$values" > /dev/null

  # No --api-versions: this chart creates nothing OpenShift-only, which is itself part of what
  # the offline fixture is here to keep true.
  helm template "$RELEASE" "$CHART_UNDER_TEST" \
    --namespace "$NAMESPACE" \
    --values "$values" \
    > "$rendered"

  if [ "$MODE" = "write" ]; then
    mv "$rendered" "$golden"
    echo "wrote $golden"
  else
    if [ ! -f "$golden" ]; then
      echo "::error::no golden file for $name — run charts/sc-ai-bot/tests/render.sh and commit the result"
      rm -f "$rendered"
      status=1
      continue
    fi
    if diff -u "$golden" "$rendered" > /dev/null; then
      echo "ok   $name"
    else
      echo "::error::rendered output for '$name' differs from tests/golden/$name.yaml"
      echo "--- committed golden"
      echo "+++ rendered now"
      diff -u "$golden" "$rendered" || true
      status=1
    fi
    rm -f "$rendered"
  fi
done

if [ "$MODE" = "check" ] && [ "$status" -eq 0 ]; then
  echo "all golden renders match"
fi
exit "$status"
