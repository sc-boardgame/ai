# Track S — the strategist: as implemented

The steps S1–S6 are listed in [`../implementation-plan.md`](../implementation-plan.md) §8; the
resulting system is described in [`../system.md`](../system.md) §12–15. This record notes where the
implementation departs from the plan and what the acceptance runs showed.

## Deviations from the plan

- **`strategist` does not depend on `tactician`.** Architecture §7.1 lists `tactician` among the
  strategist's dependencies. `HardSeat` instead takes a factory from `OrderPlanner` to the inner
  `Bot`, so `sim` (`HardFactory`) and `brain-app` (`HardTier`) supply a `TacticalBot` and the
  strategist module stays a library of `brain` + `playbook` + `api`. Pre-evaluated candidates
  (§5.6.2) are therefore handed to `ReportBuilder` as data (`Extras.candidates`); nothing computes
  them yet, so reports currently carry an empty candidate list.
- **`POST /v1/plans` (strategist → brain) is not served.** The brain pulls plans with the long-poll
  and `latest` instead of the strategist pushing them; with one game per pod the pull is the
  simpler half of the same contract and `PlanCache` on the brain side is where a pushed plan would
  land. The in-process binding shares the scheduler's cache directly.
- **The planets hash excludes order stacks.** A first version hashed stack owners too, which
  invalidated every plan on the next placement. Units and bases per area are hashed; token
  movements are the surprise detectors' business (§5.11), not a reason to discard the plan.
- **The battle stance is accepted but never posted.** `CallKind.STANCE` exists in the schema, the
  model policy (Sonnet) and the scheduler budgets; the Hard seat does not post it, and the prompt
  shape for a stance (a `BattleStance` schema) is not written. The reflection memo, which this
  record first listed alongside it, is posted since the learning-loop change: one `reflection`
  call per completed round with a plan, its notes carried as `SituationReport.memo` into the next
  round's reports (`system.md` §15).
- **The static prefix does not carry the doctrine.** §5.6.2 puts "persona and doctrine" in the
  static tier; the doctrine can switch mid-game, so it is rendered in the slow tier and echoed in
  the plan's assumptions instead. The persona is static, per faction, from the knowledge base.
- **Contingency `then` is a fixed shape**, not free text: a play and target and/or an order type
  and planet, plus a note — what `PlanAwareOrderPlanner` can act on without another call.
  `RoundPlan.plays[].params` is likewise `target`/`source` rather than a free map, because
  structured outputs require closed objects.
- **Battle outcomes are inferred from view diffs**, not from events: `Bot` has no event hook, so
  `FactsBuilder` reads a lost battle as "our units gone from a planet where enemies remain". An
  event-fed ledger would be exact; the diff is enough for the trigger vocabulary today.
- **Server-side refusal fallbacks are not enabled.** A refusal is handled as "no plan this round"
  (§5.6 failure handling) rather than re-routed to another model.
- **Modes 1 and 3 are recorded but mode 1 does nothing extra yet**: `WaitMode.LOCAL` acts through
  the inner bot with its normal budget; the enlarged tactician budget of §5.11 needs the planning
  simulation of Track T (T5).
- **Build-time rules copy.** The engine's `docs/rules.md` is copied into
  `strategist/build/generated-resources` by a `Copy` task rather than digested at build time; the
  digest is computed at first use from that text and memoized, so it is a pure, tested function.

## Sizes measured

| Text | Tokens (chars/4) |
|---|---|
| static prefix, base game, per faction | 13 400 – 13 650 |
| static prefix, Brood War, per faction | 16 950 – 17 100 |
| slow + volatile tiers, first Planning phase of seed 11 | ≈ 680 |

## Acceptance runs

| Run | Result |
|---|---|
| `ClaudeStrategist` through a fake transport | plan, refusal, truncation, provider error, malformed and invalid plans each answered as designed; per-kind models, efforts and timeouts as §5.6.1 |
| recorder → `RecordedStrategist` | three responses replayed by key; a missing key is "not recorded" |
| §5.11 worked example (`HardSeatTest`), seed 11 | cycles 1–2 mode 0 from the background plan (Research at home, Mobilize on the expansion); the opponent's token on our home before cycle 3 scores 5.0 → mode 2; the urgent draft arrives; the seat places Build on the home planet with provider `…+plan.v3` |
| Hard (null strategist) vs reflex, 3 seeds | 0 rejections |
| Hard over a canned strategist, then the recording replayed | identical journals and winners; plans used in both |
| `strategist-app` in process with a recorded strategist | 202 → 200 with the plan on the long-poll; 204 on a refusal and at the timeout; metrics report 1 plan, 1 no-plan, 22 303 tokens, $0.072 |

No call to the real API was made in this track (no key in the build environment); the SDK request
shape is checked without a network.
