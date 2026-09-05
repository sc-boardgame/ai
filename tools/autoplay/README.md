# autoplay — random/heuristic seat client (spike A0)

Plays whole games against a running [`server`](../../../server) by repeatedly reading
`GET /api/legal-commands` for each seat it holds, picking one command with a weighted-random
policy, and `POST`ing it. Built on `sc-console/core` from the sibling
[`ui-console`](../../../ui-console) checkout.

It is not an AI. It exists to prove the seat-client loop, to measure the decision surface
(legal-list sizes per phase, commands per round, battle sequences) and to fuzz the engine — see
`docs/architecture.md` Appendix A and B for what it found.

## Run

```sh
# 1. build the console core once
(cd ../../../ui-console && npm install && npm run build)

# 2. start a server with a known roster and injected seat tokens (JDK 24)
(cd ../../../server && ./gradlew installDist -q && \
  SCBG_PLAYERS=player1,player2 SCBG_RULESET='{"broodWar":false,"variants":[]}' SCBG_SEED=4242 \
  SCBG_SEAT_TOKENS=player1=tokA,player2=tokB SCBG_ADMIN_TOKEN=dev SCBG_PERSISTENCE=memory \
  build/install/sc-board-game-server/bin/sc-board-game-server)

# 3. play
node autoplay.mjs --base http://localhost:7070 --token tokA --token tokB --seed 7 --log game.log
```

Flags: `--max N` (command cap, default 20000), `--seed N` (policy RNG), `--verbose` (full command
and event lines in the log), `--aggressive` (bias toward moving units, which is how battles happen
under random play), `--log FILE` (write the per-command log there instead of printing the tail).
`SC_CONSOLE_CORE=/path/to/dist/core/index.js` overrides where the console core is loaded from.

Output is a JSON summary: commands, rounds (counted from `PlanningPhaseBegan`), battles, legal-list
size quantiles overall and per phase, command and event histograms. `GAME OVER` or `STUCK` lines in
the log say how the game ended; `STUCK` means no seat had a legal command although the game was
not over — an engine gap, not a policy problem.

## Policy

Weighted random over the *kinds* offered, then uniform within a kind. Undo-like kinds
(`Unpair*`, `Unassign*`, `Unplace*`) and self-destruction (`Destroy*`) are never chosen unless they
are the only option; pass/confirm kinds get a low weight; repeating the same non-pass kind many
times in a row decays its weight so Build and Move loops terminate.
