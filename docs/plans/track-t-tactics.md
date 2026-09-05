# Track T — tactics, beliefs and evaluation: as implemented

Steps T1–T9 of `../implementation-plan.md` §8. The system is described in `../system.md`; this
record keeps the deviations and the measurements.

## Deviations from the plan

- **T1** card knowledge accumulates only the positive facts public events give (recovered cards,
  announced technology cards); everything else the view already shows. The priors table is learned
  from reflex-bot games, so Research off a base planet — a bluff reflex bots never make — is kept at
  a 5 % floor rather than the measured 0 %.
- **T4** is flat Monte Carlo over the offered commands (PIMC restricted to depth 1, as the
  architecture allows), not ISMCTS; ISMCTS exists for card placement only, at the Commander budget.
- **T5** samples opponents' remaining placements through their reflex bots on the determinized
  state rather than directly from the priors table; the table is still what the determinizer uses
  for the tokens already on the board.
- **T6** measures a technology's value by whole games (a pinned seat that buys it first) rather than
  by isolated determinized battles, because the engine has no way to stage a battle outside a game.
- **T9** the commander's log and personas are strategist-side (Track S).

## Measurements

| Run | Result |
|---|---|
| reflex vs random, 100 seeds | 97 wins of 99 finished, 0 rejections |
| tactical (stance only) vs reflex, 60 seeds | 31–29 |
| tactical (stance + battle) vs reflex, 60 seeds | 31–29 |
| tactical (stance + battle + planning) vs reflex, 60 seeds | 38–22 (63 %) |
| tactical with planning vs tactical without, 30 seeds | 21–8 |
| tactical with shopping search vs without, 40 seeds | 23–17 |
| commander (ISMCTS card placement) vs tactical, 16 seeds | 14–2, about 26 s per game |
| tuning loop, 8 iterations × 16 games at a small tactical budget | no perturbation of `Weights.DEFAULT` was accepted (challenger win rates 38–50 %); the default vector stays bundled |
| doctrine matrix | `../arena/doctrine-matrix.md` |
