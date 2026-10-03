# Fixing what the bot does — a working guide for behaviour bug reports

> For the developer handed a report of the shape *"in a game against a Medium bot, the AI did X,
> which makes no sense because Y"*. It says where a decision like X is made, how to get the bot to
> make it again on your machine, what a fix may and may not touch, and what has to be true before
> the fix is committed. It assumes nothing beyond this repository and its two siblings. What the
> system *is* stays in [`system.md`](system.md); why it is shaped that way stays in
> [`architecture.md`](architecture.md). This document only tells you how to work it.

---

## 0. The short version

1. **Read the report for the tier and the ruleset first.** Easy is *meant* to be noisy (§2.3);
   Hard has a layer the other tiers do not (§2.2). A "silly" Easy decision is often the design.
2. **Turn the symptom into a decision cluster** with the table in §4.2. That names the class the
   decision came from, and the provider string you will see in the journal.
3. **Find the decision in a journal** (§3) — the pod's `/journal/decisions.jsonl` if it still
   exists, otherwise an arena game that shows the same pattern. The journal line carries every
   candidate the bot weighed and the score it gave each. Nine times out of ten the bug is visible
   right there: the stupid option had the best score, or the sensible option was never a candidate.
4. **Reproduce it in a test before touching code** (§5): a real position from `Games.playUntil`,
   a hand-built one, or an exact fold of the game's command journal.
5. **Fix the scorer, the candidate generator, or the shared board fact** — never legality, never
   the engine's rules, never with ambient randomness (§6).
6. **Prove it three ways** (§7): the unit test from step 4, a whole-game property or position
   test, and a ladder run showing nothing else got worse. Put the numbers in the commit message.
7. **Update `system.md`** where it describes the behaviour you changed, and regenerate the
   doctrine matrix if the playbook, a doctrine or a reflex policy moved (§8).

---

## 1. The game, as the bot sees it

You need about this much of *StarCraft: The Board Game* to read a bug report. Every rule has an
ID in the engine's [`../../rulesEngine/docs/rules.md`](../../rulesEngine/docs/rules.md); cite
those IDs from code and tests, never paraphrase a rule into a comment.

- **A round is Planning → Execution → Regrouping** (`RND-BG-020`). In Planning each player
  places **four order tokens face-down**, one per cycle, on planets where they have a unit or
  base or an adjacent one (`PLAN-BG-010`…`040`). Tokens on the same planet form a **stack**; the
  last placed is on top and **executes first** (`PLAN-BG-080`). Placing on top of an opponent's
  token delays theirs. This stack game is most of the strategy.
- **Three order types**: Build (units, workers, buildings/modules, a base — `BLD-*`), Mobilize
  (move units within a planet and over transports to adjacent planets, which can start a battle —
  `MOB-*`), Research (Combat cards, an Event card, a technology — `RCH-*`). A **special (gold)
  token** adds an effect (`SPO-*`); under Brood War any number may be placed but only one can be
  executed while the Special Order Pool has room (`SPO-BW-025`/`035`) — a distinction that has
  already produced one whole family of bugs (§4.3).
- **Execution** reveals and executes the top token of each stack in turn order (`EXEC-*`). A
  revealed order may instead be forfeited for an Event card (`EXEC-BG-050`).
- **Battles** are a nine-step sequence with decisions from both sides (`BTL-BG-010`): pair
  skirmishes, assign support, place Combat cards face-down, resolve, retreat. Cards and keywords
  rewrite the arithmetic (`KEY-*`, `GVF-*`, `CBT-*`).
- **Regrouping** retrieves workers, pays out resource cards and conquest points, plays Event
  cards, trims hands, checks victory (`REGR-*`, `WIN-*`). Games are short: in two-player games the
  Event deck ends things in three to five rounds (`system.md` §17).
- **Hidden information everywhere**: face-down orders, hands, decks. The bot only ever sees the
  engine's **redacted `PlayerView`** — and that view blanks the viewer's *own* order types too, so
  a seat has to remember what it placed (`SeatMemory`, §2.1).

The engine's shape matters to you because the bot reads it directly:

- **`GameState` is normalized records; `flow.stack()` is the control state.** The top `Frame`
  says what is being resolved: `PlanningFrame`, `ExecutionFrame`, `BuildFrame.step`,
  `MobilizeFrame`, `BattleFrame.step/awaiting`, `RegroupingFrame.step`, and so on
  (`../../rulesEngine/docs/architecture.md` §5). The router (§2.1) classifies from this frame.
- **`Engine.legalCommands(state, player)` is the whole choice space.** The server accepts a
  command only if it is in that list. So *the bot cannot do anything illegal*: if a report says
  the AI "broke a rule", the engine offered the command, and the bug (if it is one) is in
  `rulesEngine`, filed there with the rule ID. What this repository owns is *which* legal command
  gets picked.
- **`Engine.reduce(state, command)` is pure and deterministic**; randomness lives in a seeded
  `Rng` inside the state. That is why a game's command log replays exactly (§5.3).

---

## 2. How a decision is made

### 2.1 The pipeline

Every decision, at every tier, goes through the same spine (`system.md` §1–§4):

```
SeatInput(view, legal commands, seq)  +  SeatMemory
        │
        ▼
DecisionRouter.classify(view, legal) ──▶ Cluster        (one of ~35 named situations)
        │
        ▼
provider chain for that cluster  ──▶  Decision(command, cluster, provider, candidates, playInstance)
```

- **`DecisionRouter`** (`brain/router`) reads the top frame and the *set of offered command kinds*
  and returns a `Cluster` — `PLANNING_PLACE_ORDER`, `MOBILIZE_MOVE_UNITS`, `BUILD_PURCHASES`,
  `BATTLE_CARD_PLACEMENT`, `REGROUPING_PLAY_EVENT_CARD`, … A single offered command is
  `SINGLE_CANDIDATE` (nothing to decide); only confirm/pass/decline kinds is `MECHANICAL`.
- **`ReflexBot`** (`brain/reflex`) maps each cluster to a chain of `Policy` objects and ends
  every chain with `DefaultPolicy`, which prefers confirm > pass > decline > act > undo >
  destroy. A `Policy` gets a `Situation` — context, input, memory, a `Board`, the profile, the
  decision RNG — and returns `Optional<Decision>`. Most policies build a list of `Candidate(command,
  score)` and call `Situation.choose(candidates, temperature, providerName)`.
- **`Choice.pick`** is argmax at temperature 0 (ties broken by `DecisionRng`) and softmax
  otherwise. The profile sets one temperature per family: `tactical`, `strategic`, `cards`.
- **`SeatMemory`** carries what the view does not: our own face-down orders for the round with the
  play instance each serves, what was revealed this round, the round counter, and card knowledge.
  It is updated by `afterDecision`/`afterCommand` (our own submissions) and `afterEvent`
  (redacted events). If a policy seems to have "forgotten" what the bot placed, look here.
- **`Board`** (`brain/board`) is the read-only convenience layer every policy and the evaluator
  use: units by area and owner, bases, transports, adjacency, control, order legality, **area and
  planet worth**, Special Order Pool room. Every rule predicate in it delegates to the engine's own
  `engine.query` classes. A fact that several policies need wrong in the same way is usually a
  `Board` bug (a strategic area worth zero was one — §4.3).
- **`DecisionRng`** is seeded from `(gameSeed, seat, seq)`. Same inputs, same decision. `Math.random`
  and `ThreadLocalRandom` do not exist in this codebase and must not start to.

The reflex policies and what each decides are tabulated in `system.md` §4; the Planning-phase
planners in §6; the tactician's searches in §7a; the Hard seat in §15.

### 2.2 The tiers: which code ran

The tier in the report tells you which classes were in the loop. This is the wiring in
`brain-app`'s `Main.bot` (container) and `sim`'s `ArenaMain.factory` (arena):

| Tier (`SC_TIER`) | Bot | Planning placements | Move Units | Battles | Build / Research | Event cards, discard, reveal, setup, everything else |
|---|---|---|---|---|---|---|
| `easy` | `ReflexBot`, profile `PolicyProfile.EASY` (every temperature 1.0) | `PlaybookOrderPlanner` | `MobilizePolicy` | `BattlePolicy` | `BuildPolicy`, `ResearchPolicy` | reflex policies |
| `medium` (default) | `TacticalBot`, `Budget.MEDIUM` | top-K of the playbook planner, re-ranked by rollout (`tactician.planning`) | stance search, then `MobilizePolicy` under the chosen stance (`tactician.mobilize[…]`) | `BattleSearch` over the reflex ranking's top K (`tactician.battle`) | reflex ranking's top K re-ranked by rollout (`tactician.shopping`) | reflex policies |
| `commander` | `TacticalBot`, `Budget.COMMANDER` | as medium, bigger budget | as medium | as medium, plus ISMCTS for card placement (`tactician.ismcts`) | as medium | reflex policies |
| `hard` | `HardSeat` around a `TacticalBot` (`Budget.HARD`), planner `PlanAwareOrderPlanner` | the strategist's plan and fired contingencies rank first, then the playbook (`…+plan.v<n>`) | as medium | as medium | as medium | reflex policies; strategic clusters may *wait* for a plan first |

Three consequences that decide where you look:

- **At every tier, the reflex policies are the floor.** The tactician searches over candidates
  *the reflex ranking produced*: `BattleSearch` takes the reflex battle heuristics' top `battleTopK`,
  the shopping search the reflex purchase ranking's top `shoppingTopK`, the Planning search the
  planner's top `planningTopK`. If the sensible move never made the reflex shortlist, no amount of
  search will find it. Fixing the reflex scorer often fixes Medium and Hard for free.
- **Search picks *among* the shortlist by rollout + `Evaluator`.** If the shortlist was fine and
  the search still chose badly, the question is what the rollout could see: the horizon
  (`Rollout.Horizon.orderResolved` / `roundEnd`), the sample count, and whether the evaluator can
  even tell the candidates apart. A two-sample rollout cannot read a difference the evaluator does
  not score (the gold-token case in §4.3 was exactly this).
- **Hard adds advice, not a new decision engine.** The plan changes the *ranking* the playbook
  planner produces (directives +1000, plan plays +500, plan orders +200) and is dropped with a
  recorded `Deviation` when infeasible (`ILLEGAL`) or harmful by the reflex score (`DOMINATED`).
  "The Hard bot ignored its plan" is a `PlanAwareOrderPlanner` question; "the plan was bad" is a
  prompt/knowledge-base question (§4.2, last rows).

### 2.3 Profiles: the bot the report saw may not be `DEFAULT`

`PolicyProfile(doctrine, temperament, temperatures)` shapes every layer:

- **`Doctrine`** (`CP_RACE`, `ECONOMY_BOOM`, `SPECIAL_VICTORY_RUSH`, `TURTLE`, `DENIAL`): an
  order-mix prior and a priority list over play names. **`DoctrineSwitching.exit`** may switch it
  at the first placement of a round; the journal provider is then suffixed `{doctrine->NAME}`.
- **`Temperament`** (`AGGRESSIVE`, `BALANCED`, `DEFENSIVE`, `OPPORTUNISTIC`): the attack margin
  (units beyond parity a reflex attack needs: 0/1/2/1), the minimum garrison left in a base area
  (1/1/2/1), the Event-card-option preference, and — in the tactician — whether the lower
  quartile rather than the mean scores a stance.
- **Temperatures**: `DEFAULT` is `(tactical 0.15, strategic 0.3, cards 0.5)`; `EASY` is `1.0`
  everywhere.

**In the cluster, `SC_PROFILE` defaults to `random`**: the profile is sampled by
`PolicyProfile.random(DecisionRng.of(seed, seat, -1))` with `SC_SEED` = the game's seed (the
manager passes the game seed through untouched, so that the choices replay). The manager's
`game_seat.profile` column holds the `SC_PROFILE` text — `random`, or `DOCTRINE:TEMPERAMENT` if the
owner pinned one. So before calling a decision wrong, know the doctrine and temperament it was
made under. A `DEFENSIVE` `TURTLE` refusing a 3-vs-2 attack is behaving; a `BALANCED` `CP_RACE`
doing it is a bug. The arena lets you pin either: `reflex:TURTLE:DEFENSIVE`.

**Easy is noisy on purpose.** At temperature 1.0 the softmax picks a candidate scored 2 points
below the best a good fraction of the time. A report against Easy needs the journal line: if the
right option had the top score and the bot sampled another, that is the tier working. Only fix
Easy if the *scores* were wrong.

---

## 3. What a report gives you, and where the rest is

### 3.1 The server's bug-report issue

When a player files a report from the UI, the server assembles a GitHub issue
(`server/docs/api-reference.md` §7). It carries, in this order: a table of **server-authoritative
facts** (game id, round/phase, seats, ruleset, **RNG seed**, journal watermark, engine and server
build), the reporter's text, the client's redacted event log, the **full unredacted `GameState` as
JSON**, and **the full command journal**: every committed command in `seq` order, each followed by
the raw events it produced, each event stamped with its `seq`. Commands are rendered by the server's
`CommandCodec`, which is the same JSON the brain's `WireCodec.decodeCommand` reads — the
`wire-contract` tests prove the two codecs agree. Seed + seats + ruleset + that command list replays
the game exactly (§5.3).

What the issue does **not** carry, and where to get it:

| Missing | Where it is | Notes |
|---|---|---|
| Which seat was a bot, its tier, profile text, AI version | the manager's `game_seat` row: `controller`, `tier`, `profile`, `bot_version`; for `hard` also `bot_model`, `bot_effort`, `bot_token_cap` | `bot_version` is the `sc-ai-bot` chart version = the `ai` tag the pod ran. Check out that tag before reading code; behaviour on `main` may differ. |
| The bot's own decision journal | `/journal/decisions.jsonl` in the `brain` container: `oc -n sc-games cp game-<shortId>-bot-<player>-sc-ai-bot:/journal/decisions.jsonl …` (container `-c brain`) | **Dies with the pod.** A freed seat or a finished game loses it. Get it first. |
| The bot's log | `oc -n sc-games logs deploy/game-<shortId>-bot-<player>-sc-ai-bot -c brain` | One `ai-brain: seat … tier=…` line at start, every `REJECTED …` (always a bug: the bot submitted a command the engine refused), the outcome at the end. Not one line per decision — the journal is that. |
| A Hard seat's plans and prompts | the `strategist` container's log and metrics; a `SC_RECORDING` file only if recording was on | Without a recording, LLM answers are **not** reproducible. The Hard seat's behaviour *given* a plan is (§5.3). |
| The profile actually sampled | recompute: `PolicyProfile.random(DecisionRng.of(gameSeed, seat, -1))` | Only if `profile` was `random`. If the doctrine switched mid-game, the journal provider string says so. |

### 3.2 The journal line

One JSON object per decision (`system.md` §11):

```json
{"seat":"player2","seq":231,"round":2,"cluster":"MOBILIZE_MOVE_UNITS",
 "provider":"tactician.mobilize[ATTACK(1)]",
 "command":"MoveUnit[player=PlayerId[leader=player2], unit=UnitId[...], destAreaIndex=1, ...]",
 "candidates":[{"command":"MoveUnit[...]","score":3.5},{"command":"MoveUnit[...]","score":2.0}],
 "playInstance":"ASSAULT(Tarsonis)","wallNanos":412000000}
```

Read it in this order: **cluster** (was it even routed where you think? `UNKNOWN` means the router
recognised nothing and `reflex.default` answered — a drift bug, see §4.2), **provider** (which
layer answered), **candidates** (what it weighed and how; up to 16 are kept, best first is *not*
guaranteed — they are in generation order), then **command**. The candidates are the diagnosis:

- the bad command has the best score → **the scorer is wrong** (a term rewards the wrong thing,
  a penalty is missing, a board fact is wrong);
- the good command is absent → **the candidate generator is wrong** (a filter, a loop that stops
  early, a shortlist too small, a `Board` predicate that says "cannot");
- the good command has the best score but was not chosen → **temperature** (check the tier) or a
  **search override** (provider `tactician.*`: the rollout disagreed with the reflex ranking —
  then it is the evaluator/horizon question of §2.2);
- provider `reflex.default` in a cluster that has a real policy → **that policy returned empty**
  for a situation it should handle.

Provider strings you will meet:

| Provider | Emitted by |
|---|---|
| `reflex.single` | `ReflexBot` when only one command was offered |
| `reflex.setup`, `reflex.execution`, `reflex.build`, `reflex.mobilize`, `reflex.research`, `reflex.battle`, `reflex.regrouping`, `reflex.default` | the policy of that name (`brain/reflex/policies`) |
| `reflex.orderPlanner` | `HeuristicOrderPlanner` (no playbook; the driving bots in `Games.playUntil` use it) |
| `playbook.orderPlanner` | `PlaybookOrderPlanner` — the planner every real tier uses |
| `playbook.planAware` | `PlanAwareOrderPlanner` (Hard) |
| `tactician.mobilize[<stance>]`, `tactician.battle`, `tactician.planning`, `tactician.shopping`, `tactician.ismcts` | `TacticalBot` and its searches |
| suffix `+plan.v<n>` | `HardSeat`: a strategist plan version was in force |
| suffix `{doctrine->NAME}` | `ReflexBot.maybeSwitchDoctrine` fired on this decision |

---

## 4. Triage: from symptom to file

### 4.1 First, rule out what is not a behaviour bug

| The report says | It is actually | Go to |
|---|---|---|
| "the AI did something the rules forbid" | the engine offered it (`legalCommands`) or the server would have refused it | `rulesEngine`, with the rule ID; not this repo |
| "the AI stopped playing", "the game hangs on the AI's turn" | an engine stall (no seat has a legal command — `system.md` §18 lists the known frames), a dead seat client, or a slow human that looks the same from a seat | `manager/docs/runbook.md` "An AI seat is not playing"; `system.md` §18; `bot_stalled` metric |
| the log shows `REJECTED` | a genuine bot bug, but of legality not judgement: the bot built a command the engine refused (a composed payment, a composed discard, a stale view) | `PaymentPlanner`, `RegroupingPolicy.discard`, `SeatClient` — the rejection text names the rule |
| "the AI is too weak/strong overall" | a tuning question, not a bug | §8's ladder and matrix; not a single-report fix |
| Easy did something random-looking | the tier's temperature (§2.3) | check the journal scores before changing anything |

### 4.2 Symptom → cluster → code

The cluster is what `DecisionRouter` will report in the journal; the classes are where the
decision is made at the reflex level, then what a higher tier adds.

| The bot… | Cluster | Reflex code (always involved) | What Medium/Commander add | What Hard adds |
|---|---|---|---|---|
| places an order on a pointless planet; never expands; stacks Build above its own Mobilize; keeps placing Research; spends a gold token that can do nothing | `PLANNING_PLACE_ORDER` | `PlaybookOrderPlanner` (ranking), `PlayFinder` (which plays are feasible, their worth), `Playbook` (the plays' order patterns and timing), `Doctrine` (priorities, order mix), `SpecialOrderBudget` (gold tokens), `Board.mayPlaceOrder`/`areaValue`/`planetValue` | `TacticalBot.planPlacement`: top `planningTopK` re-ranked by rollout to round end; `preferredVariants` collapses gold/ordinary pairs | `PlanAwareOrderPlanner` boosts plan plays/orders; deviations |
| places a Defend order oddly (Brood War) | `PLANNING_DEFEND_ORDER` | `PlanningPolicy` (declines by default) | — | may wait for a plan |
| rotates the wrong order stack with Khala Devotee, or never rotates (Brood War) | `PLANNING_CLOSE_CHOICE` | `PlanningPolicy.rotation` (rotates only where our bottom token would jump an opponent's top one) | — | — |
| reveals the wrong order first; forfeits an order for an Event card it should have executed (or the reverse) | `EXECUTION_REVEAL`, `EXECUTION_EXECUTE_OR_EVENT` | `ExecutionPolicy` (`revealValue`, the Event-card preference from `Temperament`) | — | — |
| buys workers instead of units, or nothing; puts units in a bad area; builds a module before a building; raises the wrong building; never fields a flyer; founds the base in the wrong area; pays with the wrong cards | `BUILD_PURCHASES` | `BuildPolicy` (`units`, `upgrades`, `buildingValue` — a level is worth the units it newly unlocks — `base`, `areaSafety`, Make Do With Little's free worker/transport via `transportScore`), `PaymentPlanner` | `TacticalBot.shop`: top `shoppingTopK` + pass, rollout to the order's end | — |
| moves nothing on an expansion; scatters units; attacks into a loss; refuses an obvious attack; strips its base; moves the wrong unit; shuffles a unit onto an area that earns nothing | `MOBILIZE_MOVE_UNITS`, `DEFEND_MOVE_UNITS` (also Fortified Position's Defend order in Regrouping) | `MobilizePolicy` (attack → claim → reinforce → pass; `Temperament.attackMargin`/`minGarrison`; `Board.areaValue` for targets, `Board.standingWorth` for what a claim or a vacated area is worth) | `TacticalBot.choose`: stance rollouts (`DEFAULT`, `HOLD`, `STAY`, `ATTACK(area)`), committed per order | — |
| researches the wrong technology; skips the Combat cards | `RESEARCH` | `ResearchPolicy`, `TechnologyFit` (which units a technology is for, and whether we field or could build them), `TechValues` (`tech-values.json`), the profile's `techPath` | shopping search as for Build | may wait for a plan |
| pairs skirmishes badly; supports the wrong one; plays the wrong card, or from the deck; picks casualties badly; retreats to the wrong area or not at all | `BATTLE_ARRANGEMENT`, `BATTLE_SUPPORT`, `BATTLE_CARD_PLACEMENT`, `BATTLE_RESOLVE`, `BATTLE_PENDING_CHOICE`, `BATTLE_RETREAT`, `BATTLE_START_ABILITIES` | `BattlePolicy` (one private method per cluster; `standardValue` scores cards, `SkirmishOutlook` decides when a skirmish is past turning and `armyWorth` which card to spend there) | `BattleSearch` over the reflex ranking's top `battleTopK`, played to the end of the battle; ISMCTS for cards at Commander | — |
| plays a poor Event card, or resolves it against the wrong planet/player; discards its best cards | `REGROUPING_PLAY_EVENT_CARD`, `DISCARD_TO_HAND_LIMIT` | `RegroupingPolicy` (`eventCards` worth table by `EventCardEffect`, `resolutionValue` — incl. Fortified Position's Defend area and Inspiring Leadership's Stage II card — `discard`) | — | may wait for a plan |
| chooses a bad faction/Leadership card; places its planet or base badly; a bad z-axis route; starting forces in the wrong areas | `SETUP_*`, `REGROUPING_LEADERSHIP` | `SetupPolicy` (never spends Subtle Planning: it always chooses its card in the first roster), `OpeningBook` (`opening-book.json`) | — | — |
| resolves a Stage III Leadership card badly: Tactical Mastery's tokens, Scorched Earth Policy's units, Psi-Disruptor's planet or retreat, Return To Aiur, Ultimate Sacrifice (Brood War) | `REGROUPING_LEADERSHIP_EFFECT` | `RegroupingPolicy.leadershipEffect` (`conquestTokenValue`, `retreatValue`, `sacrificeValue`) | — | — |
| answers `reflex.default` in a cluster listed above, or the cluster is `UNKNOWN` | any | `DecisionRouter.byFrame` (a frame/kind combination it does not recognise), or the policy returned empty | — | — |
| (Hard) ignores a sensible plan; follows a plan into an obviously bad placement | `PLANNING_PLACE_ORDER` | — | — | `PlanAwareOrderPlanner` (boosts, `DOMINATED`/`ILLEGAL` deviations), `HardSeat` (which plan version was current: `Assumptions.holdFor`), `PlanCache` |
| (Hard) waits too long / never waits; re-plans on nothing | strategic clusters | — | — | `SurpriseScore` detectors and weights, `WaitMode` thresholds, `ThinkingClock` |
| (Hard) the plan itself is bad | — | — | — | the prompt: `StaticPrefix`, `KnowledgeBase` (`strategist/src/main/resources/knowledge/*.md`), `ReportBuilder`/`ContextBuilder` (what the model was told), `PlanValidator` (what it may say) |
| plays the same as last game / is readable | any | temperatures, `DecisionRng` seeding | — | — |

The evaluator (`Evaluator`, `Weights`, `weights.json` if present, else `Weights.DEFAULT`) is behind
every `tactician.*` decision and behind nothing at Easy. Its terms are named in the `Score` it
returns — print `Evaluator.score(board, seat).terms()` for the two positions a rollout is choosing
between and see which term moved.

### 4.3 The shapes bugs have taken so far

One report — *"the AI keeps trying to expand and never moves a unit"* (ui-browser#69, Brood War,
Medium) — turned out to be **five** defects across four layers, each fixed in its own commit with
its own measurement. Expect that: a visible symptom is the last link of a chain. In `git log`:

1. **A scorer rewarded something unconditionally.** Both order planners gave the gold flag a
   flat bonus, but under Brood War a gold token the pool has no room for cannot execute
   (`SPO-BW-035`). Fix: `SpecialOrderBudget`, one place that knows what a gold token is worth
   *at placement time*, consulted by both planners.
2. **A dependent policy did not know the same fact.** `ExecutionPolicy` then had to reveal the
   dead token last, since it can only be forfeited (`EXEC-BG-050`).
3. **A loop fixated on the single best target and gave up.** `MobilizePolicy` aimed at the one
   highest-value empty area and passed if nothing could enter it (Moria's only conquest area
   takes flyers only). Fix: walk the empty areas in descending value, take the first reachable.
4. **A shared board fact was zero for something the rules make valuable.** `Board.areaValue`
   scored Brood War's strategic areas 0 because they print neither points nor resources, so no
   unit ever moved onto one — and they are the only way to open the pool without an R&D module.
5. **A search re-opened a question the planner had already answered.** The Medium planning
   search put both the gold and the ordinary variant of the same placement in its top-K, and a
   two-sample rollout cannot tell them apart (a forfeited order still draws an Event card the
   evaluator likes). Fix: `TacticalBot.preferredVariants`, one candidate per (type, planet).

Other shapes worth checking against your report before you read code:

- **Memory, not judgement**: the view blanks our own orders; if a policy acts as though it does
  not know what it placed, `SeatMemory` is not being fed (`afterDecision` in the arena/client,
  `afterEvent` for `PlanningPhaseBegan`).
- **The engine's loop, not ours**: Build and Move Units are multi-command sub-steps recomputed
  from the view on every call. A policy that "did it twice" or "stopped halfway" usually has a
  target that does not shrink as commands are accepted (the `movedThisOrder` idea in
  `MobilizePolicy` is the pattern to copy).
- **Composed commands**: payments (`PaymentPlanner`) and discards are the only commands the bot
  *constructs* rather than picks from the offered list. A `REJECTED` line points here.
- **Priors and data files**: `order-priors.json`, `tech-values.json`, `opening-book.json`,
  `weights.json` are learned or measured offline (`PriorsMain`, `TechValueMain`, `TuneMain`). A
  wrong number in one of them is a bug you fix by re-running the producer, not by editing JSON.

---

## 5. Reproduce it before you change it

Everything in this repository is deterministic given `(gameSeed, seat, seq)` and the inputs, so
every decision can be made again. There are three ways, in increasing fidelity and cost. Use the
cheapest one that shows the symptom; you will keep it as the regression test.

### 5.1 An arena position (`Games.playUntil`) — the usual choice

`brain/src/testFixtures/…/Games.java` drives a real two-player game with reflex bots until a
predicate on the *full* state holds, and hands back the state plus each seat's `SeatMemory` as the
bots accumulated it. From that you get a genuine redacted view and legal list:

```java
Games.Position pos = Games.playUntil(11, /*broodWar*/ true,
        s -> Games.topIs(s, Frame.MobilizeFrame.class));          // stop at the first Mobilize
PlayerId seat = pos.whoMayAct();
SeatInput in = pos.inputFor(seat);                                   // viewFor + legalCommands + seq
Bot bot = new TacticalBot(seat, Games.CATALOG, PolicyProfile.DEFAULT, 11, TacticalBot.Budget.MEDIUM);
Decision d = bot.decide(in, pos.memories().get(seat));
d.candidates().forEach(c -> System.out.println(c.score() + "  " + c.command()));
```

Two things to know about the fixture: the *driving* bots are `ReflexBot`s with `PolicyProfile.DEFAULT`
and the `HeuristicOrderPlanner` (no playbook), so the positions it reaches are not the arena
CLI's games for the same seed; and any stop predicate can be written against `GameState`, so
"a Mobilize onto a planet where I hold nothing" or "a battle where the defender has a base" are
one lambda each. The overload with a `DecisionObserver` shows you every decision *as it is made*,
with the state, input, memory and decision — that is how `MobilizeLandsOnAnExpansionTest` asserts a
property over whole games rather than one position.

To find a seed that exhibits the report, loop seeds in a scratch test with the observer and print
the journal-style line for the cluster you care about; five to twenty seeds is usually enough.
For a Brood War game expect some seeds to end in an engine stall (`IllegalStateException`
"stalled at …"); catch it as the existing tests do — everything before the stall still counts.

### 5.2 A hand-built situation — when the position needs a fact the fixture will not produce

Take a `Games.Position`, edit the `GameState` record (they are plain records; `withResearchAndDevelopment`
in `ExecutionPolicyRevealTest` gives one player an R&D module in ten lines), rebuild the
`SeatInput` and a `Situation`, and call the *policy* directly:

```java
Situation s = new Situation(DecisionRouter.classify(in.view(), in.legal()), in, memory,
        new Board(in.view(), Games.CATALOG), PolicyProfile.DEFAULT, DecisionRng.of(1, seat, in.seq()));
Decision d = new ExecutionPolicy().decide(s).orElseThrow();
```

This isolates one scorer and lets you assert on candidate *scores*, not just the chosen command —
the right level for "the gold token must sink below the ordinary one".

### 5.3 An exact replay of the reported game — when the position is the point

The issue's seed, seats, ruleset and command journal replay the game exactly.
`ai.sim.postmortem.JournalReplay` does it: `loadServerJournal` reads the server's JSONL journal
form (a header line with `players`, `ruleset` and `seed`, then one `{"command":…}` per line — the
issue's `command:` lines, copied out in order, are that file; `sim/src/test/resources/journals/`
holds the ones already turned into tests), and `positionBefore(game, n, engine)` refolds the first
`n` commands into the full state, every seat's memory and the `seq` a seat would have seen:

```java
JournalReplay.Game game = JournalReplay.loadServerJournal(path);
JournalReplay.Position pos = JournalReplay.positionBefore(game, indexOfTheReportedCommand, engine);
SeatInput in = pos.inputFor(botSeat, engine);
Decision d = bot.decide(in, pos.memories().get(botSeat));         // the bot the container built, see below
```

`BugReportReplayTest` in `sim` is the pattern to copy: one method per report, folding to the
decision the report was about and asserting what the bot answers now. By hand, the pieces are the
engine's `reduce`, the brain's `WireCodec`, and `SeatMemory`:

```java
Engine engine = Games.ENGINE;
GameState state = GameState.newGame(TreePVector.from(seats), new Ruleset(broodWar, HashTreePSet.empty()), seed);
Map<PlayerId, SeatMemory> memories = …;                       // SeatMemory.fresh(p) for every seat
for (JsonNode json : commandsFromTheIssue) {                   // the "command:" lines, in seq order
    Command cmd = WireCodec.decodeCommand(json);
    PlayerId who = new PlayerId(json.get("player").asText());   // every command carries its player; a PlayerId is a bare scalar on the wire
    if (state is the position you want) break;
    var red = (ReduceResult.Reduced) engine.reduce(state, cmd);
    memories.compute(who, (p, m) -> m.afterCommand(cmd));
    for (Event e : red.events())
        for (PlayerId p : seats) memories.compute(p, (q, m) -> m.afterEvent(EventRedactor.redact(e, q)));
    state = red.state();
}
SeatInput in = new SeatInput(engine.viewFor(state, botSeat), engine.legalCommands(state, botSeat), seqTheBotSaw);
```

Then build the bot the container built — `Main.bot` in `brain-app` is the reference: tier →
`ReflexBot`/`TacticalBot`/`HardSeat`, profile from `SC_PROFILE` or
`PolicyProfile.random(DecisionRng.of(gameSeed, seat, -1))`, `gameSeed` = `SC_SEED` — and call
`decide`. Fidelity caveats, in decreasing order of how often they bite:

- **`seq`** seeds the decision RNG. The container used the server's view `seq` (the journal
  watermark when it fetched the view). If you cannot recover it, scores reproduce and tie-breaks
  may not.
- **Bots carry state across decisions**: `TacticalBot` commits a stance per Mobilize order,
  `ReflexBot` switches doctrine at most once per round, `HardSeat` keeps a plan cache and a
  snapshot for surprise detection. A fresh bot at a mid-game position may decide differently from
  one that played the whole game. If it matters, fold the *whole* journal through the bot too:
  call `decide` for the bot's seat at every position where it was to act (its own commands are in
  the journal) and discard the answer.
- **`afterDecision` vs `afterCommand`**: the client feeds memory with the decision, which carries
  the play instance; a replay from commands loses the instance, so `PlaybookOrderPlanner`'s
  "continue plays in progress" ranks slightly differently for the second to fourth placement of a
  round. Reconstruct instances from the pod journal's `playInstance` field if you have it.
- **Hard seats**: without a `SC_RECORDING` there is no plan to replay; test the seat over a
  `ScriptedStrategist`/scripted `Strategist` as `HardSeatTest` does, or with `NullStrategist`.

Keep the journal and the test: a report replayed once is a regression test for the next change to
the same cluster.

### 5.4 Watching games from the command line

```
./gradlew :sim:installDist
sim/build/install/sim/bin/sim 20 tactical reflex --bw --seed 1000 --games      # one line per game
sim/build/install/sim/bin/sim 1 tactical reflex --seed 1007 --journal          # every decision
sim/build/install/sim/bin/sim 1 reflex:TURTLE:DEFENSIVE reflex --seed 1007 --board   # the board each round
```

Bot specs: `random | reflex | easy | tactical | tactical:<samples>[:<battle>[:<planning>]] | hard |
hard-seat | commander | reflex:<DOCTRINE>[:<TEMPERAMENT>]`. `hard` here is a *tactical bot at the
Hard budget*; `hard-seat` is the real `HardSeat` over a null strategist. Note that `reflex` and
`tactical` pin `PolicyProfile.DEFAULT` (`CP_RACE`, `BALANCED`) — use the `reflex:…` form or
`ReflexFactory.randomProfile()` in code to see other profiles. `--stalls` prints the engine
frames games stalled at; `REJECTED` lines are printed always.

---

## 6. What a fix may touch

The engine's non-negotiables carry over (`docs/implementation-plan.md` §3), and a few of our own:

1. **Pick from the offered list.** A policy chooses among `input.legal()`; the only constructed
   commands are composed payments and discards, and each is checked with the engine's own
   legality query before it is returned. Never "improve" on the engine's rules inside the bot.
2. **Deterministic.** Randomness only through the `DecisionRng` in the `Situation`. No wall
   clock in a decision (the Hard seat's waits are the one exception, and they only change *how
   long*, never *what*).
3. **Redacted view only.** A policy reads `Board`/`PlayerView`/`SeatMemory`. It never receives
   full state; the determinizer *samples* hidden fields for rollouts and is the only code that
   builds a `GameState` the viewer could not see. A test may inspect full state to *set up* a
   position; the code under test may not.
4. **Rules come from the engine.** A predicate that is a rule (control, adjacency, legality of
   placement, payment classification, victory) delegates to `engine.query.*` through `Board`.
   Where a policy *exploits* a rule, pass the `RuleId` constant (`RuleId.SPO_BW_035`) in the code
   and name it in the test's javadoc; the engine's coverage tooling greps for these.
5. **Profiles change wants, never legality.** A doctrine or temperament may reorder candidates
   and change thresholds; it must never make a command appear or disappear.
6. **Loops must converge.** Multi-command steps (Build sub-steps, Move Units) are re-decided from
   the view each call. Every candidate must move a target the engine or the policy tracks; a
   policy that would pick the same move forever after the engine accepted it is a stall.
7. **Keep provider names and candidates honest.** A new decision path gets a provider string
   (`NAME` constant) and records its candidates with scores. The journal is how the next report
   is diagnosed; a decision that journals `reflex.default` with one zero-scored candidate is
   invisible.
8. **Both planners, or a shared home.** Anything about the worth of a placement lives where both
   `HeuristicOrderPlanner` and `PlaybookOrderPlanner` (and through it `PlanAwareOrderPlanner`)
   read it — `SpecialOrderBudget` and `Board` are the precedents — not in one planner.
9. **Do not bump the engine pin for a behaviour fix.** `.engine-ref` is the engine revision the
   bot is built against; changing it changes the wire manifest (`WireManifestGateTest` fails until
   `brain/src/test/resources/wire-manifest.json` is updated *after* the brain has caught up). If
   the fix genuinely needs an engine change, that is an engine PR first, then a pin bump as its own
   commit.
10. **Minimal.** Fix the scorer/generator/fact the report exposed. A redesign of a policy is a
    milestone, not a bug fix, and needs the ladder evidence of §8 before anyone believes it.

A note on **`-Xlint:all -Werror`**: the build treats every compiler warning as an error. A
`switch` over a sealed type must stay exhaustive; an unchecked cast will not compile.

---

## 7. Prove it

The repository's test layers, and which one each fix needs (`docs/implementation-plan.md` §3):

| Layer | What it proves | When you write one |
|---|---|---|
| **Policy unit test on a real position** (§5.1/§5.2; `brain`, `playbook`, `tactician` tests) | the scorer or generator now does the right thing at *that* position, with assertions on candidate scores | always — this is the reproduction from §5, kept |
| **Whole-game property** with `Games.playUntil`'s observer (`MobilizeLandsOnAnExpansionTest`) | the property holds across seeds, and the test asserts it saw the situation at least once (a property test that never met its precondition proves nothing — assert the counter) | when the bug is a *class* of situations, not one position |
| **Position test** (`sim/src/test/resources/positions/*.json`, listed in `index.txt`; `PositionSuiteTest`) | a named game position yields an expected command kind / order type / planet / provider prefix / play-instance prefix | when the expectation is "at this position the bot does X" and needs no code — `PositionExporter` writes one from any journaled arena decision; `bot` is `reflex` (default) or `tactical` (a small budget) |
| **Arena regression** (`sim` `ArenaTest`: no rejections in either ruleset and with three players, same seed → same game, reflex beats random ≥ 90 %, every decision journaled) | the fix broke nothing structural | run always; they are in `./gradlew build` |
| **Determinism** (`sameSeedSameGame`, `TacticalBotTest`) | the fix introduced no ambient randomness | run always |
| **Wire/contract** (`WireManifestGateTest`, `wire-contract`) | the engine contract is unchanged | only if you touched `.engine-ref` or the codec |

Then measure. Behaviour fixes are accepted on numbers, not on a green suite — a fix that makes
the shortlist better and the ladder worse is not a fix. The precedents in `git log` show the form:

```
                        orders  gold  gold reveals  executable  forfeited
  before any fix           144    73            73     8 (11%)         67
  with this change         232    12            12    11 (92%)          3
```

- **Count the symptom** before and after over the same seeds (the `DecisionObserver` or the
  arena's `DecisionListener`, twenty to sixty games): "Mobilize orders that moved nothing", "gold
  tokens forfeited", "battles entered outnumbered".
- **Run the ladder** for the tier the report named against the previous behaviour or against
  `reflex`: `sim 60 tactical reflex --seed 1000` (and `--bw` if the report was Brood War). The
  reference numbers are in `system.md` §17 and `docs/plans/track-t-tactics.md`; a two-player
  Medium-vs-reflex ladder sits around 63 % over 60 seeds. A drop of a few points over 60 games is
  noise; a drop of ten is not.
- **Regenerate the doctrine matrix** (`ai.sim.MatrixMain 20` → `docs/arena/doctrine-matrix.md`)
  when the playbook, a doctrine or a reflex policy changed; the file's own header says so.

Build and run:

```
./gradlew build                                           # everything, needs Java 24 + sibling rulesEngine (+ server for wire-contract)
./gradlew :brain:test --tests 'ai.brain.reflex.policies.*' # one module, one package
./gradlew :sim:test --tests 'ai.sim.position.PositionSuiteTest'
./gradlew :sim:installDist && sim/build/install/sim/bin/sim …
```

The engine and, if present, the server are found as sibling checkouts by walking up from the
repository root; CI checks out `.engine-ref` and `.server-ref` beside it. Keep the sibling
`rulesEngine` at `.engine-ref` while you work, or the manifest gate tells you about it.

---

## 8. Ship it

- **Commit message**: what the bot did, why that was wrong (the rule IDs), what it does now, and
  the measurement. The message is the record; there is no per-fix plan document in this
  repository. One defect per commit, as the ui-browser#69 series shows.
- **`system.md`** describes the system as built: update the sentence in §4's policy table, §6, §7,
  §7a or §15 that no longer holds. `README.md`'s status paragraph only changes when scope does.
- **The doctrine matrix** if §7 said so.
- **Reaching players**: a tag of this repository is an AI release — images and the `sc-ai-bot`
  chart publish together (`deploy/README.md` "Releasing"). A fix on `main` changes nothing in a
  running game or in a game created with an older `bot_version`; the manager offers the newest
  chart by default at seat-filling time. Say in the PR which tag will carry the fix, and, when
  you close the report, that the reporter's game will not change.
- **Close the loop on the report**: quote the journal line (or the reproduced candidates) that
  showed the defect, the commit, and the number that moved. The next report against the same
  cluster starts from there.

---

## Appendix A — file map for behaviour work

```
brain/src/main/java/ai/brain/
  router/DecisionRouter.java, Cluster.java        situation → cluster
  reflex/ReflexBot.java                           cluster → policy chain; doctrine switching
  reflex/Choice.java, Situation.java, Policy.java argmax/softmax; what a policy is handed
  reflex/CommandKinds.java                        every command kind's preference class (exhaustive)
  reflex/PaymentPlanner.java                      composed payments
  reflex/policies/*.java                          Setup, Planning, Execution, Build, Mobilize, Research, Battle, Regrouping, Default
  reflex/policies/SkirmishOutlook.java            whether any card of ours can still turn a skirmish (the sacrifice rule)
  plan/HeuristicOrderPlanner.java, SpecialOrderBudget.java, OrderPlanner.java, RankedPlacement.java
  profile/PolicyProfile.java, Doctrine.java, Temperament.java, DoctrineSwitching.java, OpeningBook.java
  board/Board.java, BoardText.java                board facts; text rendering
  belief/ThreatMap.java, Tempo.java, CardKnowledge.java, OrderPriors.java
  eval/Evaluator.java, Weights.java, TechValues.java
  seat/SeatMemory.java, Decision.java, Candidate.java, DecisionRng.java
  journal/DecisionRecord.java, JsonLinesJournal.java
brain/src/main/resources/ai/brain/{profile/opening-book,eval/tech-values,belief/order-priors}.json
brain/src/testFixtures/java/ai/brain/fixtures/Games.java   playUntil, DecisionObserver
playbook/src/main/java/ai/playbook/
  Playbook.java, Play.java                        the plays as data
  PlayFinder.java                                 which plays are feasible here, and their worth
  PlaybookOrderPlanner.java, PlanAwareOrderPlanner.java
tactician/src/main/java/ai/tactician/
  TacticalBot.java                                the Medium/Commander wiring; Budget
  Search.java, Rollout.java, Determinizer.java    flat Monte Carlo, playouts, hidden-information sampling
  BattleSearch.java, CardPlacementIsmcts.java
strategist/src/main/java/ai/strategist/
  hard/HardSeat.java, SurpriseScore.java, WaitMode.java, FactsBuilder.java
  plan/PlanCache.java, Scheduler.java, Contingencies.java, ThinkingClock.java
  context/StaticPrefix.java, ReportBuilder.java, ContextBuilder.java, KnowledgeBase.java
strategist/src/main/resources/knowledge/*.md      what the model is told about the game
sim/src/main/java/ai/sim/
  Arena.java, Ladder.java, ArenaMain.java         games, ladders, the CLI
  ReflexFactory.java, TacticalFactory.java, HardFactory.java
  position/Position.java, PositionExporter.java   position tests
  PriorsMain.java, TechValueMain.java, MatrixMain.java, tune/TuneMain.java   the offline producers
sim/src/test/resources/positions/                 the position suite (+ index.txt)
brain-app/src/main/java/ai/app/Main.java          which bot the container builds for SC_TIER / SC_PROFILE / SC_SEED
```

## Appendix B — the container's knobs that change behaviour

| Variable | Values | Effect |
|---|---|---|
| `SC_TIER` | `easy` \| `medium` (default) \| `commander` \| `hard` | which bot (§2.2) |
| `SC_PROFILE` | `random` (default) \| `DOCTRINE[:TEMPERAMENT]` | the profile (§2.3); `easy` ignores it and uses `PolicyProfile.EASY` |
| `SC_SEED` | long | the decision seed; the manager passes the game's seed |
| `SC_PACING` | `off` \| `brisk` (default) \| `normal` | minimum visible thinking time per decision class — timing only, never the choice |
| `SC_JOURNAL` | path | the JSON-lines decision journal (`/journal/decisions.jsonl` in the image) |
| `SC_THINKING`, `SC_STRATEGIST_URL`, `SC_MODEL_*`, `SC_EFFORT_*`, `SC_TOKEN_CAP`, `SC_STRATEGIST_MODE`, `SC_RECORDING` | see `system.md` §10, §14, §15 | Hard only: the thinking clock, the strategist, its models, its budget, recording |
