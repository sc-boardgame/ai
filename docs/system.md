# The AI player — system description

> What exists in this repository and how it works. The design rationale is in
> [`architecture.md`](architecture.md); the roadmap and what is not built yet is in
> [`implementation-plan.md`](implementation-plan.md).

## 1. Shape

A bot is an ordinary seat. It reads a redacted `PlayerView`, is handed the commands the engine
offers it, and answers with one of them. Everything a bot knows comes from that view, the offered
list, the redacted events it has seen, and its own past commands. Hidden information never reaches
it — the engine's view projector strips it upstream, in process (arena) and over HTTP (server) alike.

```
 ┌───────────────────────────── brain ─────────────────────────────┐
 │ SeatInput(view, legal, seq) ─▶ DecisionRouter ─▶ Cluster        │
 │        + SeatMemory                                 │            │
 │                                       provider chain per cluster│
 │                                       (reflex policies, playbook│
 │                                        planner) ─▶ DefaultPolicy│
 │                                                     │            │
 │ Decision(command, cluster, provider, candidates, playInstance) ◀┘
 └─────────────────────────────────────────────────────────────────┘
        ▲ arena: Engine in process            ▲ brain-app: HTTP + SSE seat client
```

Modules and the direction of dependencies:

| Module | Contents | Depends on |
|---|---|---|
| `brain` | seat model, router, reflex policies, profiles, playbook-facing planner interface, threat map, evaluator, board helpers and text rendering, decision journal, wire codec | `rulesEngine` (included build), PCollections, Jackson |
| `playbook` | named plays as data, play grounding, the play-driven order planner | `brain` |
| `tactician` | the determinizer, rollouts on the embedded engine, the tactical bot | `brain`, `playbook` |
| `sim` | the arena, random baseline, ladder, CLI | `brain`, `playbook`, `tactician` |
| `brain-app` | HTTP/SSE seat client, environment configuration, `/healthz`, `/metrics`, `main`; the brain image's Dockerfile | `brain`, `playbook`, `tactician`, `sim` |
| `wire-contract` | tests only: the brain's codec against the server's, and an end-to-end game against the real server | `brain`, `brain-app`, `server` (included build) |

`settings.gradle.kts` finds `rulesEngine` (and, for `wire-contract`, `server`) as sibling
checkouts by walking up from the repository root, the same way `server` finds the engine.
`.engine-ref` and `.server-ref` name the revisions CI checks out beside the repository. The
toolchain is Java 24, as in the engine.

## 2. The seat model (`ai.brain.seat`)

- **`SeatInput`** — the redacted `PlayerView`, the offered `Command` list, and the sequence
  number of the view (the server's `seq`, or the arena's command count).
- **`SeatMemory`** — what the view does not carry: the seat's own face-down orders for the round
  (type, planet, special flag, placement cycle, play instance), the order it last revealed, and
  the round counter. The redacted view blanks every order, including the viewer's own, and the
  redacted `OrderPlaced` event drops the type for everyone, so a seat must remember its own
  placements from the `PlaceOrder` commands it submitted. `afterCommand`/`afterDecision` and
  `afterEvent` return the next memory; a `PlanningPhaseBegan` event resets the round.
- **`Decision`** — the chosen command, the cluster it was routed to, the provider that answered,
  the scored candidates, and the playbook play instance it serves (if any).
- **`DecisionRng`** — the only randomness inside a decision, seeded from
  `(gameSeed, seat, seq)`, so the same inputs reproduce the same choice.
- **`Bot`** — `Decision decide(SeatInput, SeatMemory)`; pure in its inputs plus the bot's seed.

## 3. Routing (`ai.brain.router`)

`DecisionRouter.classify(view, offered)` reads the top frame of `flow.stack()` and the set of
offered command kinds and returns a `DecisionContext` with one `Cluster` (the decision classes of
the architecture's §5.3): setup steps, `PLANNING_PLACE_ORDER`, `EXECUTION_REVEAL`,
`EXECUTION_EXECUTE_OR_EVENT`, `BUILD_PURCHASES`, `MOBILIZE_MOVE_UNITS`, `RESEARCH`, the battle
clusters (start abilities, arrangement, support, card placement, resolve, pending choice, retreat),
`REGROUPING_PLAY_EVENT_CARD`, `DISCARD_TO_HAND_LIMIT`, and so on. A single offered command is
`SINGLE_CANDIDATE`; a list of only confirm/pass/decline/undo kinds is `MECHANICAL`; anything no
rule recognises is `UNKNOWN`. The switch over `Frame` is exhaustive, so a new frame kind fails
compilation here.

`CommandKinds` classifies every one of the engine's 99 command kinds into a preference class
(`ACT`, `CONFIRM`, `PASS`, `DECLINE`, `UNDO`, `DESTROY`) with an exhaustive switch — a new command
kind fails compilation until it is classified.

## 4. The reflex layer (`ai.brain.reflex`)

`ReflexBot` maps each cluster to a chain of `Policy` providers and ends every chain with
`DefaultPolicy`, so it always answers with an offered command. Each policy gets a `Situation`
(context, input, memory, `Board`, profile, RNG) and returns a decision or empty. Candidate choice is
`Choice.pick`: argmax at temperature 0 (ties broken by the RNG), softmax otherwise; the profile
sets one temperature per decision family.

| Policy | What it decides |
|---|---|
| `SetupPolicy` | faction (uniform), Leadership card (strength; the Special Victory card under a Special-Victory doctrine), planet placement (planet worth, away from enemy bases), base placement (place now only if the planet in hand is not better; best area by worth and unit limit), z-axis route (reach from home, no road for enemies), starting forces (cover valuable areas, keep the base garrisoned, transport toward the best neighbour), installation area |
| `PlanningPolicy` | delegates `PlaceOrder` to the `OrderPlanner` (§6) and labels the decision with the play instance |
| `ExecutionPolicy` | which own top-of-stack order to reveal (type known from memory), execute vs. Event-card option (a Build with no workers takes the card) |
| `BuildPolicy` | units first by strength and targeting coverage into safe areas, workers up to what the Resource cards can employ, a transport toward areas worth taking, a building before a module, the base where the most units stand; every loop is bounded by the engine or by a target each purchase moves toward |
| `MobilizePolicy` | attack the enemy area the temperament's margin allows (up to the limit + 2), otherwise claim empty valuable areas one unit at a time, keep a garrison, pass; recomputed from the view each call so `movedThisOrder` makes it converge |
| `ResearchPolicy` | always draw the Combat cards; buy the priciest affordable technology with the most copies; special capability: the extra Event card |
| `BattlePolicy` | guard token if offered; pair where we can target and they cannot; support the weakest skirmish it can help; best matching standard card to the skirmish with the most at stake, deck play when the hand is weak, reinforcement only where its icon applies; casualty choices lose the cheapest own unit and take the strongest enemy; retreat to base, then own units, then room |
| `RegroupingPolicy` | Event card by printed-effect worth and resolution fit (units onto base planets, depletion onto opponents); discard composed as the weakest cards down to the hand limit |
| `DefaultPolicy` | confirm > pass > decline > act > undo > destroy |

## 5. Profiles (`ai.brain.profile`)

`PolicyProfile(doctrine, temperament, temperatures)`. `Doctrine` (`CP_RACE`, `ECONOMY_BOOM`,
`SPECIAL_VICTORY_RUSH`, `TURTLE`, `DENIAL`) carries an order-mix prior and a priority list over play
names. `Temperament` (`AGGRESSIVE`, `BALANCED`, `DEFENSIVE`, `OPPORTUNISTIC`) sets the attack
margin, the minimum garrison and the Event-card preference. `PolicyProfile.random(rng)` samples a
profile per game and seat; `EASY` runs every temperature hot.

## 6. Order planning and the playbook (`ai.brain.plan`, `ai.playbook`)

An `OrderPlanner` ranks the offered `PlaceOrder`s for one placement and returns
`RankedPlacement`s (command, score, play instance).

- `HeuristicOrderPlanner` (brain) scores a placement by its intended use on that planet, the
  doctrine's order mix, stack effects (a token on top executes first and delays what it covers)
  and the Build-below-Mobilize pattern.
- `PlaybookOrderPlanner` (playbook) grounds every `Play` against the view with `PlayFinder`,
  continues plays already in progress this round (their remaining steps rank first), then takes the
  highest-priority feasible plays under the doctrine. A step's score is scaled by how well the
  current cycle fits its timing (`EARLY` in cycles 1–2, `LATE` in 3–4).

A `Play` is data: a name, the order pattern (`OrderSpec`: type, target or source planet, timing,
which later order it must stay below), and the rule ids it relies on. The base-game playbook:
`EXPAND_FOUND_BASE` (Build early, Mobilize late on the same planet), `FOUND_BASE`, `CLAIM_AREAS`,
`REINFORCE`, `ASSAULT`, `BLOCK`, `TECH_UP`, `ECONOMY_TURN`, `EVACUATE`. The play instance id
(`NAME(planet)`) travels on the decision into seat memory and the journal, so a placed order can be
traced to the play it serves and the next placement knows which plays are half done.

## 7. Board, threat map, evaluator (`ai.brain.board`, `ai.brain.belief`, `ai.brain.eval`)

- **`Board`** wraps a view plus the catalog: units by area and controller, bases, transports and
  routes, adjacency, control, order legality, area and planet worth. Rule predicates delegate to
  the engine's own `engine.query` classes. Area worth weights conquest points far above resource
  capacity. **`BoardText`** renders the board as text (per planet: areas, units by owner, bases,
  the order stack; per player: conquest points, workers, hand size, bases, transports).
- **`ThreatMap.forPlayer`** — for each planet, the enemy force (strength and count) that can reach
  it this round: units on the planet plus units on adjacent planets whose owner has a transport on
  a connecting route.
- **`CardKnowledge`** (kept in `SeatMemory`) — cards an opponent is known to hold, from public
  events (Combat cards recovered by a Strategy card, technology cards announced on their way to
  hand); forgotten when discarded. The determinizer deals them into that opponent's sampled hand
  first.
- **`OrderPriors`** — `P(type | planet context)` for face-down tokens (contexts: the owner has a
  base there / units only / adjacency only), a JSON resource learned from arena games by
  `ai.sim.PriorsMain`, which sees full state through the arena's decision listener.
- **`Tempo`** — End-Draws-Near count, the estimated stage of the top Event card, each player's
  conquest points, pace per round and distance to their victory threshold.
- **`Evaluator.score(board, seat)`** — the position score with named terms: conquest points (scaled
  toward the seat's victory threshold), conquest income, workers, resource capacity, bases, army,
  garrison, exposure, development, hand quality, Special Victory progress, and a paranoia term
  subtracting the best opponent's score. `Weights.bundled()` loads `ai/brain/eval/weights.json`
  (written by the tuning loop) and falls back to `Weights.DEFAULT`.
- **`TechValues`** — per faction, each technology's measured win-rate delta, computed offline by
  `ai.sim.TechValueMain` (a reflex seat pinned to the faction that buys the technology first, against
  sampled-profile opponents, minus its baseline) and bundled as `ai/brain/eval/tech-values.json`;
  the Research policy adds it to a purchase's score and raises anti-air technologies when the
  opponent fields flyers.

**Payments** (`ai.brain.reflex.PaymentPlanner`): every construction command's canonical payment
is re-composed — permanent resources first, then cards the seat is about to lose at Regrouping
(no base on the planet, or an enemy unit in the area), force-mined once to deny them, then the rest
by lowest remaining room — and checked with the engine's own legality query; the canonical payment
stands when the price cannot be covered.

**Opening book and doctrine switching** (`ai.brain.profile`): `OpeningBook` holds per-faction
weights (conquest, minerals, gas, unit limit, spread) the setup policy applies to planets, base
areas and starting forces. `DoctrineSwitching.exit` evaluates the doctrine table's exit conditions
at the first placement of a round (a Special-Victory rush without progress by round 4 becomes a
point race, a point race trailing by five becomes denial, an economy boom under home threat
turtles, a turtle behind on points with the End near races, denial in the lead races); the bot
switches its doctrine and tags the decision's provider with `{doctrine->NAME}`. A profile can also
pin a faction and a technology path (used by the offline measurements).

## 7a. The tactician (`ai.tactician`)

**`Determinizer.sample(view, catalog, memory, seed)`** turns a redacted view into one full
`GameState` the engine can run, filling every hidden field consistently with what the view shows:

| Hidden field | How it is filled |
|---|---|
| opponents' hands, every draw pile | from the faction's card pool (base-game or Brood War availability) minus the cards visible elsewhere (technology deck, discard, play area, own hand, cards face-up in the battle), shuffled; exactly `handSizes`/`combatCardDrawPileSizes` cards each |
| face-down orders | our own from `SeatMemory`; each opponent's drawn from his printed token supply minus what he revealed this round, with a prior by planet context (base: Build-heavy; units only: Mobilize-heavy; adjacent only: Mobilize); the revealed order (public on the Execution frame, its planet on the Build/Mobilize/Research/Battle frame or from memory) keeps its exact id, and indices follow the engine's `placedCount` semantics |
| the Event deck and others' drawn cards | the unseen event cards stacked by stage and shuffled within a stage; `drawnEventCardCounts` cards go to their holders first (`Revealed` once Step 8 has begun, `DrawnUnread` before), then `eventDeckSize` cards form the deck |
| opponents' face-down battle cards | a standard from the opponent's sampled cards for every skirmish the view blanked once that side has placed (`BTL-BG-070`: the attacker first) |
| pending Leadership commitments | a card of that faction and stage the player could still choose |
| `rng` | `Rng.seeded(fresh seed)` |

Redacting the sample for the viewer gives the original view back, and the engine offers the viewer
exactly the same commands from the sample as from the true state — both are tested at Planning,
Execution, Build, Battle and Regrouping positions and under Brood War.

**`Rollout.play(start, me, bots, memories, horizon, stepCap)`** plays a sampled state forward with
a bot per seat until a `Horizon` (`orderResolved(order)`: the frames resolving that order have
popped; `roundEnd()`: the next Planning phase began), then returns the evaluator's score for `me`.
A refused command falls back to the first offered one; an engine exception or a stall marks the
playout incomplete so the caller discards it.

**`Search.evaluate`** is the generic flat Monte Carlo of §5.4: for each of `samples`
determinizations every candidate command is applied, the game is played out with reflex bots (the
seat under evaluation plays its own reflex policy) to a horizon, and the evaluator scores the
position; a candidate's score is the mean (the lower quartile for a defensive temperament) over the
samples in which it completed.

**`BattleSearch`** applies it inside a battle: skirmish pairing, support assignment, Combat-card
placement (one candidate per distinct value pair for the skirmish with the most at stake, plus the
deck play) and retreats, pre-ranked by the reflex battle heuristics and cut to the top `k`, played
to the end of the battle.

**`CardPlacementIsmcts`** is the Commander tier's card-placement search: information-set MCTS
whose nodes are the sequence of our own placement commands, with availability-counted UCT over the
actions legal in each determinization, one expansion per iteration, reflex playouts to the order's
resolution, and the most-visited root action chosen.

**`TacticalBot`** is the Medium and Hard tier: a `ReflexBot` whose searched decisions are

| Decision | Method | Provider tag |
|---|---|---|
| Move Units stance (reflex default, `HOLD`, `STAY`, all-in `ATTACK(area)`), committed per order | stance rollouts over `Budget.samples` determinizations to the order's resolution | `tactician.mobilize[<stance>]` |
| the four battle clusters | `BattleSearch` (`battleTopK` × `battleSamples`) | `tactician.battle` |
| card placement at the Commander budget | `CardPlacementIsmcts` (`ismctsIterations`) | `tactician.ismcts` |
| Planning placements | the planner's top `planningTopK` placements played to the next Planning phase over `planningSamples` determinizations (opponents' remaining placements by their reflex bots), scored at Regrouping | `tactician.planning` |
| Build and Research purchases | the reflex heuristics' top `shoppingTopK` purchases, the reflex answer and the pass, played to the order's resolution over `shoppingSamples` determinizations; the winner is bought with a composed payment | `tactician.shopping` |

Every other decision is the reflex layer's. Deterministic given the game seed. `Budget.MEDIUM`
(6 stance samples, 5×4 battle, 3×2 planning, 3×2 shopping) plays a two-player game in a few
seconds in process; `Budget.HARD` raises every count; `Budget.COMMANDER` adds 60 ISMCTS iterations
(about 26 s per game, and 14 wins of 16 against the Medium budget).

## 8. The arena (`ai.sim`)

`Arena.play(config, factories)` builds a game with `GameState.newGame`, then loops: for each seat,
`legalCommands`; if non-empty, `viewFor` → `SeatInput` → the seat's bot → `reduce`. Every accepted
command's events are redacted per seat with `EventRedactor` and fed to that seat's memory. A refused
command is recorded as a rejection (a bot failure) and answered with the first offered command so
the game continues. Outcomes: `FINISHED`, `STALLED` (no seat has a legal command while the game is
not over — an engine gap, with the top frame recorded), `ENGINE_ERROR` (`legalCommands` or `reduce`
threw; the exception site and frame are recorded), `STEP_CAP`. Each `GameRecord` carries winners,
the victory resolution, conquest points, command and round counts, rejections, wall time and the
full decision journal.

`Ladder.run(a, b, games, firstSeed, broodWar, players)` plays consecutive seeds with the two
factories alternating seat one and aggregates wins, stalls, engine errors, rejections and averages.
`RandomBot` is the baseline; `ReflexFactory` builds `ReflexBot`s with the playbook planner and a
fixed or per-game sampled profile; `TacticalFactory` builds `TacticalBot`s. Offline tasks on the
same classpath: `PriorsMain` (order priors), `TechValueMain` (tech value table), `MatrixMain` (the
doctrine × doctrine table, `docs/arena/doctrine-matrix.md`) and `tune.TuneMain` (`Tuner`: coordinate
hill-climbing over `Weights`, tactical challenger vs. incumbent, accepted above 56 %).

**Position tests** (`ai.sim.position`): a `Position` JSON file names a seed, ruleset, frame to
stop at, command cap, seat, bot tier and the expected decision (command kind; for a placement the
order type and planet; provider or play-instance prefix). `PositionSuiteTest` replays every file
listed in `positions/index.txt`; `PositionExporter` turns any journaled arena decision into one.

```
./gradlew :sim:installDist
sim/build/install/sim/bin/sim [games] [a] [b] [--bw] [--players N] [--seed S] [--stalls] [--games] [--journal] [--board]
   a, b ∈ random | reflex | easy | tactical | tactical:<samples>[:<battle>[:<planning>]] | hard | commander
        | reflex:<DOCTRINE>[:<TEMPERAMENT>]
```

`--games` prints one line per game, `--journal` every decision, `--stalls` the stall frames, and
`--board` plays one game printing the text board at every Planning phase.

## 9. The wire codec (`ai.brain.wire`)

`WireCodec` implements the server's JSON contract (server `docs/api-reference.md` §4): records as
objects keyed by component name; a record implementing a sealed interface carries `"@kind"`, a
top-level command `"@type"`; a single-scalar non-sealed record is its bare scalar; enums are names;
`Optional` is the value or `null`; lists and sets are arrays; maps are arrays of `{key, value}`
entries. Decoding is generic (records, sealed unions found by simple name through nested sealed
interfaces, enums, `Optional`, collections, maps) and strict (unknown field, missing field, wrong
scalar type → `WireError`), and reconstructs `PMap`/`PVector`/`PSet` components, so a whole
`PlayerView` round-trips. Envelope helpers cover `/api/view`, `/api/legal-commands`, event frames,
`/api/commands` responses and `422` bodies.

## 10. The seat client (`ai.app`)

`SeatClient` bootstraps (`/api/meta` roster check, `/api/view` for the view and its `seq`, then
`/api/events` with `Last-Event-ID`), and runs: drain queued events into memory → `/api/status`
(stop on `GAME_OVER`) → `/api/legal-commands` → if empty, wait for the next event or the poll
interval; otherwise `/api/view`, `bot.decide`, pace by decision class, `POST /api/commands`. Events
from the stream and from command responses are de-duplicated by `seq`. `422` is journaled, counted
and answered with the first offered command (four in a row abort); `503` retries; `401`/`403` and
`409` abort. The SSE reader reconnects from the last id it saw.

`Main` reads `SC_BASE`, `SC_SEAT`, `SC_TOKEN` or `SCBG_SEAT_TOKENS`, `SC_TIER` (`easy` | `medium`),
`SC_PROFILE` (`random` or `DOCTRINE:TEMPERAMENT`), `SC_SEED`, `SC_PACING` (`off` | `brisk` |
`normal`), `SC_JOURNAL` (JSON-lines file) and `SC_HEALTH_PORT` (`/healthz` reports stream
connection, last event age and rejections; 200 while connected and fresh; `/metrics` on the same
port — §15). Exit code 2 if any command was rejected.

```
./gradlew :brain-app:installDist
SC_BASE=http://localhost:7070 SC_SEAT=player2 SC_TOKEN=... brain-app/build/install/brain-app/bin/brain-app
```

## 11. The journal (`ai.brain.journal`)

One `DecisionRecord` per decision: seat, `seq`, round, cluster, provider, the command, up to 16
scored candidates, the play instance, and wall time. `InMemoryJournal` keeps them (the arena and
tests); `JsonLinesJournal` writes one JSON object per line:
`{"seat","seq","round","cluster","provider","command","candidates":[{"command","score"}],"playInstance"?,"wallNanos"}`.

## 12. Tests

| Where | What |
|---|---|
| `brain` | seat memory through a scripted Planning → Execution sequence; decision RNG determinism; every command kind classified; argmax/softmax choice; routing of real positions and a whole game with no `UNKNOWN`; evaluator monotonicity and bounds; wire codec round-trips of every offered command, views at several positions (battles included) and redacted events; strictness; the wire-manifest gate (§15) |
| `brain-app` | the `/metrics` exposition: counters by cluster and provider, histogram buckets, the stall heuristic, scraped over HTTP |
| `playbook` | play definitions; plays found at the first Planning phase; the expansion's Build ranks first and its Mobilize ranks first once the Build is placed; timing fit |
| `tactician` | determinizer round-trips (redact(sample) = view, same offered commands) at Planning, Execution, Build, Battle, Regrouping and Brood War positions; the tactical bot plays whole games without rejections, commits a stance per order and is deterministic; the aggregation rule |
| `sim` | seeded games with zero rejections in both rulesets and with three players; same seed → same game; reflex beats random (≥ 90 %); every decision journaled with a provider, placements labelled with plays |
| `wire-contract` | server view/event envelopes decode to equal values; commands cross both codecs; every command kind is registered on both sides; two seat clients play a whole game over HTTP/SSE against the real server |

`brain/src/testFixtures` provides `Games.playUntil(seed, broodWar, predicate)`, which drives a real
game with reflex bots to a position (a Planning phase, an open battle, a command count) so tests
work on genuine views.

## 13. Behaviour in numbers

Two-player base game, reflex (default profile) against random, 60 consecutive seeds: 59 wins of 59
finished games, zero rejections, about 10 conquest points on average at the end. Games last
3–5 rounds because a two-player Event deck reaches its second "The End Draws Near" card or Stage III
quickly. A game takes about 0.4 s in process.

Tactical (Medium budget: stance, battle and planning search) against reflex, 60 seeds: 38 wins to
22 (63 %), zero rejections, about five seconds per game in process. The stance search alone breaks
even with reflex; the battle search and the Planning-phase simulation are what lift it.

## 14. Engine gaps the arena meets

Recorded as `STALLED`/`ENGINE_ERROR` outcomes, never as bot failures:

- Base game: a stall at `RegroupingFrame[step=PLAY_EVENT_CARDS]` with nothing pending, in a few
  percent of seeds (architecture Appendix B-2).
- Brood War: every game stalls at the Stage III Leadership choice (`pendingLeadershipChoice
  stage=III`, no `ChooseLeadershipCard` offered) — Stage III cards are a later engine milestone
  (Appendix B-3). Brood War games therefore never finish yet; they still run rejection-free until
  that point.
- `TakeEventCardOption` with an empty Event deck throws `IndexOutOfBoundsException` inside
  `ExecutionDecider.decideTakeEventCardOption` (four-player games reach it).

## 15. Deployment

The one-pod-per-AI-seat topology of the architecture's §7.2, as built across three repositories
(operating notes: [`../deploy/README.md`](../deploy/README.md); the record of what was and was not
validated: [`plans/track-d-deployment.md`](plans/track-d-deployment.md)).

**Images** (`brain-app/Dockerfile`, `strategist-app/Dockerfile`; both built from the parent
directory holding `ai/` and `rulesEngine/`, like `server/Dockerfile`): `ai-brain` runs `ai.app.Main`
on `eclipse-temurin:24-jre` as UID 10001 with `-XX:+UseSerialGC -XX:MaxRAMPercentage=50` (a ~384 Mi
heap under the chart's 768 Mi limit), `SC_HEALTH_PORT=8080`, `SC_JOURNAL=/journal/decisions.jsonl`;
`ai-strategist` runs `ai.strategist.app.Main` on 8090 and is written against Track S's contract
(env `SC_STRATEGIST_PORT`, `SC_STRATEGIST_MODEL`, `SC_STRATEGIST_TOKEN_CAP`, `ANTHROPIC_API_KEY`).
`.github/workflows/images.yml` builds both on every PR and push (GitHub, no push), mirrors the
repository to Gitea, and on the Gitea runner builds with kaniko and pushes
`registry.example.com/sc-boardgame/ai-brain` and `…/ai-strategist` as `<sha8>` (and
`<tag>-<sha8>`, `<tag>` on a tag), the server pipeline's rules and secrets throughout.

**Chart** (`server/charts/sc-game-server` ≥ 0.2.0, values `bots`): `brainImage`,
`strategistImage`, `seats[{player, tier, profile}]`, `llm{existingSecret, apiKeyKey, model,
perGameTokenCap}`, plus defaulted `pacing`, `healthPort`, `strategistPort`, `brainJavaOpts`,
`journal.sizeLimit`, `resources.{brain,strategist}`, `readiness`, `networkPolicy`. Per seat one
`Deployment` `game-<shortId>-bot-<player>` (1 replica, `Recreate`, own selector labels so the game
Service never routes to it): the `brain` container with `SC_BASE=http://game-<shortId>-sc-game-server:7070`,
`SC_SEAT`, `SC_TIER`, `SC_PROFILE` (`random` or `DOCTRINE:TEMPERAMENT`), `SC_SEED` (the game's),
`SC_PACING`, `SCBG_SEAT_TOKENS` from the same `tokens.existingSecret` key the server reads, an
`emptyDir` journal, readiness on `/healthz`; for `hard`/`commander` also `SC_STRATEGIST_URL=http://localhost:8090`
and the `strategist` container with the key from `bots.llm.existingSecret`. Two egress-only
NetworkPolicies: every bot pod to the game pod on 7070 and to DNS; pods with a strategist
additionally to 443 outside the private ranges (per pod — a policy cannot tell containers apart).
A seat not in `game.players`, a seat listed twice, or a needed image left blank fails the render.
`ci/bots-values.yaml` is the fixture mirroring the manager's output; `tests/invalid/bot-bad-tier.yaml`
must be rejected by the schema.

**Manager** (migration V6, append-only): `game_seat.controller` (`HUMAN|AI`), `tier`, `profile`
(text, the brain's own `SC_PROFILE` form); an AI seat is never claimed (a CHECK, and `claim` only
picks human rows). `POST /api/sessions` takes `seats[{controller, tier?, profile?}]`, one per seat;
`buildValues` emits the `bots` block for the AI rows and nothing for a game without them;
claim, invite and reveal answer 409 for a bot's seat; `PublicSeat` carries `controller` and `tier`
(public) and `profile` (owner-only); the create form has per-seat "Who plays" rows (Human/AI, tier,
one of the five implemented doctrines or random, temperament), the browser and the game page label
"AI · Hard". `PUT`/`DELETE /api/sessions/:id/seats/:i/bot` hand a free seat to a bot or back on a
running game: the row changes under the session lock, then `provisioner.reconfigure` merge-patches
`spec` on the Argo CD `Application` (chart version read off the live object); on failure the row is
restored and an `ERROR{stage: reconfigure}` audited. Configuration: `BOT_BRAIN_IMAGE` (the on/off
switch — unset, an AI seat is refused with 503), `BOT_STRATEGIST_IMAGE`, `BOT_LLM_SECRET`,
`BOT_LLM_MODEL`, `BOT_LLM_TOKEN_CAP`.

**Metrics** (`ai.app.Metrics`, `GET /metrics` on the health port, Prometheus text format): a
`Journal` decorator counting every decision — `bot_decisions_total{seat,cluster,provider}`,
`bot_decision_seconds` (histogram, 5 ms … 10 s buckets) — plus, read live from the seat client at
scrape time, `bot_rejections_total` (must stay 0), `bot_stream_connected`,
`bot_last_event_age_seconds`, and `bot_stalled` (1 after five minutes of silence on a connected
stream; a heuristic, since a slow human looks the same from a seat).

**The wire-manifest gate** (`WireManifestGateTest`, `brain`): `brain/src/test/resources/wire-manifest.json`
is the pinned copy of the engine's `docs/data/wire-manifest.json` — every `Command`,
`RedactedEvent` and `Rejection` kind with its field order — that the router, `CommandKinds`, the
policies and the codec were written against. The test regenerates the manifest from the engine on
the classpath (`engine.WireManifest.toJson()`) and fails naming every kind that appeared, vanished
or changed shape; an engine bump is therefore a visible build failure, and accepting the new
contract is a copy of the engine's file over the pinned one after the brain has caught up. CI runs
it as its own step before the full build.
