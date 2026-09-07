# AI players — implementation plan

> **Status:** the roadmap for building [`docs/architecture.md`](architecture.md). Milestones A1–A7
> and their work packages are stated here once; the per-milestone record of what was built lives
> under [`docs/plans/`](plans/). The "Status" section at the end says what exists today — keep it to
> one line per work package.

This document turns the architecture into an ordered list of work packages, each with its
deliverable, the contracts it introduces, the tests that prove it, and the acceptance bar. It does
not restate the design; where a decision is needed it cites the architecture section that made it.

---

## 1. Ground truth the plan is built on

Facts verified against the sibling checkouts (`rulesEngine` `bc42b36`, `server` `abd33e3`,
`ui-console` `24846c1`) that shape the work packages. Anything below that changes in the engine is a
build break here, on purpose (§6.3 of the architecture).

| Fact | Consequence |
|---|---|
| `Engine.reduce`, `legalCommands`, `viewFor` are the whole facade; `EngineImpl(Catalog)` with `CatalogFixtures.m1Stub()` — despite its name — is the real, complete catalog (the 12-planet galaxy, every card, both rulesets). | The arena needs nothing from `server`: `GameState.newGame(players, ruleset, seed)` builds a game. |
| `legalCommands` is complete and validated; construction commands carry one canonical `Payment`. | The reflex layer is a ranker over the offered list. Composed payments are the only constructed commands (A2). |
| The redacted `PlayerView` blanks **all** orders, including the viewer's own: `orderStacks` holds owner-only `RedactedOrder`s and `RedactedEvent.OrderPlaced` drops the type for everyone. | A seat must remember its own placements itself, from the commands it submitted. The brain's `OwnOrderMemory` is a first-class piece of seat state, not an afterthought. |
| Frames are the flow position: `SetupFrame.step`, `PlanningFrame`, `ExecutionFrame.current/revealed`, `BuildFrame.step`, `MobilizeFrame`, `ResearchFrame.step`, `RegroupingFrame.step`, `BattleFrame.step/awaiting/pending`, `DefendFrame`, `HeroRetaliationFrame`, `GameOverFrame`. | The router classifies from the top frame plus the set of offered command kinds — never from events. |
| 99 `Command` kinds (sealed), 174 `Event` kinds, 191 `Rejection` kinds; `engine.query.*` exposes the control/adjacency/victory/payment predicates the engine itself uses (`RegroupingQuery.controlsArea`, `OrderPlacementQuery.adjacentPlanets`, `WinQuery.normalVictoryThreshold`, `ResourcePaymentQuery`, `ConstructionQuery`, …). | Evaluator and reflex policies reuse the engine's own queries rather than re-deriving rules; every use cites the `RuleId`. |
| Both engine and server pin a **Java 24** toolchain and forbid Gradle from downloading a JDK. | Same here. `settings.gradle.kts` includes the engine by the same ancestor walk `server` uses. |
| The server's JSON codec (`scboardgame.server.codec`) encodes views/events generically and decodes commands generically, but its inbound decoder does not reconstruct `PMap` fields, and the server module drags Javalin/Jetty/Postgres with it. | The brain carries its own small reflective wire codec (`brain/wire`) that follows the documented encoding rules; a contract test module includes the server build and checks both codecs agree on every command kind and on a real view. |
| Measured: `reduce` ≈ 60–150 µs, `legalCommands` ≈ 2.5 ms, a random 2-player game ≈ 0.3–0.6 s in process. Random play stalls the engine in a handful of states (architecture Appendix B). | The arena is fast enough to be the acceptance instrument (D7). Stalls are detected, reported with the frame, and counted separately from bot failures. |

---

## 2. Modules and dependency direction

Gradle multi-project (Kotlin DSL), one JVM toolchain, the engine as an included build:

```
ai/
  settings.gradle.kts      ancestor-walk includeBuild(rulesEngine); substitutes sc-boardgame:engine
  build.gradle.kts         shared conventions (Java 24, JUnit 5, -Xlint:all)
  brain/                   seat model, wire codec, router, reflex policies, belief model, evaluator,
                           profiles, journal                                        (engine only)
  playbook/                plays as data, compiler to placements, position tests  (brain)
  tactician/               determinizer, macro-actions, flat MC, ISMCTS          (brain, playbook)   [A3]
  strategist/              Strategist port, adapters, context builder, scheduler (brain, tactician)  [A5]
  sim/                     arena: in-process bot-vs-bot, ladders, stall reports   (brain, playbook, tactician)
  brain-app/               the brain container: HTTP/SSE seat client, config, health (brain, playbook, tactician, sim)
  strategist-app/          the strategist container: §7.5 API server              (strategist)       [A5]
  api/                     brain ↔ strategist JSON schemas                        (nothing)          [A5]
  wire-contract/           tests only: includes the server build and diffs codecs (brain, server)
  deploy/                  Dockerfiles, chart values fragment                      [A6]
  tools/                   the A0 spikes
  docs/                    architecture, this plan, plans/ records, system docs
```

Rules that hold across modules:

- **`brain` depends on the engine and nothing else** (PCollections and Jackson are the engine's own
  transitive shapes plus the wire format). No HTTP, no LLM SDK, no server types.
- **Nothing outside `brain-app`/`strategist-app` does I/O.** Every decision function is pure in
  `(inputs, seed) → output`, which is what makes the journal a replay (D6).
- **Engine types are the model.** The brain reasons over `PlayerView`/`GameState`/`Command` directly;
  no parallel DTOs. Rendering to text for the strategist is the only translation.

---

## 3. Conventions upheld by every work package

1. **Determinism.** A decision's randomness comes from a `DecisionRng` seeded from
   `(gameSeed or gameId, seat, seq)`; `Math.random()`/`ThreadLocalRandom` are banned by test.
2. **Rule-ID citations.** Where a policy exploits a rule, the code passes the engine's `RuleId`
   constant (e.g. `RuleId.PLAN_BG_040` on the order planner's placement filter) so a grep from the
   engine's coverage tooling finds it, and tests name the IDs they exercise.
3. **Tests, layered.** (a) unit tests per policy against hand-built views; (b) arena property tests —
   N seeded games with *zero* rejections and every stall attributed to a known engine gap; (c) position
   tests — a recorded `(view, offered commands, profile)` must yield a decision from an expected set;
   (d) wire contract tests against the server codec; (e) journal replay tests — folding a journal
   reproduces the same decisions.
4. **Drift is a build failure.** An exhaustive `switch` over `Command` kinds in the reflex policy and
   over `Frame` kinds in the router means a new engine kind fails compilation here.
5. **Docs describe the system.** `docs/` documents what exists and how it works; history lives in git
   and in `docs/plans/a<n>-*.md`. `README.md`'s status paragraph and this plan's status section are
   updated in the same commit as the code.

---

## 4. Milestones and work packages

### A1 — Legal, complete reflex bot (architecture §8 row A1)

Goal: a seat that plays every situation legally and plausibly, in process and over HTTP, and an arena
that proves it at scale.

| WP | Deliverable | Contracts introduced | Tests | Done when |
|---|---|---|---|---|
| A1.1 Build | Gradle multi-module with the engine included build, Java 24, JUnit 5, `.engine-ref`, CI workflow running `./gradlew build` | — | the build is green on a clean checkout beside `rulesEngine` | `./gradlew build` passes |
| A1.2 Seat model | `brain/seat`: `SeatInput(view, legalCommands, recentEvents, seq)`, `Decision(command, cluster, provider, candidates, scores)`, `SeatMemory` (own placed orders per round, play instances), `DecisionRng` | `Bot` interface: `Decision decide(SeatInput, SeatMemory)`; `SeatMemory` updates from `RedactedEvent`s and own commands | round-trip and memory-update unit tests | seat memory tracks own orders through a scripted Planning → Execution sequence |
| A1.3 Router | `brain/router`: `DecisionRouter.classify(view, offered) → DecisionContext{cluster, frame, phase}` with the cluster ids of architecture §5.3 | `Cluster` sealed enum family | one test per cluster with a hand-built view; exhaustive over `Frame` | every offered-kind set in 200 arena games maps to a non-`UNKNOWN` cluster |
| A1.4 Reflex policies | `brain/reflex`: one policy per cluster, an exhaustive `ReflexDefaults` over all 99 `Command` kinds (pass/confirm/decline preference, never self-destroy, never undo-loop), phase policies: setup (galaxy geometry heuristics for planet/base/z-axis/starting forces), planning (order planner, see A1.6), execution (`ExecuteOrder` vs Event-card option), build shopping by simple priorities, move-units garrison/claim heuristics, battle heuristics (pairing by attack-vs-health, support to the weakest matchup, card by best matching major value), regrouping (discard lowest-value cards, play the Event card with the highest static value) | `ReflexPolicy` interface, `CandidateScorer` | unit tests per policy; loop-termination tests (build/move/pair sequences always end) | 1 000 arena games, 0 rejections, 0 non-engine stalls, both rulesets |
| A1.5 Journal | `brain/journal`: `DecisionRecord` per decision, `Journal` sink (in-memory, JSON-lines file), replay reader | record schema (versioned) | replay test: a journaled game replays to identical decisions | every arena game can be exported and replayed |
| A1.6 Playbook core | `playbook`: `Play` records (preconditions, order pattern, execution script ids, adapt rules, rule ids), the initial plays `EXPAND_FOUND_BASE`, `REINFORCE`, `ASSAULT`, `BLOCK`, `TECH_UP`, `ECONOMY_TURN`, `EVACUATE`, `SETUP_OPENING`; the compiler from selected plays to concrete `PlaceOrder`s per cycle honouring stack constraints; the reflex order planner that picks the highest-priority feasible plays | `Play`, `PlayInstance`, `OrderPattern`, `PlaybookCompiler` | precondition tests per play; position tests ("Build below Mobilize" comes out in the right cycles); planner tests | the planner explains every placement by a play instance in the journal |
| A1.7 Arena | `sim`: `Arena.play(config) → GameRecord` driving `Engine` directly, per-seat `PlayerView`s only (bots never see full state), stall detection with frame dump and Appendix-B classification, `RandomBot` baseline, ladder runner (bot × bot × faction × seed) with win/loss/draw/stall stats, a `main` | `Arena`, `GameRecord`, `Ladder` | property tests: offered-command acceptance, no rejections; determinism: same seeds → same records | the reflex bot beats `RandomBot` > 95 % over 200 games |
| A1.8 Wire codec | `brain/wire`: reflective decoder for `PlayerView`, `Command`, `RedactedEvent`, `Rejection` per the server's encoding rules (`@type`/`@kind`, ids as scalars/objects, `Map` as entries, `PMap`/`PVector`/`PSet`), reflective encoder for `Command`; the wire-manifest drift check | `WireCodec` | round-trip tests over every command kind from `legalCommands` on arena states; `wire-contract` module: encode with the server's `OutboundJson`, decode here, `equals`; encode commands here, decode with `CommandCodec` | every command kind and a mid-game view round-trip against the server codec |
| A1.9 Seat client | `brain-app`: `SeatClient` (bootstrap meta/catalog/view, SSE with `Last-Event-ID`, debounced refresh, legal-commands poll, `POST /api/commands`, error handling per §5.2, stuck watchdog), pacing per decision class, `Main` reading `SC_BASE`, `SC_SEAT`, `SC_TOKEN`/`SCBG_SEAT_TOKENS`, `SC_TIER`, `SC_PROFILE`, `SC_SEED`, `/healthz` | env contract of §7.2 | client tests against a fake HTTP server; an end-to-end test that starts the real server (composite build) and plays a game with two bot seats | a full game over HTTP against a running `server` |

### A2 — Evaluator, profiles, tuned reflex (§5.7, §5.8, §6.1)

| WP | Deliverable | Tests | Done when |
|---|---|---|---|
| A2.1 Evaluator | `brain/eval`: `Evaluator.score(GameState or PlayerView, seat, weights) → Score` with the terms of §5.7 (CP and pace, economy, military with threat map, development, objectives, paranoid term); `Weights` as a versioned data file per faction | term-by-term unit tests on hand-built states; monotonicity tests (more CP ⇒ higher score) | reflex candidate scoring uses it everywhere a choice exists |
| A2.2 Belief model, part 1 | `brain/belief`: threat map (reachable enemy force per area, `CORE-BG-050`, `MOB-BG-040`, `MOB-BG-070`), tempo facts, Special-Victory distance | unit tests | the evaluator's military term reads it |
| A2.3 Profiles | `PolicyProfile` (doctrine, temperament, weights ref, temperatures, pacing, persona), doctrine records with play priorities and order-mix priors, temperament modulation, per-game sampling and mid-game switching on exit conditions, softmax candidate choice | property tests: a profile never changes legality; switching tests | every layer reads the profile |
| A2.4 Payment planner | compose `Payment`s: permanent first, deny-by-depletion when the threat map says the card is lost, keep gas for planned purchases | tests against `ResourcePaymentQuery.classify` | composed payments are never refused |
| A2.5 Opening book | per-faction × doctrine setup choices (planet, base area, z-axis, starting forces) | position tests | no random setup decisions at Medium+ |
| A2.6 Tuning loop | `sim/tune`: hill-climb over weights against the previous version; the doctrine × faction matrix report | — | A2 beats A1 > 65 %; no degenerate profile |

### A3 — Tactician: battles (§5.4)

| WP | Deliverable | Done when |
|---|---|---|
| A3.1 Determinizer | `tactician/determinize`: `PlayerView + Beliefs + seed → GameState` sampling hands, piles, face-down orders, event deck, battle cards, leadership commitments | sampled states are accepted by `legalCommands` for every seat |
| A3.2 Card knowledge | belief model part 2: per-opponent proven-absent card sets from events | determinizer never samples a card the view has shown elsewhere |
| A3.3 Battle search | flat MC over determinizations for arrangement/support/retreat; ISMCTS for card placement with the anytime budget | beats A2 > 65 % in 2-player |
| A3.4 Position suite | journaled battle positions as regression tests | suite green per engine pin |

### A4 — Tactician: movement, build, research, planning (§5.4, §6.5, §6.6)

Macro-action generators (movement, disposition templates of §5.12, shopping lists), rollouts to
Regrouping with the reflex policy for all seats, order priors and the Planning-phase simulation, the
tech value table computed offline in the arena. Done when A4 beats A3 > 60 % and 6-player games are
stable.

### A5 — Strategist (§5.6, §5.10, §5.11, §5.13)

`api` schemas (`SituationReport`, `Plan` with contingencies), `Strategist` port with `Null`,
`Recorded` and `Claude` adapters, context builder with the generated static prefix and pre-evaluated
candidates, the knowledge base, the asynchronous scheduler and plan cache, surprise score and
graduated waiting, deviation feedback, reflection memo, cost caps, `strategist-app` serving §7.5.
Done when Hard beats Medium > 55 % and the §5.11 worked example passes as a position test.

### A6 — Deployment (§7.2)

Images, the `sc-ai-bot` chart in this repository (one release per seat), `NetworkPolicy`, manager
seat kinds and the AI-version selector, quota change, CI wire-manifest gate against `.engine-ref`,
metrics. Done when a manager-created game with two AI seats plays to completion on the cluster.

### A7 — Commander tier and polish

Order priors from human journals, personas, commander's log, pacing.

---

## 5. Order of work and dependencies

```
A1.1 ─ A1.2 ─ A1.3 ─ A1.4 ─ A1.7 ─┬─ A1.5 ─ A1.6 ─┐
                                  └─ A1.8 ─ A1.9 ─┴─ A2.1 ─ A2.2 ─ A2.3 ─ A2.4 ─ A2.5 ─ A2.6 ─ A3 … ─ A4
                                                                    └──────────── A5 (needs A2.1) ─ A6 ─ A7
```

A1.7 (the arena) is pulled forward to right after the reflex policies because it is the instrument
every later package is measured with. A1.8/A1.9 (HTTP) are independent of the playbook and evaluator
and can be done in parallel with them.

---

## 6. Risks specific to the build

- **Engine gaps stall games** (architecture Appendix B). The arena classifies stalls by the top frame
  and reports them; they count against the engine, not the bot, but the acceptance numbers are
  computed over finished games only, and a stall rate above a few percent blocks a milestone until
  the engine fix lands.
- **Combinatorial legal lists** (`PlaceStartingForces`, `PlayEventCard`): generated by intent, then
  matched to the offered list; a test asserts the router never scores more than a bounded number of
  candidates per decision.
- **Wire drift**: the `wire-contract` module and the manifest check make an engine bump a visible
  failure in this repo.

---

## 7. Status

One line per work package; the system as built is described in [`system.md`](system.md), the
milestone record in [`plans/a1-reflex-bot.md`](plans/a1-reflex-bot.md).

- A1.1 Build — done.
- A1.2 Seat model — done.
- A1.3 Router — done.
- A1.4 Reflex policies — done; both rulesets and three-player games run rejection-free.
- A1.5 Journal — done (in-memory and JSON-lines); the replay reader is not written yet.
- A1.6 Playbook core — done: nine base plays, grounding, the play-driven planner, position tests.
- A1.7 Arena — done: reflex beats random in 59 of 59 finished games over 60 seeds.
- A1.8 Wire codec — done, proven against the server codec in `wire-contract`.
- A1.9 Seat client — done: a whole game over HTTP/SSE against the real server, in the test suite.
- A2.1 Evaluator — first version done (default weights, not yet tuned); not yet driving reflex choices.
- A2.2 Belief model part 1 — threat map done; tempo facts and order priors not started.
- A2.3 Profiles — doctrines, temperaments, temperatures and per-game sampling done; mid-game switching not started.
- A2.4 Payment planner — done (T2).
- A2.5 Opening book — done as per-faction weights (T3); doctrine switching done (T3).
- A2.6 Tuning loop and matrix — done (T7): `Tuner`, `MatrixMain`, `docs/arena/doctrine-matrix.md`.
- A3.1 Determinizer — done, with the round-trip property tested at every phase; reads card knowledge and the priors table (T1).
- A3.2 Card knowledge — done (T1).
- A3.3 Battle search — done (T4): `Search`, `BattleSearch`; tactical beats reflex 63 % over 60 seeds.
- A3.4 Position suite — done (T8).
- A4 Planning simulation — done (T5); tech value table — done (T6, measured offline); shopping-list rollouts for Build/Research — done (`tactician.shopping`).
- A7 Commander — done (T9): ISMCTS card placement, journal-learned priors; personas and the commander's log belong to the strategist track.
- D1 Images — done: `brain-app/Dockerfile`, `strategist-app/Dockerfile`, built on every push by `.gitea/workflows/build-publish.yml` and published to Harbor at `<sha8>`, plus `<tag>` and `<tag>-<sha8>` on a tag. Not yet built by a Docker daemon anywhere — the first `build-images` run is the proof.
- D2 Chart — done, in THIS repository: `charts/sc-ai-bot`, one release per AI seat rather than a `bots` block inside the game server's chart, with `values.schema.json`, three `ci/` fixtures, golden renders and three invalid fixtures the schema must reject. Published on every tag, so an AI version is a chart version.
- D3 Manager — done: V6/V7 seat `controller`/`tier`/`profile`/`bot_version`/`llm_key_source`, `POST /api/sessions` `seats[]`, `GET /api/bot-versions`, a per-seat `sc-ai-bot` Application, claim/invite/reveal refusing AI seats, the create form and the game page's per-seat "Add AI", an owner-supplied LLM key written straight into a per-seat Secret; 458 tests green against a real Postgres. Never run against a cluster.
- D4 Operations — done: `/metrics` on the brain (`ai.app.Metrics`, scraped in a test), the wire-manifest gate (`WireManifestGateTest` against a pinned manifest, its own CI step), the quota re-derived in `deploy/README.md` (the ceiling is `requests.cpu`, not pods; no quota file was changed). Strategist metrics are Track S's container.
- S1 Schemas — done: `api` with `SituationReport`, `Plan`, `RoundPlan`, the trigger vocabulary, `plan-schema.json` pinned to the records, `PlanValidator`.
- S2 Port and adapters — done: `Strategist`, `NullStrategist`, `RecordedStrategist`/`RecordingStrategist`, `ClaudeStrategist` on anthropic-java 2.34.0 with structured output, caching breakpoint, per-kind models, timeouts, refusal/error handling, `TokenMeter`/`BudgetedStrategist`.
- S3 Context builder and knowledge base — done: `RulesDigest` from the engine's rules text, `StaticPrefix` per faction and ruleset (13.5 K / 17 K tokens), the knowledge Markdown, `ReportBuilder` and `ContextBuilder`.
- S4 Scheduler and plan cache — done: `PlanCache`, `Scheduler` (single flight, supersede, pre-empt, invalidate, round budgets, long-poll), `ThinkingClock`, `Contingencies` over `Facts`.
- S5 The strategist container — done: `strategist-app` with the §7.5 API, `/healthz`, `/metrics`, env configuration; end-to-end test with a recorded strategist.
- S6 Brain integration — done: `StrategistClient` (HTTP and in-process), `PlanAwareOrderPlanner` with deviations, `SurpriseScore`/`WaitMode`, `HardSeat`, `HardFactory`, `SC_TIER=hard`; the §5.11 worked example passes as a position test; the reflection memo is posted once per completed round and read by the next round's plans. Not done: the battle-stance call (the port and schedule accept it; nothing posts it yet).

---

## 8. Step-by-step build-out of the whole architecture

The steps below cover everything `architecture.md` describes that §4 has not delivered yet. They are
grouped in three tracks that can proceed in parallel — they touch disjoint modules and repositories —
and a closing track that integrates them. Each step names its deliverable and its done-when; the
status of every step is kept in §7.

### Track T — tactics, beliefs and evaluation (`brain`, `tactician`, `sim`)

| Step | Deliverable | Done when |
|---|---|---|
| T1 Belief model | `brain/belief`: card knowledge per opponent (cards proven absent from hand, reset on reshuffle events), tempo facts (End-Draws-Near count, Event-deck stage, CP pace per player), order priors `P(type | context)` as a data table with arena-learned defaults; the determinizer reads all three | determinizer samples never contain a card the belief model has ruled out; priors table loads from resources |
| T2 Payment planner | `brain/reflex/PaymentPlanner`: composes `Payment`s — permanent resources first, deplete-to-deny when the threat map says a card is lost at Regrouping, keep gas for a planned gas purchase; used by Build/Research policies for every construction command | composed payments are never refused over 200 arena games |
| T3 Opening book and doctrine switching | per-faction × doctrine setup choices as data; exit conditions evaluated each Regrouping, switching the doctrine (journaled) | no random setup at Medium+; a Special-Victory rush that becomes impossible turns into a CP race in a position test |
| T4 Battle search | `tactician/battle`: flat Monte Carlo over determinizations for skirmish arrangement, support assignment, card placement (every legal (skirmish, card) pair, plus deck play, grouped by resulting values) and retreat, to the end of the battle; `TacticalBot` routes the battle clusters to it | tactical beats reflex ≥ 60 % over 60 seeds in 2-player base games |
| T5 Planning-phase simulation and shopping lists | top-k placements from the planner are simulated: sample opponents' remaining placements from the priors, play the Execution phase with reflex bots, score at Regrouping; Build/Research candidates ranked by the same rollouts | planning decisions journaled with sampled scores; no regression in the ladder |
| T6 Tech value table | `sim` task computing, per faction and opponent race, the win-rate delta of each technology over determinized battles; stored as a resource; Research policy reads it | table reproduces the obvious paths (anti-air techs rise against flyers) in a test |
| T7 Tuning loop and matrix | `sim/tune`: hill-climbing over `Weights` against the previous version; the doctrine × doctrine × faction matrix with a Markdown report | a tuned weight file is committed and beats `Weights.DEFAULT` |
| T8 Position suite | journal records exported as position tests (`(view, offered, profile) → expected set`), a runner, a first suite from arena games | suite green in `./gradlew build` |
| T9 Commander tier | order priors trained from journals (T1's table refreshed from `sim` runs), ISMCTS for card placement behind a budget flag, the commander's log (plan notes and deviations as journal text), pacing profiles | `commander` factory exists in the arena and beats `tactical` |

### Track S — the strategist (`api`, `strategist`, `strategist-app`, brain integration)

| Step | Deliverable | Done when |
|---|---|---|
| S1 Schemas | `api`: `SituationReport` and `Plan` (with plays, orders, postures, contingencies, notes) as Java records plus a JSON schema file, validation, the trigger vocabulary for contingencies | schema round-trips; invalid plans are rejected with a reason |
| S2 Port and adapters | `strategist`: the `Strategist` port, `NullStrategist`, `RecordedStrategist` (journaled responses keyed by seat/seq/callKind), `ClaudeStrategist` on the official Anthropic Java SDK with structured output, prompt caching breakpoints, per-call-kind model and effort, timeouts, refusal and error handling, usage metering and a per-game token cap | adapter tests with a fake transport; recorded replay test |
| S3 Context builder and knowledge base | static prefix generated from the engine's rules text and `Catalog` (faction sheet, technology cards, Event cards, playbook descriptions), the knowledge base Markdown, the volatile part (board text, panels, hand, beliefs, pre-evaluated candidates, deviations, last plan) | prefix is byte-stable per faction and ruleset; a rendered report fits the token budget |
| S4 Scheduler and plan cache | single-flight background planning per seat, draft/deep refinement, cancellation on invalidated assumptions, contingency evaluation, the thinking clock | scheduler tests with a scripted strategist |
| S5 The strategist container | `strategist-app`: the §7.5 API (`POST /v1/situations`, `GET /v1/plans/wait`, `GET /v1/plans/latest`, `/healthz`, `/metrics`) | end-to-end test: brain posts a situation, a recorded strategist answers, brain long-polls the plan |
| S6 Brain integration | `StrategistClient` (HTTP) and an in-process binding; the playbook planner honours `plan.plays` with deviations reported; surprise score and graduated waiting in the seat client; reflection memo; the Hard tier in `brain-app` (`SC_TIER=hard`, `SC_STRATEGIST_URL`) | Hard plays a whole game with a recorded strategist; the §5.11 worked example passes as a position test |

### Track D — deployment (`charts`, `deploy`, `manager`)

| Step | Deliverable | Done when |
|---|---|---|
| D1 Images | Dockerfiles for `brain-app` and `strategist-app`, a CI pipeline building and publishing them, JVM sizing flags | images build in CI; a tag publishes them |
| D2 Chart | `charts/sc-ai-bot`: one release per AI seat — brain plus the strategist on `hard`, `NetworkPolicy`, readiness on `/healthz` — published on every tag so that an AI version is a chart version | `helm template` renders the documented manifests; the golden renders and the invalid fixtures gate CI |
| D3 Manager | `manager`: seat `controller`/`tier`/`profile`/`bot_version`/`llm_key_source` columns (append-only migrations), the create-game form and the per-seat "Add AI", a per-seat Argo CD Application, an AI-version selector fed by the registry, an owner-supplied LLM key that reaches only a Secret, claim/reveal refusing AI seats | manager tests green; the emitted values equal the chart's own fixture |
| D4 Operations | `/metrics` (Prometheus text) on both containers with the §7.4 metrics, quota change documented, the wire-manifest CI gate against `.engine-ref` | metrics scraped in a test; CI fails on a manifest change |

### Track X — closing

| Step | Deliverable |
|---|---|
| X1 | Integrate the tracks: the Hard and Commander factories in the arena, tiers in `brain-app`, one green `./gradlew build` |
| X2 | Docs: `system.md` describes every module as built; `README.md` status; this plan's §7; per-track records under `docs/plans/` |
