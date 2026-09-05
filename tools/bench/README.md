# bench — in-process random self-play (spike A0)

Drives the engine directly, no server: builds a game with the server's `Bootstrap`, then loops
`legalCommands` → uniform random pick (minus self-destruction and undo kinds) → `reduce` until the
game is over, and reports `reduce` and `legalCommands` cost. This is the shape of a search
rollout, so its numbers set the tactician's budget in `docs/architecture.md` §5.4. It also dumps the
top flow frame, non-discarded Event cards and hand/pile sizes whenever a game stalls (no legal
command for any seat while not over) — the reproducer for Appendix B.

## Run

Needs the `server` install distribution (it carries the engine, PCollections and Jackson) and a
JDK 24:

```sh
(cd ../../../server && ./gradlew installDist -q)
CP="../../../server/build/install/sc-board-game-server/lib/*"
javac -cp "$CP" Bench.java
java  -cp "$CP:." Bench 10        # 10 base-game games
java  -cp "$CP:." Bench 5 bw      # 5 Brood War games
```

Sample output (JDK 24, one thread, warm):

```
games=10 finished=7 rounds=36 commands=1509 in 6.1s => 249 reduce/s (avg 58.5 us),
legalCommands calls=2256 (avg 2620.5 us, avg size 10.2)
```

Note the asymmetry: `reduce` is ~60–150 µs, `legalCommands` ~2.2–2.6 ms because it validates every
candidate through `decide`. A rollout policy that constructs commands and lets `reduce` validate
them runs roughly an order of magnitude more simulations per second.
