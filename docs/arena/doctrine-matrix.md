# Doctrine × doctrine matrix

Reflex bots (balanced temperament), two-player base game, 20 seeds per pairing, row doctrine's win
rate over decided games. Produced by `ai.sim.MatrixMain 20`; regenerate after any change to the
playbook, the doctrines or the reflex policies.

| row wins vs → | CP_RACE | ECONOMY_BOOM | SPECIAL_VICTORY_RUSH | TURTLE | DENIAL |
|---|---|---|---|---|---|
| CP_RACE | 50% | 65% | 55% | 74% | 50% |
| ECONOMY_BOOM | 35% | 50% | 30% | 45% | 35% |
| SPECIAL_VICTORY_RUSH | 60% | 55% | 50% | 67% | 65% |
| TURTLE | 50% | 40% | 45% | 50% | 55% |
| DENIAL | 60% | 55% | 55% | 63% | 50% |

Reading: in the short two-player games the Event deck produces (3–5 rounds), doctrines that claim
conquest areas early (`CP_RACE`, `SPECIAL_VICTORY_RUSH`, `DENIAL`) dominate the long-game doctrines
(`ECONOMY_BOOM`, `TURTLE`). No doctrine is degenerate (none loses every pairing), so all five stay in
the per-game sampling; `ECONOMY_BOOM`'s worker-first opening is the first candidate for retuning.
