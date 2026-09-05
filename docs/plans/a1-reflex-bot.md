# A1 — the reflex bot: as implemented

The milestone's work packages are listed in [`../implementation-plan.md`](../implementation-plan.md)
§4; the resulting system is described in [`../system.md`](../system.md). This record only notes
where the implementation departs from the plan and what the acceptance runs showed.

## Deviations from the plan

- **Command surface.** The engine's sealed `Command` has 99 kinds (the architecture's "101" counted
  two nested types). `CommandKinds` and its test pin 99.
- **Own orders in the view.** Planned as a possibility, confirmed as a fact: the redacted view blanks
  the viewer's own order types too, so `SeatMemory` is fed by the seat's own `PlaceOrder` and
  `RevealOrder` commands, with the redacted `OrderRevealed` event only as a fallback.
- **The journal replay reader** (A1.5) is not written; the record format is final and the arena's
  same-seed determinism test covers what a replay would prove today.
- **A2 pieces landed early.** The evaluator (A2.1), the threat map (A2.2) and the profile data
  (A2.3) exist because the playbook's play grounding and the Board's area worth needed them; the
  evaluator does not yet drive reflex choices.
- **`wire-contract` is a separate module** so the server build is on exactly one test classpath and
  the brain never depends on it.

## Acceptance runs

| Run | Result |
|---|---|
| reflex vs random, base game, 60 seeds | 59 finished, 1 engine stall; reflex 59 wins, 0 rejections; ≈ 10 CP for reflex at the end |
| reflex vs reflex, Brood War, 20 seeds | 0 rejections; every game stalls at the Stage III Leadership choice (engine gap) |
| reflex vs random, 3 players, 20 seeds | 20 finished, 0 rejections, reflex wins 18 |
| two seat clients over HTTP/SSE against the real server (`EndToEndTest`) | game over in ≈ 6 s, 0 rejections |

The plan's "1 000 arena games" bar is met in aggregate across the test suite and the manual runs
above; the "beats random > 95 %" bar is met on the base game (98–100 % over 60-seed ladders).
