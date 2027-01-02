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
| `api` | the brain ↔ strategist contract: `SituationReport`, `Plan`, `RoundPlan`, the plan JSON schema and its validator | Jackson only |
| `playbook` | named plays as data, play grounding, the play-driven order planner, the executor of round plans | `brain`, `api` |
| `tactician` | the determinizer, rollouts on the embedded engine, the tactical bot, round-plan drafts and their trial | `brain`, `playbook` |
| `strategist` | the `Strategist` port and adapters (model providers on their SDKs, recorded, null), the context builder with the rules digest, static prefix and knowledge base, the plan cache and scheduler, the strategist client, the AI seat | `brain`, `playbook`, `tactician`, `api`, Anthropic Java SDK |
| `strategist-app` | the strategist container: the §7.5 HTTP API, metrics, `main` | `strategist`, `api` |
| `sim` | the arena, random baseline, ladder, CLI, whole games as text, the offline tasks | `brain`, `playbook`, `tactician`, `strategist` |
| `brain-app` | HTTP/SSE seat client, environment configuration, `/healthz`, `/metrics`, `main`; the brain image's Dockerfile | `brain`, `playbook`, `tactician`, `sim`, `strategist` |
| `wire-contract` | tests only: the brain's codec against the server's, and an end-to-end game against the real server | `brain`, `brain-app`, `server` (included build) |

`settings.gradle.kts` finds `rulesEngine` (and, for `wire-contract`, `server`) as sibling
checkouts by walking up from the repository root, the same way `server` finds the engine.
`.engine-ref` and `.server-ref` name the revisions CI checks out beside the repository. The
toolchain is Java 25, as in the engine.

## 2. The seat model (`ai.brain.seat`)

- **`SeatInput`** — the redacted `PlayerView`, the offered `Command` list, and the sequence
  number of the view (the server's `seq`, or the arena's command count).
- **`SeatMemory`** — what the view does not carry: the seat's own face-down orders for the round
  (type, planet, special flag, placement cycle, play instance), the order it last revealed, and
  the round counter. The redacted view blanks every order, including the viewer's own, and the
  redacted `OrderPlaced` event drops the type for everyone, so a seat must remember its own
  placements from the `PlaceOrder` commands it submitted. `afterCommand`/`afterDecision` and
  `afterEvent` return the next memory; a `PlanningPhaseBegan` event resets the round. Two things
  outlive the round: the belief model's `CardKnowledge` and `OpponentOrderHabits` (§7).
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
| `PlanningPolicy` | delegates `PlaceOrder` to the `OrderPlanner` (§6) and labels the decision with the play instance; the extra order of Preemptive Action or Unexpected Action goes to the planner's best placement that has something to do and workers left for it, else the card is kept |
| `ExecutionPolicy` | which own top-of-stack order to reveal (type known from memory; a token with our own order below it is revealed a little earlier; an attack — a Mobilize onto an enemy-held planet where we have nothing — waits while one of our Builds on an adjacent base planet is still to come, since that Build can add units and a transport to it (ui-browser#89); a gold token the Special Order Pool has no room for is revealed last, since it can only be traded for a card), execute vs. Event-card option (a Build with no workers takes the card); Double Time before a Build or Research that fewer than two free workers are left for, Desperate Measures for a gold order the pool has no room for |
| `BuildPolicy` | units first by strength and targeting coverage into safe areas — a flyer scores up while a flyers-only area (`UNIT-BW-015`) on this planet or on a base planet of ours is still unheld — workers up to what the Resource cards can employ, a transport toward areas worth taking, a building before a module, the building worth the units it newly unlocks (`UNIT-BG-040`: their strength, a flyer while a flyers-only area waits, anti-air when the enemy flies and nothing of ours shoots up; a level that unlocks nothing new is worth its floor), the base where the most units stand; every loop is bounded by the engine or by a target each purchase moves toward |
| `MobilizePolicy` | attack the enemy area the temperament's margin allows (up to the limit + 2), otherwise claim the empty areas a unit earns something by standing in (`Board.standingWorth`: conquest points and strategic areas always, a resource area only where no sole base of ours collects its card anyway, `REGR-BG-080`/`040`) one unit at a time — most valuable first, skipping any none of the movable units may enter — keep a garrison, pass; a unit that alone holds a paying area is charged that worth for leaving and never leaves it for an area worth less; recomputed from the view each call so `movedThisOrder` makes it converge |
| `ResearchPolicy` | always draw the Combat cards; buy the priciest affordable technology with the most copies among those for units we field now (`TechnologyFit`: a technology for units we could only build ranks below, one for units we can neither field nor build — Cloaking Field without an Arbiter, Charon Boosters without a Goliath — below every usable one); special capability: the extra Event card |
| `BattlePolicy` | guard token if offered, then the hero or technology ability worth most in this battle (`StartOfBattleWorth`, one a battle, `BTL-BG-030`); pair where we can target and they cannot; support the weakest skirmish it can help; best matching standard card to the skirmish with the most at stake — unless no card of ours can turn it (`SkirmishOutlook`: our strongest card neither destroys their front line nor survives the weakest card that matches theirs, with support, bonuses and our best reinforcement counted), when the card our army has the least use for goes there instead (provider `reflex.battle.sacrifice`), the deck play between a card none of our units match and one they do, and no reinforcement follows — deck play when the hand is weak, reinforcement only where its icon applies; casualty choices lose the cheapest own unit and take the strongest enemy; retreat where the most retreating units survive (`Board.retreatSurvivors`: the engine's own restriction and unit-limit admission, `BTL-BG-310`), then onto what standing there earns that we do not hold yet (`Board.standingWorth`: a conquest point, a strategic area), then the active planet, our base, our own units |
| `RegroupingPolicy` | Event card by printed-effect worth and resolution fit (units onto base planets, depletion onto opponents); discard composed as the weakest cards down to the hand limit; a Strategy card's offer as the phase opens is always taken |
| `CardOfferPolicy` | what a card in play offers outside battles: Maelstrom against an attack on Dark Archons, Conclave Fleet onto the planet a Mobilize goes to, a hero's place and return where an enemy may come, Gantrithor's revenge on the best target, Kerrigan's technology always, the Warp Gate when the units are worth more elsewhere |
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
  current cycle fits its timing (`EARLY` in cycles 1–2, `LATE` in 3–4). A step that must stay
  below a later one (`OrderSpec.mustStayBelow`: the expansion's Build under its Mobilize) is not
  offered once our own token of that later type already sits on the planet
  (`PlayFinder.wouldCoverLaterStep`, `PLAN-BG-080`): it would land on top and execute first. The
  plan-aware planner reports such a plan step as an `ILLEGAL` deviation (ui-browser#88).

The Planning-phase search (§7a) takes the planner's ranking one placement per (type, planet), the
variant the planner ranked higher: the ordinary and the gold token for the same order are the same
placement as far as a rollout is concerned, whether the gold flag is worth spending is a rules
question the budget below has already answered, and collapsing the pair keeps a near-duplicate out
of the few top-K slots.

`SpecialOrderBudget` (brain) is what both planners know about gold (special) order tokens. Under
the base game the engine gates the placement itself on the R&D modules built, so an offered gold
token is always usable and the flag is a small plus. Under Brood War any number may be *placed* but
one may be *executed* only while the Special Order Pool has room — R&D modules, less the tokens already in the pool and the gold tokens already placed this round
that will claim a slot. A gold token beyond that budget scores as a wasted order: revealing it can
do nothing but draw an Event card. On a planet where a strategic area is already held the gold flag
buys nothing either, because every token executed there is treated as special anyway. Nobody owns
an R&D module in the opening round, so without this budget every gold token placed then is dead.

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
  capacity, and gives Brood War's strategic areas — which print neither — a worth of their own, so
  the bot will move onto one and have its orders there count as special. It also answers the pool's own
  questions: its remaining room, and whether a strategic area is held on a given planet.
  **`BoardText`** renders the board as text (per planet: areas, units by owner, bases, the order
  stack; per player: conquest points, workers, hand size, bases, transports).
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
- **`OpponentOrderHabits`** (kept in `SeatMemory`) — how many orders of each type every player has
  revealed this game (`EXEC-BG-030` makes each reveal public); never reset. The determinizer's
  prior for a player's face-down token is the table's row for the planet context pulled toward
  his own frequencies, `(6 × P(type | context) + revealed(type)) / (6 + revealed(all))`
  (`OrderPriors.weight(context, type, habits, pseudoCount)`): the table alone until he has shown
  anything, his habits weighing as much as the table after six reveals, and a type he has never
  shown keeping the table's share, so a habit is never mistaken for a rule. This is the one thing
  a seat learns about hidden tokens within a game, and only Medium and above read it.
- **`Tempo`** — End-Draws-Near count, the estimated stage of the top Event card, each player's
  conquest points, pace per round and distance to their victory threshold.
- **`Evaluator.score(board, seat)`** — the position score with named terms: conquest points (scaled
  toward the seat's victory threshold), conquest income, workers, resource capacity, territory,
  bases, army, garrison, exposure, development, hand quality, Special Victory progress, the race, and a
  paranoia term subtracting the best opponent's score. *Race* compares the rounds the seat and the
  best opponent need to their thresholds if everybody keeps the conquest areas he controls, so an
  area taken from the leader counts for one side and against the other. *Bases* counts the best base in full and
  any other by the resources its planet pays, so a base among enemies on a poor planet is worth less than one point area;
  workers and resource cards count for the rounds left to earn in, four at the most. *Territory* is what the areas the seat
  controls (`CORE-BG-030`) are worth before any other term sees them: the capacity of every
  resource area whose card it does not hold yet (`REGR-BG-070` deals it once a base stands on the
  planet, and the unit standing there is what lets a Build found one, `BLD-BG-120`) and, under
  Brood War, a strategic area at `Board.STRATEGIC_AREA_VALUE`. Without it a Mobilize landing units
  on an expansion changed nothing in the score at its own order's horizon, so the stance search
  saw only the garrison the units left behind and stayed home (ui-browser#71).
  `Weights.bundled()` loads `ai/brain/eval/weights.json` (written by the tuning loop) and falls
  back to `Weights.DEFAULT`; a weights file from before a term existed gets that term's default.
- **`TechnologyFit`** — how far a technology is from doing anything for the seat: a Technology
  card names the units it is for (the icons a Combat-deck card matches, the unit a play-area
  ability needs on the board — Cloaking Field's supporting Arbiter, Recall's Arbiter, Maelstrom's
  Dark Archon — or the units an unlock consumes), and the seat either fields one now, could build
  one (`UNIT-BG-040`, `BLG-BG-070`, through `Board.canBuildUnitType`), or neither. The Research
  policy scores by it (ui-browser#71's Cloaking Field).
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
| face-down orders | our own from `SeatMemory`; each opponent's drawn from his printed token supply minus what he revealed this round, with a prior by planet context (base: Build-heavy; units only: Mobilize-heavy; adjacent only: Mobilize) blended with his revealed habits this game (`OpponentOrderHabits`, §7); the revealed order (public on the Execution frame, its planet on the Build/Mobilize/Research/Battle frame or from memory) keeps its exact id, and indices follow the engine's `placedCount` semantics |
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
to the end of the battle. A placement the reflex layer made as a sacrifice (`SkirmishOutlook`: no
card of ours turns that skirmish) is not searched: the samples draw the opponent's face-down card
blind from his pool, and the few that hand him a card not matching his unit would let our best card
"win" a skirmish he only loses by misplaying — the re-opened question of `preferredVariants` again.

**`CardPlacementIsmcts`** is a card-placement search: information-set MCTS
whose nodes are the sequence of our own placement commands, with availability-counted UCT over the
actions legal in each determinization, one expansion per iteration, reflex playouts to the order's
resolution, and the most-visited root action chosen.

**`TacticalBot`** plays what a round plan leaves open (§15): a `ReflexBot` whose searched decisions are

| Decision | Method | Provider tag |
|---|---|---|
| Move Units stance (reflex default, `HOLD`, `STAY`, all-in `ATTACK(area)`), committed per order and round — order ids recur every round, so a commitment is keyed by the seat memory's round count too | stance rollouts over `Budget.samples` determinizations to the order's resolution; the decision that chose the stance journals every stance weighed as a candidate (the command its reflex policy would submit now, at the stance's aggregate score) | `tactician.mobilize[<stance>]` |
| the four battle clusters | `BattleSearch` (`battleTopK` × `battleSamples`) | `tactician.battle` |
| card placement at the Commander budget | `CardPlacementIsmcts` (`ismctsIterations`) | `tactician.ismcts` |
| Planning placements | the planner's top `planningTopK` placements — one per (type, planet), the variant the planner ranked higher — played to the next Planning phase over `planningSamples` determinizations (opponents' remaining placements by their reflex bots), scored at Regrouping | `tactician.planning` |
| Build and Research purchases | the reflex heuristics' top `shoppingTopK` purchases, the reflex answer and the pass, played to the order's resolution over `shoppingSamples` determinizations; the winner is bought with a composed payment | `tactician.shopping` |

Every other decision is the reflex layer's. Deterministic given the game seed. `Budget.MEDIUM`
(6 stance samples, 5×4 battle, 3×2 planning, 3×2 shopping) plays a two-player game in a few
seconds in process; `Budget.HARD` raises every count; `Budget.COMMANDER` adds 60 ISMCTS iterations.
The AI seat uses `Budget.MEDIUM`.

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

**The nightly soak** (`.github/workflows/arena-soak.yml`) runs `ArenaMain --strict` over a few
hundred games every night, against the pinned engine (`.engine-ref`) and against `rulesEngine`'s
`main`. `--strict` exits 1 when any game stalled, threw inside the engine, hit the step cap or had
a command refused; win rates never fail it. Seeds start at the run's date (`YYYYMMDD000`), so each
night plays new games and any failure replays from the seed it prints. A failing night opens or
updates one `arena-soak` issue rather than blocking a merge. A build failure against engine `main`
is reported the same way: it means this repository has fallen behind the engine's contract.

**Position tests** (`ai.sim.position`): a `Position` JSON file names a seed, ruleset, frame to
stop at, command cap, seat, bot tier and the expected decision (command kind; for a placement the
order type and planet; provider or play-instance prefix). `PositionSuiteTest` replays every file
listed in `positions/index.txt`; `PositionExporter` turns any journaled arena decision into one.

**The post-mortem** (`ai.sim.postmortem`) is the offline half of learning for the layers that are
code and data rather than a model: it rates journaled decisions in hindsight and turns the result
into evidence a developer acts on (docs/architecture.md §5.9). `Counterfactual.rate` takes one
decision with the *full* state it was made in — the truth no layer could see at play time —
applies every candidate (the bot's own, plus every legal command when the list is short), plays
each out with reflex bots to the end of the round over `samples` playouts, scores the seat with the
evaluator, and reports a `Verdict`: the chosen command's mean score, the best candidate's, the
regret between them, and whether the best command was on the bot's list at all — a *miss* is a
candidate-generator defect, a *misranked* verdict a scorer defect. Deterministic given the game
seed. Two sources feed it: `PostMortem.arena` plays a game with `Arena.DecisionSink` (every
decision with its full state, input, memory and answer, before the command is applied), and
`PostMortem.replay` refolds a real game from the server's durable JSONL journal (header plus one
command per line, decoded by `WireCodec`) and re-attaches the brain's `SC_JOURNAL` lines to the
seat's commands by their journaled text (`JournalReplay`), play instances included, so both paths
give the same verdicts for the same game (tested). `JournalReplay.positionBefore(game, n, engine)`
refolds the first `n` commands alone — state, every seat's memory and the `seq` a seat would have
seen — which is how a bug report's journal becomes a regression test (`BugReportReplayTest`,
`sim/src/test/resources/journals/`). `PostMortem.report` aggregates regret,
misrankings and misses per cluster and per provider and lists the worst decisions with what
would have been better; `PostMortem.positions` writes the worst arena decisions as `Position`
files expecting the better command, for a developer to confirm and add to the suite. Budgets:
`QUICK` (2 playouts, 6 candidates) and `STANDARD` (4 and 8); Setup, single-candidate and
mechanical clusters are never rated.

```
./gradlew :sim:installDist
java -cp 'sim/build/install/sim/lib/*' ai.sim.postmortem.PostMortemMain arena 4 tactical reflex --seed 1000 --out /tmp/pm
java -cp 'sim/build/install/sim/lib/*' ai.sim.postmortem.PostMortemMain replay --server-journal game.jsonl \
     --bot-journal decisions.jsonl --seat player2 --budget standard --out /tmp/pm
```

What the loop needs and does not yet have is the journals surviving the pod: the brain writes
`SC_JOURNAL` inside its container and the server keeps its journal in its own store, so today both
are collected by hand (`oc cp` before the seat is freed; the server journal file, or the
bug-report issue's event log turned back into JSONL). Persisting them from the chart and the
manager is the next step; nothing in the tool changes when it lands.

```
./gradlew :sim:installDist
sim/build/install/sim/bin/sim [games] [a] [b] [--bw] [--players N] [--seed S] [--stalls] [--games] [--journal] [--board]
   a, b ∈ ai | random | reflex | tactical | tactical:<samples>[:<battle>[:<planning>]]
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

`Main` reads `SC_BASE`, `SC_SEAT`, `SC_TOKEN` or `SCBG_SEAT_TOKENS`, `SC_STRATEGIST_URL` (none: plans
written by rule only), `SC_PLAN_WAIT`, `SC_GAME_ID` (§15), `SC_SEED`, `SC_PACING` (`off` | `brisk` |
`normal`), `SC_JOURNAL` (JSON-lines file) and `SC_HEALTH_PORT` (`/healthz` reports stream
connection, last event age, rejections and how the strategist did in the latest round — how often it answered, the longest wait, why it did not (without what was wrong with a plan, because the host reads it), and `absent` once the seat has to do without it; 200 while connected and fresh, and once the game is over; `/metrics` on the same
port — §15). With a health port the brain stays up after the game, so that it can be asked for its
notes (`/notes`, §15). Exit code 2 if any command was rejected.

`Startup.awaitGame` wraps the bootstrap: a seat is filled while its game may still be starting, and
a connection to a Service with no ready endpoint is refused rather than queued, so an `IOException`
there is retried with a back-off doubling from 0.5 s to 5 s for `SC_WAIT_FOR_GAME` seconds (default
600, `0` = one attempt) before the failure is rethrown with what was tried. A refused token or a
seat outside the roster is an `IllegalStateException` and still fails at once — waiting cannot fix
either, and crash-looping on the first kind is what would keep a bot out of the opening of a
game.

```
./gradlew :brain-app:installDist
SC_BASE=http://localhost:7070 SC_SEAT=player2 SC_TOKEN=... brain-app/build/install/brain-app/bin/brain-app
```

## 11. The journal (`ai.brain.journal`)

One `DecisionRecord` per decision: seat, `seq`, round, cluster, provider, the command, up to 16
scored candidates, the play instance, and wall time. `InMemoryJournal` keeps them (the arena and
tests); `JsonLinesJournal` writes one JSON object per line:
`{"seat","seq","round","cluster","provider","command","candidates":[{"command","score"}],"playInstance"?,"wallNanos"}`.

## 12. The strategist contract (`ai.api`)

No engine type crosses the brain ↔ strategist boundary (architecture §7.5): everything arrives
rendered. The module depends on Jackson alone.

- **`SituationReport`** — one situation: `gameId`, `seat`, `seq`, `callKind` (`deep` | `revise` |
  `repair` | `choice`),
  `priority`, `deadlineMs`, `faction`, `broodWar`, `phase` (text), `board` (the `BoardText`
  rendering), `panels` (one line per player, then what we can build and pay for), `hand` (id, name,
  printed text), `eventCardsHeld`, `beliefs` (text), `candidates` (the plans written by rule, with
  their scores), `profile`, `lastPlan`, `budget`, `delta` (how the last round's plan went, or what
  is wrong with this one, or what changed since), `question` (for a `choice`: numbered options and how
  many may be taken), `universe` (planets with id, name, area count and whether we may place
  there; player ids; round and cycle) and `assumptions`. `key()` is `seat#seq#callKind`, the
  idempotency key of `POST /v1/situations`.
- **`RoundPlan`** — `goal`, `orders[{type, planet, purpose, reason, moves, buys}]` in the order they should
  be **executed** (`reason` is what the other players may hear once the order is open), `notes`. A move is `{unit, count, from, fromArea, toArea}`, a purchase
  `{item, count, area, toPlanet}`; an area of −1 leaves it open. Every shape is closed so the same
  JSON schema, `ai/api/plan-schema.json`, is handed to the model for structured output; a test pins
  its properties and enums to the records.
- **`Choice`** — the answer to a `choice`: `why` and `picks`, the numbers of the options in the order
  they are carried out (`ai/api/choice-schema.json`).
- **`Plan`** — the wire envelope: seat, `basedOnSeq`, call kind, `Assumptions` (seq, round,
  doctrine, a hash of the planets — units and bases per area, not order stacks — and our
  face-down orders), the `RoundPlan` or `Choice`, `Usage` (model, input, cache-read, cache-creation and output
  tokens) and the provider request id. `Assumptions.holdFor(now, revealedByUs)` is the rule the
  plan cache applies: same round, doctrine and planets hash, and every order the plan assumed
  face-down is still ours this round.
- **`PlanValidator`** — rejects, with reasons, a plan without orders, one naming an unknown planet
  or area, an order where we may not place (`PLAN-BG-040`), a Mobilize without moves. Whether a plan
  *works* is found out by playing it in the engine (§15).
- **`Json`** — the one Jackson configuration (records, `Optional`, lower-case call kinds and
  priorities, unknown properties refused).

## 13. The strategist library (`ai.strategist`)

**The port and its adapters.** `Strategist.plan(PlanRequest) → CompletableFuture<PlanResponse>`;
`PlanRequest` is the report plus the assembled `Prompt` (static prefix, slow tier, volatile tier);
`PlanResponse` is `Planned(plan)` or `NoPlan(reason, usage)` — never an exception.
`NullStrategist` never plans. `RecordedStrategist` replays `Recording`s keyed by
`(gameId, seat, seq, callKind)` from JSON lines that `RecordingStrategist` writes around any other
adapter. `LlmStrategist` sends the prompt through an injectable `LlmTransport` with the plan
schema for structured output, the model and effort of `ModelPolicy` per call kind
(the provider's default model at medium effort, Claude with adaptive thinking, up to 60 s, for a choice 45 s; the repair
at low effort, 30 s; all on one model so that they read one prompt cache. `SC_MODEL_DEEP` moves all,
`SC_EFFORT_DEEP` all but the repair, `SC_MODEL_<KIND>` and `SC_EFFORT_<KIND>` one, and an unknown
effort fails at start), and
a cache breakpoint on the static prefix. Any stop
reason but `end_turn`, an API or connection error, a malformed plan or a pick that is no option
all become `NoPlan` with the reason; tokens are metered either way. `Provider` lists the services:
`anthropic` (`claude-opus-5-6`, chat `claude-haiku-5-5`, `AnthropicTransport` on `com.anthropic:anthropic-java`), `openai`
(`gpt-6.2-sol`, chat `gpt-6-luna`) and `gemini` (`gemini-4-carbon`, chat `gemini-3.5-flash-lite`), both on `OpenAiTransport`, which speaks the Chat
Completions API through `com.openai:openai-java`; Google offers it at its own address and refuses
OpenAI's cache options, so it is sent none. Each key is read from `<PROVIDER>_API_KEY`, and the
SDKs' default retries cover 429/5xx. `TokenMeter` sums usage per game,
seat and model; `BudgetedStrategist` answers `NoPlan` once a game's cap is spent; a cache read
counts for a twentieth, as it costs.

**Context (`ai.strategist.context`).** `RulesDigest.extract(rulesMarkdown, broodWar)` is a pure
function from the engine's `docs/rules.md` — copied into the module's resources by the build
(`copyRules`, from the sibling checkout) — to the planning sections (`RND`, `PLAN`, `EXEC`, `REGR`,
`WIN`, `RES`, `BLD`, `UNIT`, `MOB`, `RCH`, `CBT`, the draw and outcome rules of `BTL`, `SPO`,
`MOD`, plus `DEF`/`INST`/`LEAD`/`HERO` under Brood War), rule ids kept, blockquoted examples, tips,
notes and implementation remarks stripped, Brood War replacements swapped in per ruleset.
`StaticPrefix.forFaction(catalog, faction, broodWar)` renders, byte-stably and memoized, the
persona preamble, the digest, the faction sheet (order tokens, hand limit, module spaces, starting
forces, the Special Victory or the Aldaris exception, every unit with type, cost, targeting,
support, pieces and the building that unlocks it, buildings, modules, base/worker/transport
costs), the faction's Technology cards with outcome and text and the Combat deck's composition, the
Event card reference (name, stage, copies, one line), the knowledge base, how to plan a round, and
the output rules with the schema — about 13.5 K tokens for the base game, 17 K
under Brood War (`./gradlew :strategist:promptSample` writes a real one to
`strategist/build/prompt-sample.txt`). `KnowledgeBase` is the Markdown under
`strategist/src/main/resources/knowledge/`: `general.md` (orders and the stack, economy, army and
battles, cards, tempo and victory) and one file per faction with a `Persona:` line, every item
tagged with the rule ids it exploits. `ReportBuilder` is the brain-side half: from a `SeatInput`,
`SeatMemory` and profile it renders the report (phase text from the top frame, the board, the
panels, hand texts, readable Event cards, the belief digest — reachable enemy force per held
planet, Event deck size, stage and End-Draws-Near count, conquest pace per player, orders revealed
this round, each opponent's tokens, units and transports — the universe and the assumptions).
`ContextBuilder` is the container-side half: the static prefix for the report's faction, the slow
tier (token budget, the last plan and its notes) and the volatile tier (call and phase, delta,
board, players, hand, Event cards, beliefs, legal options, the plans written by rule).

**Plans (`ai.strategist.plan`).** `PlanCache` versions every plan of a seat and answers the newest
whose assumptions hold; `markUsed(version, seq)` records which decisions consumed it. `Scheduler`
is the single-flight background planner: `submit(report)` is idempotent on the report's key, a
newer situation of the same seat and kind cancels the older call, an urgent report cancels the
seat's background calls, a call whose assumptions a newer situation no longer satisfies is
cancelled, and per (seat, round) budgets bound the calls (`Limits`);
arriving plans are validated against their report and stored; `await(seat, seq, kind, timeout)` is
the long-poll; `Stats` feed the metrics.

**Client (`ai.strategist.client`).** `StrategistClient` (`submit`, `await`, `latest`) with
`HttpStrategistClient` against the container's API and `InProcessStrategistClient` over a
`Scheduler`. Failures read as "no plan"; nothing throws into a decision.

## 14. The strategist container (`ai.strategist.app`)

`StrategistServer` on `com.sun.net.httpserver` (handlers on virtual threads):

| Endpoint | Semantics |
|---|---|
| `POST /v1/situations` | body `SituationReport`; `202 {"status":"accepted"}`, `202 {"status":"known"}` for a key already in flight or answered, `429` when the round budget is spent, `400` for a malformed report |
| `GET /v1/plans/wait?seat=&seq=&callKind=&timeoutMs=` | long-poll: `200` with the `Plan` as soon as it exists, `404` with `{"reason"}` when the call ended without one or at the timeout (capped at 120 s) |
| `GET /v1/plans/latest?seat=` | the newest plan of the seat, `404` if none |
| `POST /v1/chat` | body `TableTalk`; `200` with its `Answer`: what to say in the in-game chat, and a hint for the planner |
| `GET /healthz` | `200 {"ok":true}` |
| `GET /metrics` | Prometheus text: `sc_strategist_situations_total`, `_duplicates_total`, `_rejected_total`, `_cancelled_total`, `_plans_total`, `_no_plan_total`, `_no_plan_reason_total{reason}`, `_latency_ms_total`, `_tokens_total{class}`, `_cost_usd` (list prices per model), `_token_cap` |

`Main` reads `SC_STRATEGIST_MODE` (`anthropic` default | `openai` | `gemini` | `recorded` | `null`), the provider's `<PROVIDER>_API_KEY`,
`SC_MODEL_<KIND>` and `SC_EFFORT_<KIND>`, `SC_MODEL_CHAT`, `SC_TOKEN_CAP`
(default 400 000; 0 = none),
`SC_NOTEBOOK` (a file with the notes this seat plays by), `SC_STRATEGIST_PORT` (8090) and `SC_RECORDING` (read in `recorded` mode, appended to otherwise),
builds the adapter chain (adapter → `BudgetedStrategist` → optional `RecordingStrategist`), a
`ContextBuilder` over the full catalog and a `Scheduler`, and serves.

```
./gradlew :strategist-app:installDist
SC_STRATEGIST_MODE=anthropic ANTHROPIC_API_KEY=... strategist-app/build/install/strategist-app/bin/strategist-app
```

## 15. The AI seat (`ai.strategist.seat.PlanSeat`)

There is one AI. It settles on a `RoundPlan` as soon as a Planning Phase begins, whoever places
first (`Bot.prepare`, called by `SeatClient`), so several AI seats think at the same time and use the
time others take to place:

1. `PlanDrafts` (`ai.tactician.round`) writes plans by rule, one per goal the board offers: found a
   base next door, take an enemy area, hold more of a planet, build up at home or at another base. A plan that
   takes a conquest area comes twice, with the landing first and with it last (`REGR-BG-110`). Past Air Support
   (`MOD-BG-060`, `Board.closedToTransports`) it lands beside the base and walks in with a second Mobilize, or buys
   an Offensive module first in Brood War. Each is tried by `PlanTrial`, three deals for all and five for the best
   eight; the best is what is played when no strategist answers. A deal in which the game ends counts a fixed
   100, or 25 where the Event deck had to play along, so that one lucky deal does not decide.
2. The strategist is asked for a plan and shown up to three drafts that work, with their scores.
3. `PlanTrial.rehearse` plays the answer to the round's end in the engine against opponents who do
   nothing, so whatever goes wrong is the plan's own fault: an order that cannot do what it is for,
   a base or transport that cannot be bought, a base left unguarded within the enemy's reach.
   `PlanValidator` looks first for planets and areas there are not and Defends without an area;
   such a plan is never played.
4. A faulty plan goes back once, as a `repair` call whose `delta` lists exactly those faults. If it
   still does not work, or no answer came within `SC_PLAN_WAIT` seconds (60, everything above
   included), the best draft is played, and the log and `/healthz` say why.

Then it thinks again at every decision that matters, each within `SC_PLAN_WAIT`:

- **Before every further order it places and every order it executes** (`revise`), the strategist
  gets the plan for what is left of the round, what changed on the board since he last looked, the
  order stacks and what would go wrong if the plan were carried on (`Rethink`), and writes the rest
  of the round anew. `PlanExecutor.revised` matches the new plan to the tokens on the board; it is
  rehearsed and repaired like the first, and replaces the old one unless it works less well.
- **Battles, Leadership and Event cards, and the starting position** (`choice`) are put to him as
  numbered options (`Questions`): the pairings, the support, all cards of a battle at once, the retreat.
- **Event cards in play** (`choice`) are put to him whenever one may be used: which extra order Preemptive
  Action or Unexpected Action places, Double Time and Desperate Measures before the revealed order is
  executed, a Strategy card's offer as the Regrouping Phase opens, Subtle Planning with the Leadership
  choice, the battle cards as a battle starts. Double Time is not asked about before a Mobilize, which costs
  no workers. Specialized Strategy chooses from the discard pile and the engine's own pick, because the view
  hides what is left in the deck.
- **Leadership cards and technologies in play** (`choice`): the Warp Gate, where a hero goes and whether
  Torrasque returns, Kerrigan's technology, what Gantrithor takes along, Conclave Fleet, and Maelstrom when a
  Dark Archon stands on the planet.

  His picks are played in turn; choices of payment, casualties and reactions stay with the fast layer.

- **Giving up.** From round 4 on, if an opponent has twice the army or is ahead by half the points that
  win (`LostCause`), he is asked every second round whether the game is lost. If he says so, the seat asks
  its human opponents (`POST /api/clocks/forfeit`), says so in the chat in fixed words and plays on
  until more than half of them agree. With a teammate still in the game it never asks.

**In a game with a turn timer** no wait goes past what the seat's clock and its extensions leave, less a
third of the turn (at most 15 s) for making the moves (`TurnClock`, from the `clocks` the server sends). With
less than 6 s left nothing is asked, and once only that last part is left the moves are no longer paced.

After two calls without an answer only the next round's plan is asked for. Without a strategist
nothing is asked at all.

`PlanExecutor` (`ai.playbook`) carries the plan out: tokens are placed last order first
(`PLAN-BG-080`) and carry the plan order they stand for (`plan:<n>`), orders are revealed in the
plan's sequence as soon as they can do their job, and the moves and purchases are made as written.
What neither the plan nor a choice settles — payments, purchases it does not name — is
`TacticalBot`'s, which is not offered a purchase that would eat what a later order of the plan still
has to pay for. `misses()` is what could not be done; the next round's report opens with it.
`PlanSeat.history()` holds every plan settled on, where it came from, its faults and the wait; every
decision put to the strategist is reported as a `Thought`.

**The notebook.** AI players share lessons across games (`ai.api.Notebook`: notes in sections, general,
per own faction, per opponent). The manager keeps it. A seat gets a copy when it is filled
(`strategist.notebook` in the chart), and the notes of the sections that concern it end its static
prefix, with how to write in it. A note seen in one game only (`waiting`) is shown as a tip to try and
to judge: it is proven once a second game confirms it. Every plan can carry `lessons`: `NoteChange`s (add, confirm,
contradict, merge, remove), written as soon as the game shows something. The seat keeps them in its
`Notes` (`SC_NOTES`), is reminded of them with every call and can take its own back. `GET /notes`
on the health port returns everything written so far, for the manager only: it can give away what the
seat holds. `GET /usage` returns the tokens the seat has used of its cap; whoever stops the pod hands the
number to the next one (`strategist.tokensUsed` in the chart, `SC_TOKENS_USED`). `/review` hands the notes over once the game is over, for managers before 0.19.0. What
becomes of the notes is the manager's to decide.

**The in-game chat.** `TableChat` (brain-app) answers what people write and comments on the seat's own
battles, failed orders, greeting and the result, on its own thread. Opponents write there, so:

- The text goes into a call of its own (`TalkPrompt`), quoted as JSON and introduced as opponents'
  words. That call sees what is open to everybody: the board, the cards in play
  (`CardsInPlay`), the rules and the factions' cards, and the course of the game (`TableStory`). No hand, no face-down orders, no plan. For its own orders it also
  gets the plan's `reason`, once they are revealed.
- The model first decides whom a message concerns; between others, or when it needs no reply, the seat
  stays silent. It sees its own last lines, so as not to repeat them, and may joke only about something that
  just happened or in every fourth answer.
- The planner never sees the text. It gets at most a short `hint` in the chat call's own words, marked
  as an opponent's advice, for this round and the next. A lesson written with such advice at
  hand says so in its `because`.
- A small model writes (`Provider.chatModel()`, or `SC_MODEL_CHAT`; the plan's model where the key has no
  access to it): one call at most every 3 s and 40 per round (one of them unasked), only for messages from
  people, and a quarter of `SC_TOKEN_CAP` in all, which counts towards the cap. When that is used up it
  says so once.
- At most 5 hints per round go on to the planner.

A seat without a strategist does not chat.

`PlanSeatFactory` (sim) builds the seat for the arena (`ai`), with an in-process strategist or none.
`ai.sim.DeskGame <dir> [seed] [opponent] [notebook.json]` plays a game whose strategist is whoever writes the answers
into a directory, with what it wrote for the notebook printed at the end, to judge the prompt and the plans without a provider key.
`SC_PLAN_DESK=<dir>` does the same for a seat of a real game.
`ai.sim.GameStory <seed> [a] [b] [--bg]` writes a whole game down to be read: the board each round,
each plan, and what every order did.

## 16. Tests

| Where | What |
|---|---|
| `brain` | seat memory through a scripted Planning → Execution sequence; revealed-order habits counted per player across rounds and the blended prior (the table for a stranger, the habit after enough reveals, no type ever ruled out); decision RNG determinism; every command kind classified; argmax/softmax choice; routing of real positions and a whole game with no `UNKNOWN`; area worth (a strategic area is worth more than nothing under Brood War, nothing but the printed value under the base game); the Special Order Pool budget (base game, an opening Brood War round, one R&D module spent by one gold token, a held strategic area) and the ordinary token outranking a dead gold one; reveal order sinking an unexecutable gold token; the arrival property — a Mobilize onto an empty planet never passes while it can still land a unit; evaluator monotonicity and bounds, and a unit on an unclaimed resource area counting its capacity as territory; the units a technology is for (Cloaking Field's Arbiter, Summon Archon's High Templar, Shield Battery's anyone) and, at real Research positions, no technology for units the seat can neither field nor build outranking one for units it fields; wire codec round-trips of every offered command, views at several positions (battles included) and redacted events; strictness; the wire-manifest gate (§19) |
| `brain-app` | the `/metrics` exposition: counters by cluster and provider, histogram buckets, the stall heuristic, scraped over HTTP |
| `playbook` | play definitions; plays found at the first Planning phase; the expansion's Build ranks first and its Mobilize ranks first once the Build is placed, as ordinary tokens while the Special Order Pool has no room; timing fit |
| `api` | report and plan round-trips; unknown properties refused; the schema's properties, `required` list and enum vocabularies equal the records; every object closed; the validator's reasons for unknown planets, illegal placements, bad area indices and Mobilizes without moves; the assumptions rule |
| `strategist` | the AI seat over a scripted strategist: a plan that works is played as written, a faulty one goes back once with the reason, one that stays broken or never comes is replaced by the best draft; the provider adapter through a fake transport (plan, per-kind model/effort/timeout, refusal, truncation, provider error, malformed and invalid plans); the SDK request shapes without a network; recorder → replayer by key; the token cap; the rules digest (ids kept, reader aids and Brood War stripped or swapped); a byte-stable prefix per faction and ruleset within 8–24 K tokens; a real mid-game report and prompt within budget; the plan cache; the scheduler with a scripted strategist and a fake clock (single flight, idempotency, supersede, pre-empt, invalidate, round budgets, long-poll, close) |
| `strategist-app` | the app in process with a recorded strategist: post, idempotent re-post, long-poll the plan, latest, the reason on a refusal and at the timeout, health, metrics; bad requests; the adapter chain from the environment |
| `tactician` | round plans: the opening expansion founds its base, a Build before the landing and a move without a transport are reported, the best draft has no fault; in a game lost to a human the conquest area is taken with the last order, and a base with Air Support from beside it or with an Offensive module; determinizer round-trips (redact(sample) = view, same offered commands) at Planning, Execution, Build, Battle, Regrouping and Brood War positions; an opponent's revealed habits shift his sampled tokens while the sample still redacts to the view; the tactical bot plays whole games without rejections, commits a stance per order and round (the same order id is searched afresh after the next `PlanningPhaseBegan`), journals every stance it weighed and is deterministic; one candidate per (type, planet) reaches the Planning search, and a whole Brood War Planning phase played by Medium bots spends a gold token only when the pool has room or no ordinary token is left; the aggregation rule |
| `sim` | reported games replayed from their issue's journal to the decision reported and decided again by the container's bot (ui-browser#71: the Medium bot lands on Pridewater in both rounds, and buys a technology its units can use instead of Cloaking Field; the AI seat founds its second base in the first round of #71 and #88 and uses every order of #89's second); a whole game of the AI in which almost no order does nothing; the post-mortem: arena verdicts deterministic with non-negative regret, the report and position export, and a server journal plus a bot journal rating the same decisions as the arena did; seeded games with zero rejections in both rulesets and with three players; same seed → same game; reflex beats random (≥ 90 %); every decision journaled with a provider, placements labelled with plays |
| `wire-contract` | server view/event envelopes decode to equal values; commands cross both codecs; every command kind is registered on both sides; two seat clients play a whole game over HTTP/SSE against the real server |

`brain/src/testFixtures` provides `Games.playUntil(seed, broodWar, predicate)`, which drives a real
game with reflex bots to a position (a Planning phase, an open battle, a command count) so tests
work on genuine views.

## 17. Behaviour in numbers

Two-player base game, reflex (default profile) against random, 60 consecutive seeds: 59 wins of 59
finished games, zero rejections, about 10 conquest points on average at the end. Games last
3–5 rounds because a two-player Event deck reaches its second "The End Draws Near" card or Stage III
quickly. A game takes about 0.4 s in process.

Tactical (Medium budget: stance, battle and planning search) against reflex, 60 seeds: 38 wins to
22 (63 %), zero rejections, about five seconds per game in process. The stance search alone breaks
even with reflex; the battle search and the Planning-phase simulation are what lift it.

## 18. Engine gaps the arena meets

Recorded as `STALLED`/`ENGINE_ERROR` outcomes, never as bot failures:

- Base game: a stall at `RegroupingFrame[step=PLAY_EVENT_CARDS]` with nothing pending, in a few
  percent of seeds (architecture Appendix B-2).
- Brood War, over 40 two-player reflex seeds (before rulesEngine BW11): 16 stalled at the Stage III
  Leadership choice (`pendingLeadershipChoice stage=III`, no `ChooseLeadershipCard` offered) — the
  Stage III cards were a later engine milestone (Appendix B-3). Against rulesEngine `401b8b1`
  (Stage III cards, Khala Devotee's rotation, the BW Event cards) `sim 40 reflex reflex --bw --seed
  1000` finishes 39 of 40 with zero rejections; the one stall is at a `BattleFrame`. Against `6e614ce` (Subtle
  Planning, Heroic Strategy, Fortified Position, Inspiring Leadership) the same run is unchanged: 39 of
  40, zero rejections, one `BattleFrame` stall. Earlier: 9 stall in Setup at
  `SetupFrame[step=PLACE_STARTING_FORCES]` with nothing pending; 1 stalls at
  `BattleFrame[step=RESOLVE_RETREATS, awaiting=DEFENDER]`. In every case no seat is offered a
  command. The other 14 seeds play to a finish; the stalling ones run rejection-free up to the
  stall.
- Base game, `sim 1 reflex tactical --seed 1017 --journal`, round 7: after `ResolveSkirmish` on
  skirmish 0 of a battle the special Mobilize started, the attacker is offered the same
  `ChooseSkirmishTarget` (`GVF-BG-040`) again after every accepted one, until the step cap. The
  choice is accepted, never refused, and the state it leaves offers it once more.
- `TakeEventCardOption` with an empty Event deck throws `IndexOutOfBoundsException` inside
  `ExecutionDecider.decideTakeEventCardOption` (four-player games reach it).

## 19. Deployment

One AI seat is one Helm release. Operating notes: [`../deploy/README.md`](../deploy/README.md).

**Images** (`brain-app/Dockerfile`, `strategist-app/Dockerfile`; both built from the parent
directory holding `ai/` and `rulesEngine/`, like `server/Dockerfile`): `ai-brain` runs
`ai.app.Main` on `eclipse-temurin:25-jre` as UID 10001 with `-XX:+UseSerialGC
-XX:MaxRAMPercentage=50` (a ~384 Mi heap under the chart's 768 Mi limit), `SC_HEALTH_PORT=8080`,
`SC_JOURNAL=/journal/decisions.jsonl`, `SC_WAIT_FOR_GAME` (`brain.waitForGameSeconds`);
`ai-strategist` runs `ai.strategist.app.Main` on 8090
(`SC_STRATEGIST_PORT`, `SC_STRATEGIST_MODE`, `SC_TOKEN_CAP`, `SC_MODEL_*`, `SC_EFFORT_*`,
`<PROVIDER>_API_KEY`).

**Pipelines.** `.github/workflows/ci.yml` verifies on GitHub — the wire-manifest gate, then
compile and the whole suite against the `.engine-ref`/`.server-ref` checkouts, and the chart's lint
and golden renders. **On a tag**, `.github/workflows/packages.yml` pushes both images and the
`sc-ai-bot` chart to ghcr.io at the tag's version. A tag of this repository is therefore an AI release, and its
version is one number end to end: the chart version the manager offers, and — through the chart's
appVersion — the images that chart deploys.

**Chart** ([`../charts/sc-ai-bot`](../charts/sc-ai-bot), one release per SEAT, named
`game-<shortId>-bot-<player>`): values `seat{gameId, player, seed,
pacing}`, `game.url`, `tokens{existingSecret, seatTokensKey}`, `image{registry, brainRepository,
strategistRepository, tag, …}`, `brain{healthPort, journalPath, resources, javaOpts}`,
`strategist{mode, port, tokenCap, models, effort, llm{existingSecret, apiKeyKey}, resources}`, `service`,
`probes.readiness`, `networkPolicy`. It renders a `Deployment` (1 replica, `Recreate`, its own
`app.kubernetes.io/name: sc-ai-bot` so the game's Service cannot select it), a `ServiceAccount`
with no API token, a metrics `Service` and an egress-only `NetworkPolicy`.

The `brain` container gets `SC_BASE` (the game's in-cluster Service, never its Route),
`SC_SEAT`, `SC_GAME_ID`, `SC_SEED` (the game's), `SC_PACING`, and
`SCBG_SEAT_TOKENS` from the same `tokens.existingSecret` key the game server reads — one packed
blob, one Secret, both consumers. A seat with a provider key (`strategist.llm.existingSecret`)
additionally gets `SC_STRATEGIST_URL=http://localhost:8090` and the `strategist` container. The provider
key is never a value, only the name of a Secret; `values.schema.json` refuses
`strategist.llm.apiKey`, a `probes.liveness` block (`/healthz` goes 503 after 90 s of silence,
which a slow *human* turn also produces) and a pinned `runAsUser`. Egress is the game's own pods
on 7070 and DNS on 53 **and 5353**, plus 443 outside the private ranges for a seat with a
provider key; ingress is untouched so `/metrics` stays scrapeable.

**Manager.** `game_seat` records who plays a seat and what they run: `controller` (`HUMAN|AI`),
`bot_version` (the `sc-ai-bot` chart
version) and, for a seat with a provider key, `bot_model`, `bot_effort` and `bot_token_cap` — never a key, and
no column that could hold one. An AI seat is never claimed — a CHECK,
and `claim` only picks human rows — so claim, invite and reveal answer 409 for one.
A game is created with every seat human and free — who turns up is
not knowable then — and `PUT`/`DELETE /api/sessions/:id/seats/:i/bot` fill or free one afterwards,
on a game that may already be running: one `sc-ai-bot` Application is created or deleted beside the
game server, which is neither re-rendered nor restarted. `GET /api/bot-versions` lists the published chart versions, and
an absent `version` resolves to the newest at create time — "the latest AI, by default", with no
values file to edit. A seat may carry the owner's API key and, with it, the plan call's model,
effort and token budget; without a key it plays the plans written by rule. **The key is the owner's and there is no other**: the
manager writes it into `game-<shortId>-bot-<player>-llm` and it is never stored, echoed or logged.
Configuration is therefore just `BOT_CHART_NAME` and `BOT_CHART_REPO_URL`; a deployment-wide
credential is refused by the manager chart's own schema.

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
