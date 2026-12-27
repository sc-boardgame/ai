# AI players for *StarCraft: The Board Game* — architecture

> **Status:** the design, September 2026. Written against `rulesEngine` `bc42b36`, `server` (S0–S6 + P1–P3 + G0–G5),
> `ui-console` (Brood War merge), `manager` (M0–M8). What has been built from it, and how it
> works, is described in [`system.md`](system.md). **Superseded December 2026:** the difficulty tiers
> (§5.8), background planning, contingencies, surprise score and thinking clock (§5.10, §5.11). There is
> one AI, which plans each round and thinks again before every order and in battles (`system.md` §15). The roadmap is [`implementation-plan.md`](implementation-plan.md).

This document answers four questions:

1. **What kind of decision problem is this game**, seen from a seat at the table? (§1–§2)
2. **How are board-game AIs normally built**, and which of those techniques fit this game and this
   codebase? (§3)
3. **Is a hybrid of rule-based, search-based and LLM-based decision making necessary here?**
   Short answer: yes, but as a *layered* system in which every layer works without the layers above
   it, and the LLM is the top layer, not the foundation. (§4)
4. **How to actually build and run it** — components, contracts, language, containers, Kubernetes,
   integration with `server`/`manager`, milestones, evaluation. (§5–§9)

Appendix A holds the raw measurements from the play-throughs; Appendix B lists engine gaps the
play-throughs surfaced; Appendix C has references.

---

## 0. Summary of decisions

| # | Decision | One-line rationale |
|---|---|---|
| D1 | **Layered hybrid**: rule-based *reflex* policies → simulation-based *tactician* → LLM *strategist*, with a *belief model* feeding all three. Each layer is a complete player on its own; each higher layer only *biases* the layer below. | ~60 % of a seat's decisions are mechanical, ~30 % are tactical and benefit from lookahead with hidden-information sampling, ~10 % are strategic and long-horizon. No single technique covers all three well; benchmarks (Appendix C) show LLMs alone are tactically weak, and pure search lacks a coherent multi-round plan. |
| D2 | **The brain runs on the JVM and embeds `rulesEngine` as a library**, exactly like `server` does (Gradle composite build, pinned by an `.engine-ref`). | The engine is a pure `(state, command) → (state, events)` function with a legal-move generator. That is a ready-made simulator. Re-implementing 352 rules in another language for search is the single largest risk you could take on; using the real engine makes the AI's model of the rules drift-free by construction. |
| D3 | **The LLM never emits commands.** It emits a structured *plan* (JSON, schema-validated) that the lower layers translate into legal commands, deviating and reporting back when the plan is illegal or dominated. | Removes the "hallucinated illegal move" failure mode entirely, bounds latency to phase boundaries (a handful of calls per round, not one per command), and keeps the system playable when the LLM is slow, unavailable, or switched off. |
| D4 | **Deployment: one pod per AI seat, two containers** — `brain` (seat client, router, reflex, belief, evaluator, tactician with the embedded engine) and, on the Hard tier, `strategist` (context builder, knowledge base, provider adapter) — rendered by this repository's own `sc-ai-bot` chart, one Argo CD `Application` per seat beside the game's. They talk over a small asynchronous JSON API inside the pod. | Truly "on demand" with zero new control-plane machinery: the manager already creates one `Application` per game and mints seat tokens into a per-game `Secret`. Per-seat pods give isolation by process, per-seat limits and tiers, and bots that can be added to a running game without restarting the server. The split is at the one seam where data changes form (rendered text and scored candidates to the LLM) — splitting the search loop further would only serialize engine state. A sidecar-in-the-game-pod variant is kept as the cheapest fallback; shared strategist, simulation pool and fleet are the v2 options. (§5.1, §7.2, §7.3, §7.5) |
| D5 | **Java 24 for the brain; the strategist is language-agnostic behind the API (JVM in v1 for one toolchain); no Go in v1.** Go remains the right tool if a Kubernetes operator or a fleet controller is built later. | Embedding the engine (D2) forces the JVM for the brain. The strategist never sees engine types, so it could be Python or TypeScript later without touching the brain. Adding a Go control plane for what the manager's provisioner already expresses as Helm values would be complexity without a consumer. |
| D6 | **Every decision is journaled** (inputs, candidates, chosen command, provider, timing, LLM request/response ids). Non-LLM tiers are deterministic given a seed; LLM outputs are recorded so any game can be replayed and any position turned into a regression test. | The engine's own replayability is the property that makes it debuggable; the AI must not break it. |
| D7 | **The arena — bot vs. bot in-process, no server — is the primary development tool**, and the win-rate ladder it produces is the acceptance metric for every milestone. | In-process random play runs a whole game in well under a second (Appendix A); the arena is also the best fuzzer the engine has, as Appendix B shows. |
| D8 | **The strategist is asynchronous.** It thinks on the opponents' time, keeps a versioned plan with contingencies, and the turn-facing layers wait for it only when a *surprise score* says the situation changed enough to be worth it, within a per-round thinking clock; a scripted doctrine default always exists. | LLM calls take 5–40 s. A bot must act within a second or two on routine turns, yet stop and think when an enemy token lands on its home planet right before its move. Pondering between turns, contingencies in the plan, and surprise-driven bounded waiting give all three. (§5.10, §5.11) |
| D9 | **Behaviour is data: a per-seat *policy profile*** (doctrine × temperament × evaluator weights × decision temperature × persona), chosen or randomized per game and consumed by every layer. | Players want opponents that differ from game to game and can be told to "play aggressive" or "go for the Special Victory"; profiles make that a configuration, not a code path, and randomization inside decisions makes the bot less exploitable. (§5.8) |
| D10 | **The LLM's context is generated, not hand-written**: a cached static prefix derived from `docs/rules.md`, the `Catalog` (unit tables, card texts) and a curated strategy knowledge base, plus a rendered board and *pre-evaluated candidate actions* computed by the tactician. The provider sits behind a one-method port (`Strategist`), Claude by default through the official SDK, with recorded and null implementations. | Everything the model needs already exists as data in the engine; deriving the prompt from it keeps the prompt in sync with the rules and cards, prompt caching makes the large stable prefix cheap, and scored candidates turn the LLM's weakest skill (tactics) into a choice among options the search already vetted. (§5.6.1–5.6.3) |
| D11 | **Procedural knowledge is a playbook of named plays** — multi-order procedures with preconditions, order patterns that make the stack come out right, execution scripts, adapt rules and tests — and the round plan is expressed in plays, with orders derived. | "Build below Mobilize to expand" is something every player knows and no search discovers in a turn; as data it serves the reflex planner, the tactician's feasibility checks, the LLM's vocabulary and the game's explanations at once. (§5.13) |

---

## 1. The game, seen as a decision problem

### 1.1 Shape of a game

A round is Planning → Execution → Regrouping (`RND-BG-020`). Two-player games in the play-throughs
lasted 5–7 rounds and ended by End-game Victory (two "The End Draws Near" cards, `WIN-BG-070`) or
elimination; competent players will also end games by 15 conquest points (`WIN-BG-020`) or a
faction's Special Victory (`WIN-BG-040`, Stage III only). Six factions across three races, 2–6
players, optional Brood War expansion, plus variants (Team Play, Galactic Conquest, Survival,
Scenarios, `VAR-*`/`SCEN-*`).

What makes it hard for a program, in decreasing order of importance:

1. **Hidden information everywhere.** Face-down orders (`PLAN-BG-030`), opponents' Combat hands and
   deck order, face-down Combat cards during a battle (`BTL-BG-070`), unread Event cards
   (`EXEC-BG-060`), secret simultaneous Leadership choices (`LEAD-BW-020`). A seat sees a redacted
   `PlayerView`; the authoritative state is never shipped.
2. **Long, interleaved resolutions.** One Mobilize order can open a nine-step battle with decisions
   alternating between attacker and defender (`BTL-BG-010`); a Build order has ordered sub-steps; a
   Research order likewise. A "turn" is a sequence of 5–25 commands, not one.
3. **Combinatorial action spaces at a few specific points.** Skirmish arrangement is factorial in
   the units involved (`MOB-BG-090` allows a 7-unit attack). Starting-forces placement offered
   2 385 concrete commands in one setup; a developed board offers hundreds of `PlayEventCard`
   resolutions. Everywhere else the branching factor is small (median 9–12 legal commands).
4. **Card text rewrites the rules.** ~130 Combat/Technology card designs, ~50 Event cards, 92 Brood
   War designs, Leadership cards, heroes. The engine models them as an effect/hook system; an AI
   has to *value* them.
5. **Multiplayer with kingmaking and asymmetric objectives.** Up to six seats, per-faction Special
   Victory conditions, Aldaris changing everyone's threshold (`WIN-BG-110`), Team Play.
6. **Stochasticity** is comparatively mild (shuffles and draws only; no dice), and it is fully
   captured by the engine's in-state RNG.

### 1.2 The decision surface, measured

The engine exposes **101 `Command` kinds**, **174 `Event` kinds** and **191 `Rejection` kinds**
(`rulesEngine/src/main/java/engine/{command,event}`); `docs/rules.md` carries **352 rule IDs**.
Random-policy play-throughs against a locally running `server` (Appendix A) show a two-player
base-game round costs the two seats **35–50 commands together**, and the legal-command list a seat
is handed has a median size of 9–12 with a long tail.

The 101 command kinds fall into a small number of *decision classes*, which is the taxonomy the
architecture is built around:

| Class | Examples (`Command` kinds) | Share of a round¹ | Hidden info involved | Right tool |
|---|---|---|---|---|
| **Mechanical / forced** | `RevealOrder`, `ConfirmArrangement`, `ConfirmSupport`, `ConfirmCardPlacement`, `PassStartOfBattleAbilities`, `ResolveSkirmish` (order only), `DeclineOrderRevealReaction`, most `Decline*`, `DiscardCombatCards` down to hand limit | ~45 % | none | rules |
| **Local tactical, small branching** | `ExecuteOrder` vs `TakeEventCardOption`, `PassBuildStep`, `PassMobilizeStep` timing, `DrawResearchCombatCards`, `ChooseSpecialResearchCapability`, `UseGuardToken`, `UseRecharge`, cloak withdrawal, splash/collateral/forced-destroy target choice, `Retreat` destination | ~25 % | sometimes | rules + shallow lookahead |
| **Tactical clusters, large branching** | Move Units step (`MoveUnit`/`TransportUnit`/`LiftBase` sequences), skirmish pairing (`PairSkirmish`), support assignment (`AssignSupport`), Combat-card placement (`PlaceStandardCard`/`PlaceReinforcementCard`/`PlaceCombatCardFromDeck`), `UseDefensiveModule`, build purchases (`BuildUnit`/`BuildBase`/`PurchaseBuildingOrModule`/`PurchaseTechnology` with payments) | ~20 % | **yes** (opponent hand and cards; face-down orders on the planet) | simulation search over macro-actions |
| **Strategic** | The four `PlaceOrder`s of the Planning phase (type, planet, stack position), which Event card to `PlayEventCard`, technology path, `ChooseLeadershipCard`, `ChooseFaction`, setup (`PlacePlanet`, `PlaceBase`, `PlaceZAxisRoute`, `PlaceStartingForces`) | ~10 % | yes (opponents' intentions) | plan (LLM or scripted) + evaluation |

¹ From the command histograms in Appendix A; the shares shift toward the tactical classes once
players actually fight (random players rarely do).

Two properties of the engine's contract shape everything below:

- **`legalCommands` is a complete, validated move generator** — every offered command is accepted
  by `reduce` and vice versa (`rulesEngine/docs/api-reference.md` §2), with one deliberate
  exception: construction commands are offered with *one canonical `Payment`* and the client may
  compose any other legal payment. The AI therefore never has to know *whether* something is legal,
  only *which* legal thing is best — the whole rules-knowledge problem collapses to evaluation.
  This is the single biggest simplification in the whole design: the AI is a *ranker* of offered
  commands, never a generator of moves, and an illegal move is impossible by construction as long
  as the chosen command comes from the offered list (constructed payments and resolutions are the
  only exceptions, and `reduce` validates those).
- **The redacted `PlayerView` is the full `GameState` record with hidden fields blanked**, flow
  stack included (`engine.view.PlayerView`): the seat can read `flow.stack()` to know exactly which
  frame and step it is in (`BattleFrame.step`, `BuildFrame.step`, `RegroupingFrame.step`, …). Hidden
  parts are `orders`/`orderStacks` (replaced by owner-only `RedactedOrder`s), other hands, all draw
  piles, the RNG, the Event deck order, other players' face-down battle cards and pending
  Leadership commitments. Everything a *determinizer* (§5.4) must fill in is exactly this list.

### 1.3 What a competent player actually reasons about

From the rules and the play-throughs, the recurring judgements are:

- **Economy vs. army vs. tech**, gated by the four-order budget and by *where* orders can be placed
  (`PLAN-BG-040`: friendly or adjacent planets only) and *when* they execute (stack order,
  `PLAN-BG-080`; being first player is a disadvantage, opponents stack on top of you).
- **The order-stack game.** Faction and placement order of face-down tokens are public
  (`PLAN-BG-060`); only the top of a stack can execute (`EXEC-BG-020`); a new token always goes on
  top (`PLAN-BG-050`/`080`); a player whose orders are all covered is *obstructed* and draws an
  Event card instead of acting (`EXEC-BG-070`); placement is limited to planets where you have
  presence or an adjacent one (`PLAN-BG-040`). So every placement is simultaneously an action, a
  *delay* on whatever it covers, a *signal* (a token on an enemy planet is a threat or a bluff) and
  an *exposure* (it can be covered in a later cycle). An opponent's token on your planet is either
  Mobilize (threat) or a bluff/block. This is the game's main inference problem and its main
  hidden-information *bluffing* problem; §6.6 describes how the AI plays it.
- **Battle math.** Attack/health from a standard card (major values if the icon matches, else
  minor, `BTL-BG-170`), plus reinforcement, plus support values (`CBT-BG-080`), against ground/flying
  targeting rules (`GVF-*`). The defender sees whether the attacker committed two cards before
  choosing (`BTL-BG-070` note). Hands are 6–8 cards; each skirmish is a small imperfect-information
  guessing game with card-conservation across skirmishes and rounds (hand limit at Regrouping only,
  `REGR-BG-180`).
- **Retreat, unit limits and the +2 attacker allowance** (`MOB-BG-090`, `BTL-BG-300`/`310`) decide
  whether an attack is even survivable.
- **Timing the end.** "The End Draws Near" cards, Stage III for Special Victory (`WIN-BG-060`),
  conquest-point pace (Normal Victory at 15), Aldaris' 20-point rule.
- **Payments.** Permanent resources first (they can't be lost), force mining only to deny a
  resource you are about to lose (`RES-BG-070`…`100`). The engine's canonical payment already
  does the first; the second is an AI judgement.

---

## 2. What exists to build on

| Component | What the AI reuses | Key facts (with sources) |
|---|---|---|
| **`rulesEngine`** (Java 24, pure library) | `Engine.reduce`, `Engine.legalCommands`, `Engine.viewFor`, `GameState` records, `Catalog`, `Bootstrap`-style state construction (via `server`), `WireManifest` for drift detection | Deterministic, in-state seeded `Rng`, `apply` is a mechanical fold, `decide` owns all rules (`docs/architecture.md` §3). Measured in-process: `reduce` ≈ 60–150 µs, `legalCommands` ≈ 2.2–2.6 ms warm (it re-runs `decide` per candidate), a whole random 2-player game ≈ 0.3–0.6 s on one core (Appendix A). Server and engine both build with a **Java 24 toolchain** (`build.gradle.kts`). |
| **`server`** (Javalin, one game per process) | The seat contract: `GET /api/view`, `GET /api/legal-commands`, `POST /api/commands`, SSE `GET /api/events` with `Last-Event-ID`, `GET /api/status`, `GET /api/meta`, `GET /api/catalog` | Seat token as `Authorization: Bearer`; commands carry an `@type` discriminator; rejections are `422` with a `RuleId`; **no "your turn" push event exists** — a client re-reads `legal-commands` after events or polls `status` (`server/docs/api-reference.md`, `docs/quickstart.md`). Seat tokens can be injected via `SCBG_SEAT_TOKENS`; roster/ruleset/seed via `SCBG_PLAYERS`/`SCBG_RULESET`/`SCBG_SEED`. The JSON codec lives in `scboardgame.server.codec` and depends only on Jackson and the engine. |
| **`ui-console`** (TypeScript) | `sc-console/core`: `ServerClient`, `GameSession` (hotseat, turn detection by debounced `status` polls), payment/set/resolution editors, text formatters (`buildBoard`, `buildPlayer`, `buildHand`, `buildBattle`, `formatEvent`), the wire-manifest drift test | The A0 spike (`tools/autoplay`) is built on it. A board renders in ~30–60 lines of plain text — a cheap, proven serialization for an LLM prompt. |
| **`manager`** (Nuxt/Nitro, Postgres, Argo CD) | Create-game → one Argo `Application` per game with `helm.valuesObject` (`game.players`, `seed`, `ruleset`, `tokens.existingSecret`, `route.host`, `extraEnv`); the manager mints all seat tokens into `game-<shortId>-tokens`; `revealSeat` already yields `{baseUrl, token}` for a free seat | No notion of seat *kind* exists anywhere (`game_seat` has no controller column, `GameSpec` has no field). Namespace `sc-games` sized for ~10 concurrent games (quota 2 CPU/8 Gi requests, 12 CPU/14 Gi limits, 24 pods); game server requests 100 m/512 Mi, limits 1 CPU/1 Gi. |

Two existing decisions constrain the AI more than anything else, and both are *good* constraints:

- **The bot is an ordinary seat.** Nothing in `server` distinguishes a bot from a browser; hidden
  information is enforced by the server's redaction, so a bot cannot cheat even by accident. The AI
  therefore needs no new server endpoints for v1.
- **The engine is JVM-only and not published as an artifact** (`server/settings.gradle.kts` finds
  it as a sibling checkout by walking up ancestor directories). The AI must follow the same pattern
  or the engine must start publishing — see §7.1.

---

## 3. How board-game AIs are built — and what fits here

### 3.1 The standard toolbox

| Technique | How it works | Where it shines | Where it fails | Fit for this game |
|---|---|---|---|---|
| **Scripted / rule-based ("Automa", priority lists, weighted heuristics)** | Hand-written decision procedures per situation, often a priority list per phase and a scoring function per candidate. This is what most commercial digital board games ship. | Cheap, fast (µs), deterministic, explainable, tunable per difficulty and per faction personality; never stalls. | Brittle in tactics that depend on opponents' hidden choices; exploitable once a human learns the script; every new card is new code. | **Foundation layer.** Necessary for the mechanical 45 % and as the rollout policy for search. Not sufficient for combat or planning. |
| **Heuristic evaluation + shallow search (minimax/alpha-beta, expectiminimax)** | Enumerate a few plies, evaluate leaves with a hand-written function. | Two-player, perfect-information, small branching. | Hidden information, >2 players, long action sequences per turn. | Only inside a battle, with sampled hands (§5.4). |
| **Monte Carlo Tree Search (UCT)** | Build a tree of positions by repeated selection/expansion/simulation/backpropagation; simulations are cheap random or heuristic playouts. | Large branching, no good evaluation function needed, anytime behaviour, multiplayer via per-player rewards (max^n). | Needs a fast simulator (we have one); hidden information needs extra machinery; naïve playouts are weak in card games. | Core of the *tactician*, in the **ISMCTS/determinized** form below. |
| **Determinization (PIMC) and Information-Set MCTS** | Sample the hidden information consistently with what the seat has observed, search the resulting perfect-information game, aggregate across samples (PIMC), or share one tree across samples keyed by information sets (ISMCTS — Cowling, Powley, Whitehouse 2012). | Card games and hidden-role games (Dou Di Zhu, Magic, Hearts, Scotland Yard); robust, engine-agnostic. | Strategy fusion (assumes you'll know what you can't); computational cost scales with number of samples. | **Exactly this game's problem**: hands, decks, face-down orders and battle cards are all samplable from public counts. Strategy fusion is mitigated by searching over *macro-actions* and keeping horizons short. |
| **Self-play reinforcement learning (AlphaZero/MuZero-style)** | Learn policy and value networks from millions of self-play games guided by MCTS. | Superhuman in Go/chess/shogi; also works with hidden information (ReBeL, Player of Games, Stratego's DeepNash). | Needs 10⁶–10⁹ simulated games, a stable action encoding for 101 command kinds, GPU training, and ML expertise; every rule/card change invalidates the model. | **Not for v1.** Feasible later *because* the engine is pure and fast (§3.3), and the arena in §8 is the harness it would need. |
| **LLM agents** | Prompt a language model with the state and ask for a move or a plan; optionally with tools, memory, reflection. | Reading card text and rulebooks, long-horizon narrative plans, explaining decisions, adapting to new content without code, personality, chat. | 2025–2026 benchmarks (DSGBench, CivBench, GameBench, CHBench — Appendix C) consistently find LLM agents *tactically* weak: they miss immediate threats, cling to a stated plan, and struggle with hidden-information reasoning. Also: seconds of latency and cents per call, non-determinism, occasional illegal moves. | **Strategist layer only**, invoked at phase boundaries, output validated and executed by the layers below (D3). |
| **Hybrids (Cicero; LLM-guided MCTS)** | Split language/strategy: a planner computes the policy, a language model conditions on it (Cicero, Meta 2022). Or use an LLM as a policy prior/evaluator inside MCTS (external search in "Mastering Board Games by External and Internal Planning with Language Models", 2024; MC-DML 2025). | Gets the best of both when the interface between them is a *structured intent*, not free text. | Engineering complexity; two things to test. | **This is the shape recommended here.** The intent object of §5.6 plays the role Cicero's "intents" play. |

### 3.2 What commercial digital board games actually ship

Almost all of them ship scripted AIs with difficulty tiers realised as heuristic weights plus,
at higher tiers, bonuses or shallow lookahead; a few (Dominion-style deck-builders, some
Euro adaptations) add Monte Carlo evaluation of a candidate set. The reasons are the ones that
apply here too: predictable CPU and memory budgets, no training pipeline, explainable behaviour,
and the ability to give each faction a *personality*. The lesson to take: **a scripted layer that
plays every situation legally and plausibly is the deliverable that makes the game shippable**;
search and LLM layers raise the ceiling but do not replace it. The milestone order in §8 follows
that lesson.

### 3.3 What is special about this codebase

Three things make a stronger-than-usual design feasible here:

1. **A pure, deterministic, serializable engine with a legal-move generator** is precisely the
   simulator every search technique needs and almost no commercial adaptation has (their rules are
   entangled with UI). Rollouts are `reduce` calls on immutable persistent state — no copying, no
   undo stack.
2. **Rule-ID traceability** (`RuleId`, coverage report) means an evaluation function or a reflex
   policy can cite the rule it exploits, and a failing test names it.
3. **Compact state**: a full redacted view is ~8 KB of JSON early in a game and renders to ~30–60
   lines of text. An LLM prompt holding the entire board plus a rules digest fits comfortably in a
   few thousand tokens; there is no retrieval problem.

One measured limitation matters for search budgets: `legalCommands` costs ~2.5 ms per call because
it validates every candidate through `decide`, while `reduce` costs ~0.1 ms. A rollout policy that
*constructs* its commands (and lets `reduce` validate them) instead of asking `legalCommands` at
every step runs an order of magnitude more simulations per second. §5.4 and §7.1 take this into
account; making `legalCommands` cheaper is also the one engine change that would most benefit the
AI.

---

## 4. Is a hybrid necessary? The argument

**Claim.** For this game, a competitive *and* shippable AI needs (a) rule-based reflex policies,
(b) simulation-based tactical search on the real engine with hidden-information sampling, and
(c) an optional LLM strategist. Each on its own is insufficient; the hybrid is not over-engineering
but the minimal set that covers the decision classes of §1.2.

**Why rules alone are not enough.** Battle is a repeated imperfect-information guessing game with
6–8-card hands, icon matching, targeting exceptions and ~130 card abilities. A fixed script either
plays cards by a static ranking (trivially exploited: the human learns the bot always leads with its
best card, or never bluffs a two-card play) or grows a bespoke rule per card interaction (the
"monster method" the engine's own architecture rejects for rules, `docs/architecture.md` §7). The
Move Units step has the same problem: whether an attack is good depends on what the opponent can
play, which a script cannot evaluate without simulating.

**Why search alone is not enough.** Search needs an evaluation function and a plausible rollout
policy — that *is* the rule-based layer, so "search alone" does not exist. Beyond that, the horizon
problem: a round is ~50 commands and a game ~300–500; hidden information multiplies the tree; six
players make max^n search shallow. Search is excellent at "given that I am attacking area 2 of
Tarsonis with these units, how should I pair and play cards" and poor at "should this round be
about expanding to Pridewater or teching to Battlecruisers". The strategic 10 % of decisions have
consequences 3–5 rounds out, which no tractable rollout budget reaches with signal.

**Why an LLM alone is not enough.** Counting from the play-throughs: 35–50 commands per round for
two seats, so one seat makes ~20–25 decisions per round, ~150–200 per game, more when battles are
frequent. An LLM call per decision at 5–15 s and ~5–10 K tokens is (i) a user-hostile 40+ minutes of
bot thinking per game, (ii) $2–10 per game per seat even at Sonnet-class pricing before caching
(Appendix C, pricing), and (iii) — the decisive point — *worse* at the tactical decisions than a
200 ms Monte Carlo evaluation, per every 2025–2026 strategy-game benchmark (Appendix C). The
benchmarks' recurring failure description — "sticking to predetermined strategies while missing
opportunities to respond to emerging threats" — is a description of a strategist without a
tactician.

**Why the LLM is still worth having.** The strategic decisions are the ones humans experience as
"the AI has a plan": choosing a faction and Leadership card, deciding to turtle on a gas planet or
race to a Special Victory, reading that an opponent's three tokens on your home planet mean an
invasion, valuing a technology by *reading its card text*. Those decisions are few (2–5 per round),
tolerate seconds of latency (they sit at phase boundaries), and are the ones where a model that has
read the rulebook and can reason in language adds something the other two layers cannot. It also
gives you, for free, the things players ask for from an AI opponent: explanations ("why did you
attack?"), a personality per faction, and post-game commentary. Cicero (Appendix C) is the proof
that "language model for intent and dialogue, planner for the actual moves" is a working division
of labour.

**Why "layered" rather than "ensemble".** The layers are ordered by cost, latency and
determinism: reflex (µs, deterministic) < tactician (100 ms–3 s, deterministic given a seed) <
strategist (seconds, non-deterministic, costs money). Each higher layer *biases* the lower one —
the strategist's plan changes the tactician's evaluation weights and candidate ordering; the
tactician's verdict changes which reflex policy fires — but never bypasses it. The consequence is a
graceful degradation ladder that doubles as the difficulty ladder (§5.8) and as the milestone order
(§8): the Easy bot is the reflex layer; the Medium bot adds search; the Hard bot adds the LLM.

**The honest counter-argument.** If the goal were only "a bot that plays legally so a human can
practise", the reflex layer alone would do, and it is milestone A1. If the goal were only "the
strongest possible bot", the answer would be self-play RL on the engine and no LLM at all. The
hybrid is the right answer for the stated goal — an opponent that is competent, plausible, cheap to
run per game, and *feels* like it thinks — and it keeps both other doors open.

---

## 5. Proposed architecture

### 5.1 Component view

```mermaid
flowchart LR
  subgraph ns["namespace sc-games — one Argo CD Application per game renders all of this"]
    subgraph gp["pod game-{shortId}"]
      S[("sc-game-server<br/>:7070")]
    end
    subgraph bp["pod game-{shortId}-bot-player2 (one per AI seat)"]
      subgraph brain["container brain (JVM)"]
        SC[Seat client<br/>SSE + HTTP]
        DR[Decision router]
        RX[Reflex policies]
        TC[Tactician<br/>determinized search]
        BM[Belief model]
        EV[Evaluator]
        SIM[Simulator<br/>embedded rulesEngine]
        PC[(Plan cache)]
        JR[(Decision journal)]
        SC --> DR
        DR --> RX
        DR --> TC
        BM --> RX
        BM --> TC
        TC --> SIM
        TC --> EV
        RX --> EV
        PC -. plan .-> RX
        PC -. plan .-> TC
        DR --> JR
      end
      subgraph strat["container strategist (tier ≥ Hard only)"]
        CB[Context builder<br/>+ knowledge base]
        LL[LLM adapter]
        CB --> LL
      end
      DR -- "POST /situations" --> CB
      LL -- "POST /plans" --> PC
    end
    SC -- "Bearer seat token, in-cluster Service" --> S
  end
  LL -- HTTPS --> API[(Claude API)]
  M[manager] -- "Application values: game, bots" --> ns
```

**One pod per AI seat, two containers.** The `brain` container is the whole turn-facing player:
seat client, router, reflex policies, belief model, evaluator, tactician with the embedded engine,
plan cache and journal. Those parts share the engine's Java types and call each other in tight
loops (a rollout is thousands of `reduce` calls; the evaluator runs on every leaf), so they are one
process — an API boundary between them would serialize engine state on every decision for no
isolation gain. The `strategist` container is everything on the LLM side — context builder,
knowledge base, provider adapter, plan schema — and talks to the brain over a small asynchronous
JSON API (§7.5). It holds no game state beyond the plan cache's inputs and the reflection memo, so
it is language-agnostic, replaceable per tier (Easy and Medium pods simply do not have it), and can
later become a shared service. Per-seat pods give hidden-information isolation by process boundary
(a Kerrigan bot and an Overmind bot in the same game never share memory), independent resource
limits and logs per seat, a per-seat difficulty tier, and a lifecycle that can be added to or
removed from a running game without touching the game server (§7.2). The price is one JVM per seat.

### 5.2 Seat client — the loop

The seat client is the only part that speaks to the server, and it is deliberately dumb:

1. Bootstrap: `GET /api/meta`, `GET /api/catalog` (cache by `schemaVersion`), `GET /api/view`
   (remember its `seq`), open `GET /api/events` with `Last-Event-ID: <seq>`.
2. On every event burst (debounced ~25 ms, the same trick `GameSession` uses): refresh the view
   (`GET /api/view` — the console does not fold events client-side and neither should the bot in
   v1; the view is 8–20 KB), then `GET /api/legal-commands`.
3. If the list is empty, wait. Otherwise hand `(view, legalCommands, recentEvents)` to the router,
   `POST /api/commands` the chosen command, and loop. A `422` is a *bug* in the bot (the command
   came from `legal-commands` or was composed by a payment/resolution builder that must match the
   engine) — journal it, fall back to a safe legal command, and raise an alarm metric.
4. Handle `bootstrap-required` (re-bootstrap), `401` after a container restart (tokens are
   injected, so this means misconfiguration), `503` (retry the identical command), `409` (stop —
   another writer owns the game).
5. **Stuck watchdog.** If `status.phase != GAME_OVER` and no seat in the process has had a legal
   command for a configurable window (say 60 s of quiet with no human seat's turn either), emit a
   `bot_stalled` metric with the top flow frame. Appendix B shows why this exists.

Pacing is a policy of the client, not of the brain: a configurable minimum "thinking time" per
decision class (e.g. 300 ms for mechanical, 1–3 s for tactical, up to 10 s for strategic) so a bot
does not blur through a battle faster than a human can read the event log. The UI's event stream
is the animation channel; the bot should not outrun it.

### 5.3 Decision router

Pure function of `(PlayerView, List<Command>, Plan?, Beliefs)` → *decision context*. It reads the
top of `flow.stack()` (the frame type and its `step`/`awaiting` fields) and the set of offered
command kinds, and classifies the situation into one of the decision classes of §1.2 with a
concrete *cluster id* (e.g. `MOBILIZE_MOVE_UNITS(order)`, `BATTLE_CARD_PLACEMENT(battle, side)`,
`BUILD_PURCHASES(order)`, `PLANNING_PLACE_ORDER(cycle=2)`, `REGROUPING_PLAY_EVENT_CARD`). Each
cluster maps to a provider chain, e.g.:

| Cluster | Provider chain (first that returns a decision wins) |
|---|---|
| Any single-candidate list | reflex: submit it |
| Mechanical (`Confirm*`, `Pass*` when nothing else is offered, reveal) | reflex |
| `RevealOrder` choice, `ExecuteOrder` vs `TakeEventCardOption` | reflex (plan-aware) |
| `PLANNING_PLACE_ORDER` | strategist plan expressed in plays (§5.13) → playbook compiler → reflex order planner (fallback: the doctrine's play priorities and the opening book) |
| `MOBILIZE_MOVE_UNITS`, `DEFEND_MOVE_UNITS` | tactician over movement macro-actions → reflex |
| `BATTLE_ARRANGEMENT`, `BATTLE_SUPPORT`, `BATTLE_CARD_PLACEMENT`, `BATTLE_RETREAT`, target choices | tactician (battle sub-search) → reflex |
| `BUILD_PURCHASES`, `RESEARCH_PURCHASE` | plan-driven shopping list → tactician value check → reflex |
| `REGROUPING_PLAY_EVENT_CARD`, `DISCARD_TO_HAND_LIMIT` | reflex with evaluator; strategist consulted only when a card's resolution is a real strategic fork |
| Setup (`PlacePlanet`, `PlaceBase`, z-axis, starting forces) | evaluator-scored enumeration (galaxy geometry heuristics) — the 2 385-command list is never scanned blindly; candidates are generated by intent (which planet, which areas) then matched to the offered commands |
| Unknown command kind (drift) | reflex: prefer a `Decline*`/`Pass*`/`Confirm*` if offered, else the first offered command; journal `unknown_kind` |

The router also owns the **time budget**: it hands each provider a deadline derived from the
cluster class and the difficulty tier, and the tactician is an anytime algorithm. The strategist is
not in the chain as a synchronous call at all: the router reads the *current plan* the strategist
has published (§5.10) and, for a strategic cluster with no valid plan, decides *whether* to wait for one by the surprise score of §5.11 — routine turns act at once from the plan or the profile's scripted doctrine (§5.8), a surprising board buys a bounded wait. Deadlines per class, at the Medium tier: mechanical 0 s, local tactical ≤ 0.3 s, tactical cluster 0.5–3 s; strategic clusters add the surprise-dependent wait of §5.11, drawn from the seat's thinking clock. The reflex layer always has an answer ready the moment the legal list arrives, so the bot's visible reaction time is bounded by these numbers plus whatever thinking time the router deliberately spends.

### 5.4 Tactician — determinized search on the embedded engine

**Determinizer.** Turns a `PlayerView` into a *sample* full `GameState` the engine can run:

| Hidden field | Sampling rule |
|---|---|
| `orders` / `orderStacks` | For each `RedactedOrder(owner)` in each stack, sample a type from the owner's *unused* token supply (counts are public from the catalog and the owner's already-executed orders), weighted by the belief model's placement prior (a Mobilize on a planet where the owner has no units is very likely a move-in; a token on the owner's own base planet is Build-heavy; etc.). |
| Other players' `hand` | Sample `handSizes[p]` cards from that faction's full Combat/Technology card set minus every zone the view shows (discard pile, technology deck, play area, revealed battle cards, cards known from past reveals — the belief model tracks these across events). |
| `combatCardDrawPile` (all players, including self) | Shuffle the remaining unseen cards for that player. |
| `eventDeck` | The view gives `eventDeckSize`; stage composition is derivable from the catalog minus seen cards; shuffle within stages, stack I/II/III. |
| Opponent's face-down battle cards | Sample from the opponent's sampled hand; the count of cards placed (one or two, and whether from deck) is public. |
| `rng` | Fresh seed per sample. |
| Pending Leadership commitments | Sample from the opponent's remaining cards of that stage. |

The result is a legal `GameState` (a `GameState` is just a record; constructing one is allowed).
Sampling consistency is the belief model's job (§5.5).

**Search unit = decision cluster, actions = macro-actions.** The raw command tree for "the Move
Units step" (any sequence of `MoveUnit`/`TransportUnit`/`LiftBase` then `PassMobilizeStep`) is
enormous and mostly redundant. The tactician instead generates a *small candidate set* of
macro-actions from the situation, each expanded to its command sequence:

- Movement: "attack area A of the active planet with force F" (F chosen by a few heuristics:
  everything available, everything minus a garrison, only units that can target the defenders'
  types, up to the unit limit + 2), "reinforce/garrison area A", "expand into empty resource/conquest area A", "do nothing" (pass, maybe draw an Event card instead).
- Disposition (§5.12): assignments of the units on a planet to its areas, generated from posture templates — claim-all, fortress, forward, balanced, and the plan's own posture — parameterized by the threat map; used by Move Units, Build placement, retreats, Defend orders and setup.
- Arrangement: greedy pairings by attack-vs-health advantage plus 2–3 perturbations; support
  assignment likewise.
- Card placement: every (standard, optional reinforcement) pair from hand that is legal for the
  skirmish, plus "play from deck", grouped by resulting attack/health values so equivalent cards
  collapse.
- Build/research: shopping lists ("2 Marines + base", "Supply module", "Battlecruiser tech")
  generated from the plan and from what is affordable, with the engine's canonical payment
  (§6.1 for when to override it).
- Retreat: every legal destination (the engine already enumerates these).

Each candidate is evaluated by **flat Monte Carlo over determinizations**: for *n* samples
(n = 8–64 depending on budget), fold the candidate's commands through `reduce`, then continue with
the *reflex policy for all seats* until a horizon (end of this battle; end of this order; end of the
round's Regrouping — the latter is the default because Regrouping is where control, resources and
conquest points are actually scored), then score with the evaluator. Choose the candidate with the
best mean (or a risk-adjusted quantile for cautious personalities). This is PIMC restricted to
depth-1 macro-actions; it is simple, embarrassingly parallel, and robust to the engine's occasional
gaps because a sample that stalls is just discarded.

**Inside a battle, go one level deeper.** Card placement is where the opponent's *response*
matters (the defender sees the attacker's card count before committing). For the
`BATTLE_CARD_PLACEMENT` cluster the tactician runs a small ISMCTS: nodes are information sets
keyed by public battle state; each iteration samples a determinization (opponent's hand), plays
out both sides' placements with UCT selection at our nodes and a belief-weighted policy at theirs,
resolves with the engine, and backs up the evaluator's battle-outcome score. Hands are ≤ 8 cards
and skirmishes ≤ 7, so a 1–2 s budget gives thousands of iterations even at 2.5 ms per
`legalCommands` call, more if the rollout policy constructs commands directly.

**Budget arithmetic** (single core, from Appendix A): a rollout step costs ~0.1 ms of `reduce`
plus whatever move generation costs — 2.5 ms via `legalCommands`, ~0.1–0.3 ms if the reflex policy
constructs the command and `reduce` validates it. A "to end of round" playout is 30–80 steps, so
with constructed moves ≈ 10–25 ms; a 2 s budget on 2 cores buys ~200–400 playouts, i.e. 8 candidates
× 32 samples. That is enough for confident tactical verdicts; it is not enough for AlphaZero-scale
learning, which is why §3.1 defers RL.

**Multiplayer.** Rewards are per-seat; the search maximizes *our* evaluator score (max^n with
opponents modelled by the reflex policy, i.e. a "paranoid-lite" assumption). Team Play makes
teammates' scores count positively; the evaluator takes the `Ruleset` into account exactly as the
engine's handlers gate on it.

### 5.5 Belief model

A per-seat, event-driven tracker that keeps the determinizer honest and gives the strategist
something to reason about:

- **Card knowledge**: for every opponent, the set of cards proven *not* in hand (seen in discard,
  technology deck, play area, revealed in battle, known drawn-from-deck plays) and, after a
  reshuffle event, the reset; from this the hand sample space. Own draw pile likewise.
- **Order priors**: a small table of `P(type | owner, planet context, round, placement cycle)`
  learned from the arena (frequency counts from thousands of bot games, later from human games via
  the server's journals) and updated during a game as reveals happen. This is the cheapest useful
  "opponent model" and directly improves determinization quality.
- **Threat map**: for each of our areas, the enemy force that could reach it this round given
  transports and adjacency (`CORE-BG-050`, `MOB-BG-040`), and the face-down tokens that could carry
  it. Consumed by the evaluator (garrison value) and rendered for the strategist.
- **Tempo facts**: End-Draws-Near count in the common play area, Event deck size and stage, each
  opponent's conquest-point pace, Special-Victory progress per faction (their objectives are public
  text; the belief model computes distance-to-objective from the visible board).

### 5.6 Strategist — the LLM layer

**Invocation points** (all at phase boundaries; 2–5 calls per round, ~30 per game):

| When | Input | Output (schema) |
|---|---|---|
| Setup: faction and Stage I Leadership choice | roster, ruleset, opponents' picks so far | `SetupChoice{faction, leadershipCard, rationale}` (may be table-driven at lower tiers) |
| Start of Planning (normally computed earlier, during Regrouping and the opponents' Execution turns — §5.10) | board (text), our hand summary, resources, tech, event cards held, belief digest (threat map, opponent pace, tempo), the seat's policy profile (§5.8), last round's plan and its deviations | `RoundPlan{plays:[{play, params, priority}], orders:[{type, planet, purpose, stackPreference}] (derived from the plays, §5.13), buildPriorities, researchPriorities, aggression, holdAreas, targetAreas, postures:[{planet, posture, mustHold}], retreatPolicy, contingencies:[{trigger, then}], notes}` |
| Battle start (Hard tier only) | the battle (units both sides, our hand, guard tokens/modules), plan | `BattleStance{commitLevel, protectUnits, acceptableLosses}` |
| Regrouping: Play Event Cards, when ≥2 cards or a card with a strategic fork | cards' printed text, board | `EventChoice{card, resolutionIntent}` |
| End of round | events of the round (formatted with `formatEvent`), plan, outcome | `Reflection{lessons, updatedAssessment}` — a short memo carried into the next call (bounded, replaces rather than accumulates) |

**Prompt structure** (prefix-stable for caching): a system prompt holding a rules digest
(`docs/rules.md` is ID-tagged prose; a ~3–4 K-token condensation of the sections that matter for
planning), the faction's unit table and Special Victory text, and the plan schema — then the
volatile part: the rendered board (`buildBoard`, ~30–60 lines), player blocks, our hand with card
texts from the catalog, the belief digest, and the previous plan/reflection. Structured outputs
(`output_config.format` with the JSON schema) guarantee a parseable plan; adaptive thinking with
`effort` set per tier.

**Models and cost** (Anthropic first-party pricing, September 2026 — Appendix C): default to
`claude-opus-5` ($5/$25 per MTok) for the Hard tier; `claude-sonnet-5` ($2/$10) is the cheaper
option for a "Medium+" tier; `claude-haiku-4-5` ($1/$5) for flavour text only. With ~8 K input and
~1 K output tokens per call and ~30 calls per game: ≈ 240 K input + 30 K output → about **$2 per
game per seat on Opus 5, ~$0.80 on Sonnet 5**, before prompt caching (the rules digest and card
texts are a stable prefix, so cache reads cut the input cost by most of that) and before the
reflection memo is tightened. Latency of 5–40 s per call is acceptable only because the calls are
asynchronous and mostly happen on the opponents' time (§5.10); the router never blocks a mechanical or tactical decision on the strategist, waits for a strategic one only when the surprise score of §5.11 justifies it, and otherwise uses a plan that arrives late from the next decision on.

**Contract with the lower layers.** The plan is *advice*. The order planner tries to honour
`orders[]` and reports each deviation (`illegal: no friendly presence on Tarsonis`, `dominated:
tactician valued Build on Chau Sara higher`) into the journal and into the next call's "deviations"
section, so the model can correct course instead of hallucinating that its plan was executed. The
tactician consumes `aggression`, `holdAreas`, `targetAreas`, `postures` and `retreatPolicy` as evaluator weight overrides and as candidate ordering (§5.12). Nothing in the plan is ever sent to the server.

**Explanation and personality** ride on the same calls: the plan's `notes` become the bot's
visible "commander's log" (optional UI feature), and a per-faction persona preamble (Kerrigan is
ruthless, Aldaris is patient) changes the *style* of plans, not the legality of anything.

**Failure handling.** Timeout (configurable, default 20 s) → proceed without a plan for this round
and retry next round; API error/refusal (`stop_reason == "refusal"` is a real stop reason on
current models and must be handled) → same; malformed plan despite structured output → journal and
ignore; per-game token/cost cap → downgrade to the tactician-only tier for the rest of the game.
Everything is journaled with request ids for replay.

#### 5.6.1 Provider connection

The strategist is a port with one operation — `plan(PlanRequest) → PlanResponse` — and several
adapters:

| Adapter | Use |
|---|---|
| `ClaudeStrategist` | default; the official Anthropic Java SDK (`com.anthropic:anthropic-java`) against the first-party API; the same SDK's Bedrock/Vertex/Foundry backends if the cluster's provider agreements require a cloud marketplace route — same code, different client construction |
| `RecordedStrategist` | replays journaled responses keyed by `(gameId, seat, seq, callKind)`; used by tests, arena regression runs and game replays |
| `NullStrategist` | Medium tier and below, and the fallback when the cost cap is hit; the doctrine's scripted defaults do the planning |
| `OpenAiCompatibleStrategist` (optional, later) | a self-hosted open-weights model behind vLLM/Ollama for cost or data-locality reasons; expect materially weaker plans and re-validate the prompt suite against it |

Everything above the port — context assembly, schema validation, plan cache, budgets, the
journal — is provider-independent, and the adapter is deliberately thin: it sends the assembled
prompt with the JSON schema for structured output, the per-tier `model` and `effort`, and cache
breakpoints, and returns the parsed plan plus usage. In the deployment of §7.2 the port is the
brain's client for the pod-internal API of §7.5 and the adapters live in the `strategist`
container; `NullStrategist` is simply a pod without that container.

Operational details that matter:

- **Credentials.** `ANTHROPIC_API_KEY` lives in a Kubernetes `Secret` in `sc-games`, mounted only
  into the `strategist` container of a tier that has one. As built there is **one Secret per seat**
  (`game-<shortId>-bot-<player>-llm`), minted by the manager from the key the seat's owner typed
  into the web UI and deleted with the seat — not the one shared `ai-player-llm` this proposal
  assumed. That is what makes cost attributable: the person who asked for a thinking bot is the one
  paying, and it is also why they get to choose its model, effort and token budget. It stays a
  `Secret` rather than a chart value because chart values travel into the Argo CD `Application`'s
  `spec`, which is an ordinary readable object. A v2 option is an in-cluster *LLM gateway* (one
  egress point holding the key, per-game accounting, caching) so game pods never hold a credential;
  v1 does not need it.
- **Network.** Bot containers need egress to the provider's API endpoint on 443 and DNS, nothing
  else; a `NetworkPolicy` on the bot container's labels expresses exactly that. The SDK honours the
  usual proxy environment variables if the cluster routes egress through one.
- **Models and effort per call kind** (§5.6, §5.10): deep plan `claude-opus-5` at `effort: high`
  with adaptive thinking; draft plan `claude-sonnet-5` at `effort: low`; battle stance
  `claude-sonnet-5`; reflection memo `claude-haiku-4-5`. Per-call timeouts: 45 s deep, 8 s draft;
  no streaming needed for ~1 K-token outputs. The SDK's default retries cover 429/5xx; the
  scheduler treats a still-failing call as "no plan this round".
- **Budget and accounting.** `response.usage` (input, cache-read, output tokens) is metered per
  game and per seat; a per-game token cap downgrades the seat to `NullStrategist` when reached.
- **Data.** The seat sees only engine ids (`player1`…`playerN`, planet and card ids); no display
  names or user text ever enter a prompt in v1. If an in-game chat is added later, chat text is
  data inside the prompt, never instructions, and is rendered in a clearly delimited block.

#### 5.6.2 Context: what the model is given, and how it is built

The prompt is assembled by a `ContextBuilder` from three tiers, in this order so that the stable
part is a cacheable prefix and only the tail changes between calls:

| Tier | Contents | Source | Size (tokens, approx.) | Changes |
|---|---|---|---|---|
| **Static** (cached prefix) | 1. Rules digest: the rule sections a planner needs (`RND`, `PLAN`, `EXEC`, `REGR`, `WIN`, `RES`, `BLD`, `UNIT`, `MOB`, `RCH`, `CBT`, battle outcomes from `BTL`, `SPO`, `MOD`, plus `DEF`/`INST`/`LEAD`/`HERO` under Brood War), rule IDs kept, implementation notes stripped. 2. Faction sheet: every unit's type, targeting, support, assist/cloaking/detector, cost, which building unlocks it (`UnitDef`, `BuildingDef`), modules, permanent resources, racial ability, Special Victory text. 3. The faction's Technology cards: name, cost, copies, printed text, outcome (`CardDef.cardText`, `TechnologyOutcome`), and the Combat deck's composition (counts and value ranges per unit icon). 4. Event card reference: every card's name, stage and one-line effect. 5. Strategy knowledge base (§5.6.3). 6. Plan schema, output rules, the persona and doctrine. | generated at build time from `docs/rules.md` and the `Catalog` export, reviewed as text, versioned | 12–18 K | per faction and ruleset; never within a game |
| **Slow** (per round) | Profile summary; the reflection memo; last round's plan with its deviations; a game-log digest (one line per significant event per round, bounded) | journal | ≤ 1.5 K | once per round |
| **Volatile** (per call) | The rendered board: per planet its areas (unit limit, resource value and owner, conquest value, depletion, units by type and owner, base/installation/guard token), routes and transports, and each order stack as `[player2, player2, us]` bottom-to-top; per player the public panel (CP, workers, buildings, modules, play-area technologies, hand size, drawn-Event-card count, discard pile); our hand with names, values and texts; our drawn Event cards once readable; the flow position ("Planning, cycle 2 of 4, you place next; `player2` placed on Tarsonis"); the *legal options* for the decision at hand (for Planning: the planets where an order may be placed, from `legalCommands`); the belief digest (threat map, order priors per stack, opponents' estimated hand strength, CP pace, End-Draws-Near count, Event-deck stage); and the **pre-evaluated candidates** below | `PlayerView`, `legalCommands`, belief model, tactician | 3–6 K | every call |

Rendering is text, not JSON: the console's `buildBoard`/`buildPlayer` style (33 lines for a
4-planet galaxy; a full 6-player galaxy is roughly 120–150 lines), with catalog names resolved and
stable ids kept in brackets so the plan can reference them (`Tarsonis [tarsonis] area 2`). The
plan schema uses those ids, and validation rejects a plan that names anything that is not on the
board or not legal.

**Pre-evaluated candidates.** Before a deep plan is requested, the tactician scores the obvious
strategic options and the builder appends them: for Planning, the top-N order placements by the
evaluator with their blocking/exposure notes (§6.6); for each plausible attack, the estimated win
probability and expected losses from a few dozen determinized battle samples; for Research, the
tech value table (§6.5) filtered to what is affordable. The model is asked to choose and combine
among vetted options and may propose others, which the router still validates. This inverts the
usual LLM-guided-search relationship in the way that suits an LLM's strengths: search supplies the
numbers, the model supplies the judgement and the multi-round intent.

**Tools instead of stuffing (v2).** Deep plans run on the opponents' time, so a tool-using call
(`simulate_attack`, `what_can_reach`, `card_text`, `rule`) that costs a few round trips is
affordable there; it lets the model ask the tactician questions the builder did not anticipate.
Drafts and battle stances stay single-shot. Not in v1.

**Memory** is the slow tier only: a bounded reflection memo and the game-log digest; there is no
retrieval system because the whole game fits in a few thousand tokens.

#### 5.6.3 Strategy knowledge base

The static prefix carries a curated, versioned strategy guide (`strategist/knowledge/`, Markdown, ~2–3 K tokens) — general principles, the playbook's play descriptions (§5.13), plus one section per faction — each item tagged with the rule
IDs it exploits so it can be checked against `docs/rules.md` and dropped when a rule changes.
Sources, in order of trust: the rulebook's own tips (kept as blockquotes in `docs/rules.md` —
Build under Mobilize, first player is disadvantaged, permanent resources first, deplete to deny),
arena statistics (what wins at each tier, per faction and doctrine), and community strategy
writing, rewritten rather than quoted. A first draft of the general principles:

- **Orders.** Four per round; every one is also a stack move (§6.6). Uncontested placements early
  in the cycle, contested ones late; Build under Mobilize on a planet you are about to take;
  Research only where you have a base (`RCH-BG-010`), otherwise it is a bluff you will convert to
  an Event card.
- **Economy.** One base per planet gains that planet's cards (`REGR-BG-070`/`080`); a base needs a
  unit there first (`BLD-BG-060`); workers are the real currency (`RES-BG-050`), gas gates tech and
  air units; force-mine only to deny (`RES-BG-070`…`100`).
- **Army.** Bring targeting coverage (ground *and* air, `GVF-BG-020`); the attacker gets +2 over
  the unit limit and three cards to the defender's one (`MOB-BG-090`, `BTL-BG-040`) — attack with
  numbers or not at all; Assist units never fight, they support (`KEY-BG-080`); retreat routes
  need a transport (`BTL-BG-300`).
- **Cards.** Hands are only trimmed at Regrouping (`REGR-BG-180`), so a Research order's three
  draws before a battle round are cheap strength; play from the deck when the hand is weak
  (`BTL-BG-080`); icon matching decides major vs. minor values (`BTL-BG-170`).
- **Tempo.** Two "The End Draws Near" cards end the game (`WIN-BG-070`); Special Victories need
  Stage III (`WIN-BG-060`); 15 CP is the default race (`WIN-BG-020`, 20 against Aldaris).
- **Factions.** Kerrigan: cheap swarms and three conquest areas; Overmind: spread bases to three
  planets, Healing draws make long fights cheaper; Raynor: six resource areas, eight-card hand,
  Liftoff to move the base; Mengsk: two whole planets, so small planets and tight garrisons;
  Tassadar: most areas — go wide, Shields make you a hard defender; Aldaris: everyone else needs
  20, so stall, defend and let the End arrive (`WIN-BG-110`/`120`).

The knowledge base is the part of the system a strong human player can improve without touching
code, and the arena's doctrine matrix is how a change is evaluated.

### 5.7 Evaluator

A single hand-written scoring function used by the tactician's leaves, the reflex policies' choice
among candidates, and (as numbers) in the strategist's prompt. Per seat, computed from a
`GameState` (a determinized sample or the redacted view with unknowns at their expected values):

- Conquest points and expected gain next Regrouping (areas controlled × printed value,
  `REGR-BG-110`); distance to the current Normal-Victory threshold (15, 20 with Aldaris,
  25 under Larger Galaxy, 30/40 Team Play).
- Economy: workers, resource cards held × remaining capacity, depletion, permanent resources,
  bases (a base per planet gains that planet's resource cards, `REGR-BG-070`/`080`).
- Military: per area, our force value (unit count weighted by attack/health expectation and
  air/ground coverage) minus enemy reachable force (threat map), unit-limit headroom, transports.
- Development: buildings (unit types unlocked), modules, technologies in deck/play area, hand
  size and quality (sum of best major attack per unit type present).
- Objectives: Special Victory progress if the seat can still win that way (`WIN-BW-045`),
  End-game tempo (End-Draws-Near count) as a sign flip on "long game" investments.
- Opponents: subtract a weighted sum of the leader's score (paranoid term), scaled by player count.

Weights are per faction and per tier, live in a versioned data file, and are tuned in the arena
(§8) by simple hill-climbing/CMA-ES against the previous version — no ML infrastructure needed.

### 5.8 Behaviour policies: profiles, doctrines, temperaments, randomization

A seat's behaviour is a **policy profile**, a data object loaded at game start and read by every
layer. It never changes legality or information access; it changes what the seat *wants*.

```yaml
profile:
  doctrine: SPECIAL_VICTORY_RUSH      # or random: [SPECIAL_VICTORY_RUSH: 0.3, CP_RACE: 0.4, ECONOMY_BOOM: 0.3]
  temperament: AGGRESSIVE             # AGGRESSIVE | BALANCED | DEFENSIVE | OPPORTUNISTIC
  evaluator: kerrigan/aggressive-v3   # weight vector, versioned
  temperature: { tactical: 0.15, strategic: 0.3, cards: 0.5 }   # decision softmax temperatures
  pacing: brisk
  persona: "Kerrigan: ruthless, taunting, sacrifices Zerglings without a second thought"
  switching: { onDoctrineFailure: true, randomEveryRound: 0.05 }
```

**Doctrines** are the "specific strategy the AI should push for". Each is a small data record — not a code path — with: a priority ordering over the playbook's plays (§5.13), evaluator weight deltas, an order-mix prior for the Planning phase
(e.g. `AGGRESSIVE: {MOBILIZE: 0.5, BUILD: 0.35, RESEARCH: 0.15}`), build and research priority
lists per building tier, target-selection rules for the tactician's macro-action generators,
retreat thresholds, an *entry condition* and *exit conditions*. The initial set, per faction where
the objective is faction-specific:

| Doctrine | Pushes for | Exit condition (switch to fallback) |
|---|---|---|
| `SPECIAL_VICTORY_RUSH` | the faction's printed objective: Kerrigan 3 conquest areas, Overmind bases on 3 planets, Raynor 6 resource areas, Mengsk two whole planets, Tassadar most areas, Aldaris stall for the End-game (`WIN-BG-110`/`120`) — all timed for Stage III | objective judged unreachable by the evaluator (e.g. under Brood War the Special Victory Leadership card was not taken, `WIN-BW-045`) |
| `CP_RACE` | conquest-point areas, holding them through Regrouping, reaching 15 first | trailing the leader by ≥ 5 CP after round 4 |
| `ECONOMY_BOOM` | workers, second base, resource cards, Supply/R&D modules, tech; army late | a base lost or a home-planet threat above threshold |
| `AIR_SUPERIORITY` / `GROUND_MASS` | one tech line (Starport/Spire/Stargate vs. Barracks/Pool/Gateway), units the opponent's mix cannot target well (`GVF-*`) | opponent's detector/anti-air answer appears |
| `TURTLE` | garrison home planets, Defend orders and guard tokens under Brood War (`DEF-BW-*`), force-mine to deny (`RES-BG-070`), Event-card option over risky orders | End-Draws-Near count reaches 1 with CP deficit |
| `RAIDER` | transports on many routes, opportunistic strikes on undefended resource areas, retreat rather than hold | transport losses above threshold |
| `DENIAL` | attack the leader's conquest areas, block their stacks by placing orders on top (`PLAN-BG-080`), tempo control on End-Draws-Near | own CP lead |

**Temperaments** modulate how any doctrine is executed: the attack-acceptance rule (aggressive
uses the mean of the sampled outcomes, defensive the 25th percentile), threat-response weight in
the evaluator, willingness to commit two cards or play from the deck, preference for
`TakeEventCardOption` over a weak order, retreat thresholds, and how much of the army may leave a
base planet.

**Randomization** happens at three levels, and each is a configuration knob:

1. *Per game*: the profile is sampled from a per-faction distribution unless pinned by the game's
   configuration ("play an Aldaris that stalls for the end"). The sampled profile is hidden from
   opponents; only the seat's tier is public.
2. *Per decision*: candidates are chosen by softmax over their scores at the profile's temperature
   instead of argmax — lower tiers run hotter. In card placement the tactician's ISMCTS output is a
   *distribution*, and sampling from it is exactly the mixed strategy a good card player uses; a
   deterministic argmax bot leaks its hand.
3. *Mid-game*: doctrine switching on exit conditions (a Special Victory rush that has become
   impossible turns into a CP race) and, optionally, a small per-round probability of a random
   switch so the bot does not become readable over a long game.

Every layer consumes the profile: the reflex layer's opening book and order planner read the
doctrine's order-mix and targets; the tactician reads evaluator weights, temperature and the
temperament's risk rule; the strategist receives the doctrine and persona in its system prompt and
is asked to plan *within* them (the plan schema echoes the doctrine so drift is visible). The
doctrine's scripted defaults are what make §5.10 work: even with no LLM answer at all, the seat has
a coherent strategy to act on immediately.

The arena (§8) runs a doctrine × doctrine × faction matrix for every evaluator version so that no
profile is degenerate; a profile that never wins at its tier is retuned or removed.

**Difficulty tiers** select the layers and budgets:

| Tier | Layers | Budget per tactical cluster | Typical use |
|---|---|---|---|
| Easy | reflex only, high decision temperature | 0 | learning the rules |
| Medium | reflex + tactician | 0.5 s, 8 samples | default opponent |
| Hard | reflex + tactician + strategist (Sonnet 5 or Opus 5) | 2 s, 32 samples | the "thinks about the game" experience |
| Commander | Hard + opponent order priors trained from human journals + ISMCTS in battles | 3–5 s | strongest |

### 5.9 Decision journal, determinism and replay

Every decision writes one record: `gameId`, `seq` of the view it saw, cluster id, provider,
candidates considered (compressed), chosen command, evaluator scores, wall time, tier, and for
strategist calls the request/response ids and the plan. Non-LLM providers are seeded from
`(gameSeed, seat, seq)` so a replay of the game's journal plus the bot's journal reproduces the
bot's choices; LLM responses are replayed from the journal. Any journal record can be exported as
an arena "position test" (given this view and this plan, the bot must choose from this set).

### 5.10 Thinking on the opponents' time — the asynchronous strategist

The problem: an LLM plan takes 5–40 s, and a seat must act within a second or two of receiving a
non-empty legal list, or the game feels dead. The answer is the same one chess engines use —
*ponder* while it is not your turn — plus a plan format that lets the fast layers act on it without
another call.

**Two clocks.** The *turn clock* starts when the legal list arrives and ends when the router's
deadline (§5.3) expires; only reflex and tactician run on it. The *thinking clock* runs
continuously; the strategist runs on it as a single-flight background task per seat, publishing
plans into a versioned **plan cache**. A plan carries the `seq` it was computed from and its
*assumptions* (round, which of our orders are still face-down, a hash of the planets it reasons
about, the doctrine in force). The router uses the newest plan whose assumptions still hold;
otherwise the doctrine's scripted default (§5.8).

**When the strategist thinks.** Most of a game is other seats' time, and the game's own structure
tells the scheduler where the long windows are:

| Window | Typical length in a 2–4 player game | What is computed |
|---|---|---|
| Regrouping (mostly automatic, a few discard/Event-card decisions) → our first Planning turn | seconds to a minute | next round's `RoundPlan` (the main call) |
| Opponents' Execution turns | the longest windows; whole battles happen here | re-plan only on a *significant* event (a battle on a planet we hold, a base lost, an opponent's Event card resolved, an order revealed on a planet in our `holdAreas`); otherwise idle |
| Our own Execution turn, after the order is chosen | while the tactician plays it out | speculative `BattleStance` for the battle our Mobilize is about to start |
| An opponent's order revealed on a planet we defend | before their Move Units step ends | speculative `BattleStance` as defender |

Everything computed on the opponents' time uses the same redacted view the seat would have on its
own turn; nothing about hidden information changes.

**Progressive refinement.** Two plans per round: a *fast draft* (a smaller model or the same model
at `effort: low`, 2–5 s) and a *deep plan* (Opus 5 at `effort: high`, 15–40 s) that replaces the
draft when it arrives if its assumptions still hold. Structured outputs make partial JSON useless,
so this is two calls, not one streamed call. The draft is what makes a Hard bot respond to a
surprise as fast as a Medium bot; the deep plan is what makes it play like it has a strategy.

**Contingencies instead of re-planning.** The plan schema (§5.6) includes
`contingencies: [{trigger, then}]` — "if an enemy stack appears on Tarsonis, switch order 3 to
Mobilize there", "if the attack on Chau Sara fails, retreat to area 1 and Build next turn". Triggers
are drawn from a fixed vocabulary the router can evaluate on the redacted view (order revealed on
planet, base lost, battle lost/won, CP delta, End-Draws-Near count). This is how the LLM "thinks in
detail about strategy in the meantime" and the fast layers still answer in milliseconds: the
strategic branching has been precomputed.

**Cancellation and cost.** A plan in flight whose assumptions are already invalidated (the board
changed under it) is cancelled — tokens already generated are still billed, so the scheduler is
conservative: at most one deep plan and one draft per round, plus at most one re-plan on
significant events, plus battle stances on demand; a per-game token cap enforces the ceiling. Prompt
caching keeps the repeated prefix (rules digest, card texts, faction notes, persona) cheap; only the
board delta and the belief digest are new tokens on each call.

**Journal.** Every plan version is recorded with its assumptions, whether it was ever used, and
which decisions consumed it; a replay reconstructs the exact plan the bot acted on at every `seq`.

### 5.11 Surprises: when the bot should stop and think

"Never block" is wrong as a rule. A plan computed on the opponents' time assumes the board it
saw; the one move that invalidates it can be the move made *immediately before our turn* — an
enemy token dropped on our home planet in Planning cycle 3, a transport appearing on the route to
our expansion, a base lost in a battle we were not part of. A human stops and thinks at that
moment, and so should the bot. What is wrong is blocking *by default*; what is right is making the
wait a decision the router takes, sized by how much the situation changed and bounded by a clock.

**Surprise score.** When a non-empty legal list arrives, the router compares the view with the
current plan's assumptions and runs a fixed set of *surprise detectors*, each with a weight and
each cheap to evaluate on the redacted view:

| Detector | Example | Typical weight |
|---|---|---|
| Enemy order placed on a planet we hold or plan to hold | opponent's token now on top of our stack on Tarsonis | high |
| Our planned placement is now covered or its planet contested | the Build we were going to place under a Mobilize is no longer on top | high |
| Enemy force newly able to reach one of our areas | a transport built on the route to our expansion; units moved adjacent | medium–high |
| Loss or gain outside the plan | base destroyed, resource card lost, an opponent's Event card resolved against us | medium |
| Tempo shift | second "The End Draws Near" drawn, an opponent crossing a CP threshold, Stage III reached | medium |
| Battle-shape surprise | the attacker committed two cards where the stance assumed one; a cloaked unit revealed | low–medium (battle clusters have their own tactician budget) |

Contingencies in the plan (§5.10) *subtract* from the score: a surprise the plan already answers
("if an enemy order lands on Tarsonis, cover it with our Build") is not a surprise. The context
builder feeds the strategist the belief model's list of likely enemy moves precisely so that the
common surprises are pre-answered and never need a wait.

**Graduated response.** The score selects one of four modes, each with a deadline; the reflex
answer is always computed first so there is a fallback the moment the deadline expires:

| Mode | When | What happens | Deadline (Hard tier defaults) |
|---|---|---|---|
| 0 — act | score below threshold, or a contingency matches | act from the plan or the matching contingency | tactician budget only |
| 1 — re-evaluate locally | medium score | the tactician re-runs the affected cluster with an enlarged budget; for Planning that is the phase simulation of §6.6 with the new token in the sample space (cover it, reinforce under it, ignore it) | 3–5 s |
| 2 — wait for a draft | high score | an `urgent` situation report with a *delta prompt* (what changed since the plan) goes to the strategist; the brain waits for the draft while the tactician prepares its own answer; the draft, if it arrives, adjusts the plan and the tactician's candidate ordering | 5–10 s |
| 3 — wait for a deep plan | very high score on a strategic cluster (home planet threatened in cycle 3–4; a doctrine exit condition just fired; a round-defining attack decision) | as mode 2 but waiting for the deep plan; the bot is visibly "thinking" | 20–45 s, rate-limited by the thinking clock |

Mechanical decisions never enter this table; a `ConfirmSupport` is never worth thinking about.

**Start thinking at the event, not at the turn.** The surprising event is public the moment it
happens — `OrderPlaced` carries the owner and the planet — so the scheduler fires the urgent
situation report *then*, not when our legal list arrives. In a six-player game there are several
placements between an opponent's and ours, and the think usually finishes before we are asked; in
a two-player game the wait on our turn is whatever remains of it. Blocking time is therefore
"deadline minus time already spent", not the whole deadline.

**The thinking clock.** Every seat has a budget of blocking time per round and per game (Hard:
60 s per round, 6 min per game by default; configurable per game as *fast / normal / deliberate*
when the humans create it). Modes 2 and 3 draw on it; when it is spent, only modes 0 and 1 remain
for the rest of the round. This is what keeps a Hard bot from turning a game into a wait, while
still letting it spend half a minute on the decision that matters — which is how humans play too.
The pacing profile's minimum think time (§5.2) is the floor; the thinking clock is the ceiling.

**Visibility.** The server has no turn timer and no presence channel today, so other players
cannot tell a thinking bot from a stalled one; within the deadlines above that is acceptable (a
human takes as long over a hard placement). A small per-seat "status" hint in the server's status
endpoint would let UIs show "Kerrigan is thinking…"; it is a nice-to-have that touches `server`
and both UIs and is not required for correctness.

**Worked example.** Two-player game, Planning, cycle 3 of 4. Our plan: Build on Chau Sara (home),
then Mobilize onto Tarsonis to take a conquest area. The opponent places a token on Chau Sara. The
detector "enemy order on a held planet" fires (high); no contingency covers Chau Sara because the
belief model rated an attack there unlikely. Mode 2: the scheduler sends an urgent delta report
("enemy token on Chau Sara, cycle 3, our remaining placements: 2; belief: 60 % Mobilize, 30 %
Build-bluff, 10 % Research-bluff") and the tactician simultaneously simulates the three answers —
cover the token with our Build (executes first, adds units), cover it with a Mobilize that pulls
the Tarsonis force home, or ignore it and keep the expansion — over sampled order types. Six
seconds later the draft arrives: keep the Build on Chau Sara but place it *now*, on top of the
enemy token, and downgrade the Tarsonis Mobilize to cycle 4. The tactician's numbers agree; the
router acts; the deep plan that follows on the opponents' time carries the revised expansion.
Without the wait the bot would have placed the Tarsonis Mobilize as planned and discovered the
problem when its home base fell.

### 5.12 Mid-level decisions: who owns "spread out or dig in"

Between "which order goes where" (strategic) and "which card to play in this skirmish" (tactical)
sits a class of decisions that need some planning but arise inside ordinary clusters: how to
distribute units over a planet's areas, whether to expand or consolidate this round, what unit mix
to build, which planet gets the next base, where workers go. No single layer owns them. The
architecture handles all of them with the same division of labour, and unit disposition is the
clearest example.

**The trade-off, in rules.** Control requires presence (`CORE-BG-030`). Conquest points are scored
per controlled area at Regrouping (`REGR-BG-110`), so a conquest area yields nothing unless a unit
or base stands in it. Resource cards come with a base on the planet for every friendly area
(`REGR-BG-070`), and the sole base-holder also gets every *empty* area (`REGR-BG-080`) — so on a
planet you hold alone, spreading onto resource areas buys nothing, while on a contested planet
every resource area needs a unit to be yours. A base is destroyed if an enemy unit stands in its
area at Regrouping (`REGR-BG-020`), and enemies can land directly from an adjacent planet unless an
Air Support module forbids it (`MOB-BG-040`, `MOD-BG-060`). A lone unit in a reachable area is a
free kill and an area handed over. Unit limits cap concentration (`UNIT-BG-010`), the attacker gets
two over the limit (`MOB-BG-090`), and skirmish count is the smaller side (`CBT-BG-050`), so
numbers matter more than a single strong unit.

**Who does what:**

| Layer | Its part of the decision |
|---|---|
| **Belief model** | The *threat map*: for each of our areas, the enemy force that can reach it this round (same-planet units, adjacent planets with an enemy transport on the connecting route, tokens in the stacks), and the reverse for enemy areas. Every other layer reads posture off this. |
| **Evaluator** | Where the trade-off is actually priced: control income (CP areas and, under the base rules above, resource areas) against threat-adjusted garrison strength per area, with a penalty for weakly held areas facing a real threat and a bonus for a garrisoned base area. Because tactician rollouts are scored at Regrouping, "spread and lose the lone Zergling" and "concentrate and forfeit two conquest points" are both *measured*, not guessed. |
| **Strategist / doctrine** | Sets the *intent* per planet for the round — `postures: [{planet, posture: CLAIM \| FORTRESS \| FORWARD \| BALANCED, mustHold: [areas]}]` in the plan (§5.6) — and the risk appetite that biases the evaluator. With no LLM, the doctrine supplies the posture: `TURTLE` defaults to `FORTRESS` at home, `CP_RACE` to `CLAIM` on conquest planets. This is the round-level "spread vs. dig in" answer. |
| **Tactician** | Produces the *actual disposition* inside each cluster that moves or places units — the Move Units step, unit placement in a Build order, retreat destinations, Defend-order area choice, setup starting forces, Event-card relocations. Its macro-action generator emits *dispositions* (assignments of units to areas) from a few posture templates parameterized by the threat map — claim-all, fortress, forward, balanced, and the plan's own posture — and evaluates them by determinized rollouts to Regrouping. It may deviate from the intended posture when the numbers say so; the deviation is reported to the strategist (§5.6). |
| **Reflex** | The rule-based default when there is no search budget (Easy tier, or a cluster the tactician timed out on): garrison the base area with at least `max(2, reachable enemy force)`, put one unit on each conquest area that faces no threat, never leave a single unit where two or more enemies can reach, keep the rest with the base. |

The same table applies, with different nouns, to the other mid-level decisions: the strategist or
doctrine states the intent (build priorities, expansion target, research path), the tactician
chooses the concrete action by simulation, the evaluator carries the trade-off, the reflex layer
has a sane default. What distinguishes a "mid-level" decision from a strategic one is simply that
it is resolved inside a cluster by the tactician rather than by a plan call — which also means it
never waits for the LLM (§5.11) unless the surprise score says the whole plan is stale.

### 5.13 The playbook: named plays as the unit of planning

Every competent player carries a repertoire of *procedures* that span several orders and both
halves of a round: to found a base on a new planet you place the Build **first** and the Mobilize
**on top of it**, so that at execution — which runs the stack top-down (`PLAN-BG-080`) — the units
arrive first and the Build's third sub-step then finds a friendly unit and no base and founds one
(`BLD-BG-020`/`060`); you build the transport the round *before* the assault (`BLD-BG-090`,
`MOB-BG-070`); you take a Research on a base planet before a fighting round because it draws three
Combat cards (`RCH-BG-040`). None of this is discoverable by search in the time a turn allows, and
an LLM asked for raw orders gets the stack order wrong often enough to matter. So the procedures
are **data**: a **playbook** of named plays, and the plan is expressed in plays, not orders. This is
hierarchical task-network planning in the small: plays are methods, the strategist or doctrine
selects them, the tactician grounds their parameters and checks their feasibility by simulation.

**A play** is a record with: preconditions (a predicate over the view and beliefs), parameters,
an *order pattern* (order types, planets and the relative placement constraints that make the
stack come out right), an *execution script* per order (which macro-actions to run when that
order is revealed), abort and adapt rules (what to do when an opponent covers the stack), success
criteria, resource and unit requirements, typical follow-ups, and the rule IDs it relies on. The
schema, on the play the question started from:

```yaml
play: EXPAND_FOUND_BASE
params: { target: planet, source: planet, force: unit-set }
preconditions:
  - no own base on target                      # BLD-BG-130
  - own units on target, or on source with a transport on the route   # MOB-BG-040, MOB-BG-070
  - target has an area with no enemy base and unit-limit room         # BLD-BG-140, UNIT-BG-010
  - resources for a base after this round's other purchases           # BLD-BG-120
orders:
  - { type: BUILD,    planet: target, place: EARLY, mustStayBelow: MOBILIZE_TARGET }
  - { type: MOBILIZE, planet: target, place: LATE,  id: MOBILIZE_TARGET }
execution:
  MOBILIZE_TARGET: disposition CLAIM on target, moving `force` in (transport if from source)
  BUILD: skip sub-step 1 (no base yet, BLD-BG-070); purchases if useful; found the base in the
         area with the most units, prefer a resource or conquest area
adapt:
  - stack covered by an enemy token above our Mobilize: keep (delay only) unless the belief model
    rates it a Mobilize into our landing area, then switch the Build to the Event-card option and
    re-plan the landing next round
  - Mobilize executed but the base is unaffordable when the Build reveals: build what is affordable
    or take the Event-card option
success: own base on target at Regrouping
followUps: [ECONOMY_TURN on target, REINFORCE target]
rules: [PLAN-BG-080, BLD-BG-020, BLD-BG-060, BLD-BG-070, BLD-BG-120, BLD-BG-130, BLD-BG-140, MOB-BG-040, MOB-BG-070]
```

**The initial playbook** (base game, with Brood War additions marked):

| Play | Order pattern | Key preconditions and rules | What the play encodes |
|---|---|---|---|
| `EXPAND_FOUND_BASE` | Build early, Mobilize late, same planet | above | the stack order that makes "arrive, then found" work |
| `EXPAND_WITH_FRESH_UNITS` | Build on a base planet (units into the areas facing the route), Mobilize next round | `BLD-BG-110`, transport on route | a two-round expansion when nothing is in reach yet |
| `REINFORCE` | Mobilize on the threatened planet (or Build on a base planet placing units into the threatened area) | `BLD-BG-110` lets a Build place units in any friendly or empty area | answering a threat without a battle |
| `FORTIFY` (BW) | Defend order face-up in the Planning phase → guard token; Air Support / Defensive module via Build | `DEF-BW-*`, `MOD-BG-060`, `MOD-BW-120`; one Defend per phase, cannot be an Event-card draw | the expansion's cheap insurance |
| `ASSAULT` | (round N−1) Build transports on the route and Research for cards; (round N) Mobilize late on the target planet, on top of the enemy's stack if possible | `MOB-BG-060` one enemy area per Mobilize, `MOB-BG-090` +2, `BTL-BG-040` attacker draws 3, `SPO-BG-070`/`080` special Mobilize | the multi-round setup a good attack needs |
| `STAGE_THEN_STRIKE` | Mobilize onto an empty area of the target planet this round, attack from inside next round | `MOB-BG-050` (all moved units end on the active planet) | massing beyond a single transport hop |
| `BLOCK` | our order placed late on top of an opponent's stack where we have presence or adjacency | `PLAN-BG-040`, `PLAN-BG-080`, `EXEC-BG-070` | delay and obstruction (§6.6); Build if we have a base there, else an accepted Event-card draw |
| `BLUFF_THREAT` | a cheap order on an enemy planet we could reach | `RCH-BG-010` makes a Research there an Event-card draw | a signal that costs an order and nothing else |
| `TECH_UP` | Research on a base planet; the Build that uses the unlocked unit next round | `RCH-BG-020`, `BLG-BG-030`/`040` level order, `BLG-BG-070` tech-required units | the two-round tech-then-build cadence |
| `ECONOMY_TURN` | Build: workers first (they return at Regrouping), a base upgrade, a Supply/R&D module | `BLD-BG-080`, `REGR-BG-100`, `MOD-BG-020` | worker timing |
| `DENY_RESOURCES` | force-mine a card we are about to lose | `RES-BG-070`…`100`, the threat map | scorched earth on the right round |
| `EVACUATE` | transport on the route first, then the retreat has somewhere to go | `BTL-BG-300`/`310` | not losing an army to a missing transport |
| `EVENT_TEMPO` | prefer the Event-card option when leading late, to run the deck down | `EXEC-BG-050`, `WIN-BG-070` | ending the game on your terms |
| `SETUP_OPENING` (per faction) | planet placement, base placement, z-axis, starting forces | `GAL-*` | the opening book |
| battle plays | pairing templates (match targeting, protect Assist units), card commitment policies (lead with deck play when the hand is weak, reinforcement only with an icon match), splash and cloak procedures, retreat choice | `CBT-*`, `BTL-*`, `KEY-*` | the tactician's candidate generators for battle clusters |

**How each layer uses it:**

- **Strategist**: the `RoundPlan` is `plays: [{play, params, priority}]` plus free-form intent;
  `orders[]` is *derived* by compiling the plays' order patterns into concrete placements per cycle.
  The model chooses among named plays it has read the descriptions of (the playbook is part of the
  static prefix, §5.6.2), which is far more robust than asking it for order types and stack
  positions, and its deviations are reported in the same vocabulary ("`EXPAND_FOUND_BASE` Tarsonis
  aborted: no transport on route r2").
- **Doctrine / reflex order planner**: a doctrine is, concretely, a priority ordering over plays
  plus the posture defaults of §5.12; without an LLM the planner picks the highest-priority
  feasible plays until four orders are placed. This is what makes the A1 reflex bot competent
  rather than merely legal.
- **Tactician**: a play is a round-spanning macro-action; feasibility and value are checked by the
  Planning-phase simulation of §6.6 with the play's order pattern instantiated against sampled
  opponent placements — which is also how conflicts between plays (two plays wanting the same
  cycle slot, resource double-booking) are resolved.
- **Router**: every placed order carries the *play instance* it belongs to, so when the order is
  revealed the router knows which execution script to run and which adapt rule applies if the
  board changed since placement. Play instances live in the journal and are how a game replay
  explains itself.
- **Arena**: each play has position tests ("given these resources and units, `EXPAND_FOUND_BASE`
  to Tarsonis ends the round with a base there") and the doctrine matrix measures which plays win
  at which tier, which is the feedback loop for adding and retiring plays.

Plays are the part of the system that most rewards a strong human player's input, and adding one
is a data change with a test, not a code path.

---

## 6. Game- and engine-specific handling worth calling out

### 6.1 Payments

`legal-commands` offers one canonical payment per price (permanent resources first, force mining
only as a last resort, both prices for a special Build order's discount —
`rulesEngine/docs/api-reference.md` §3.4). The bot uses it verbatim except in two cases decided by
the evaluator: spend
from a resource card that the threat map says will be lost at Regrouping anyway (and force-mine it
to deny the opponent, `RES-BG-070`), and keep gas cards for a planned gas-heavy purchase later in
the round. A `PaymentPlanner` composes the `Payment` map from the view's resource cards and worker
pool the same way `ui-console`'s `buildPaymentOptions` does, and `reduce` remains the validator.

### 6.2 Combinatorial lists

Three lists are never scanned linearly: `PlaceStartingForces` (area assignments; generate by
intent), `PlayEventCard` resolutions (one canonical resolution per candidate is offered, the space
can reach thousands; construct the resolution from the intended choice with the same builders the
console's `resolutionEditor` uses), and skirmish pairing (`PairSkirmish` is incremental by design;
the tactician chooses a pairing, then issues the pair commands in sequence).

### 6.3 Drift

`rulesEngine/docs/data/wire-manifest.json` is generated by the engine and lists every command,
redacted event and rejection kind with field order. The AI repo runs the same diff the console
runs, in CI, against the pinned engine revision; a new kind fails the build so it gets a router
entry and a reflex default before the bot meets it in production. At runtime an unknown kind takes
the "drift" row of §5.3.

### 6.4 Stalls

Appendix B documents states where `legalCommands` is empty for every seat although the game is not
over. A bot cannot fix these, but it must (a) not spin, (b) report them with the frame, and (c) the
arena must treat them as engine defects to file. The manager's status relay would show such a game
as "waiting" forever; a `bot_stalled` metric is the operational signal.

### 6.5 Technology and Combat cards: valuation

What the engine gives us: every Combat and Technology card is a `CardDef` with printed values,
matching unit icons, the printed text verbatim (`cardText`) and a typed ability list the engine
resolves through its hook system; Technology cards bundle by `techName` (buy one, get all copies,
`RCH-BG-050`), cost resources, and either join the Combat deck or sit in the play area as a
permanent effect (`TechnologyOutcome`); some unlock tech-required units (Guardian, Archon,
`BLG-BG-070`) or, under Brood War, installations. A purchase happens in a Research order's third
step and reshuffles the deck (`RCH-BG-020`/`070`). Every player's technology deck and play-area
technologies are public in the view; hands and draw piles are not.

Three layers value them, matching the rest of the design:

- **Reflex**: per-doctrine priority lists (an `AIR_SUPERIORITY` Terran buys Wraith/Battlecruiser
  techs before Siege Mode), gated by affordability and by the buildings that unlock the units the
  tech serves.
- **Tactician — a tech value table computed by simulation.** Because the engine resolves battles
  with any deck, the marginal value of a technology is measurable: for faction F against opponent
  composition C, run a few hundred determinized battles with and without the tech's cards in the
  deck (and with the tech-required unit available where relevant) and record the change in win
  rate and expected losses. Computed offline in the arena per engine version and stored as data;
  at runtime a lookup plus adjustments for the actual opponent (they field flyers → anti-air techs
  rise; they show a Cloaking tech in their play area → Detector units and techs rise; the belief
  model knows their remaining technology deck, which is public). Play-area techs whose value is
  not combat (extra draws, hand limit, order effects) are valued by the evaluator's economy and
  tempo terms instead.
- **Strategist**: reads the card texts and the value table and chooses the tech *path* within the
  doctrine — which is where "read the card and reason about it" genuinely beats a table, e.g. a
  Brood War technology that changes what an installation can do.

Combat cards use the same simulation logic at play time (§5.4) and a *hand quality* metric in the
evaluator (best major value per unit type present, reinforcement coverage, splash and cancel
availability). The Special Research option that moves a Technology card straight to hand
(`SPO-BG-110`) is a tactical choice the tactician makes by comparing the card's immediate value in
the expected next battle with the deck's average.

### 6.6 The order-stack game: delay, obstruction, bluffing, sequencing

The Planning phase is where this game is won by reading and deceiving, and the mechanics are
cheap to model exactly:

- **Delay.** Covering an opponent's token means theirs executes only after ours on that planet
  (`PLAN-BG-080`, `EXEC-BG-020`). Value = how much that opponent loses by acting later (a Mobilize
  that would have hit before our Build completes; a Build that now happens after our attack) minus
  the cost of spending one of our four orders there — which is low if we have a real use on that
  planet and high if the token will only ever become an Event-card draw.
- **Obstruction.** If *all* of a player's orders are covered they lose their turn to an Event
  card (`EXEC-BG-070`). Rare with four orders each, but in a two-player game the first player's
  early placements are exactly the ones that get covered (the rulebook's own tip), and a
  `DENIAL` doctrine actively hunts it.
- **Bluff and signal.** Faces are hidden, backs are public (`PLAN-BG-060`). A token on an enemy
  planet is a credible threat only if the owner has units in reach; a Research token there can
  never execute without a base (`RCH-BG-010`) and becomes an Event-card draw — a cheap bluff that
  still costs an order. Under Brood War, Defend orders are face-up and never stack
  (`PLAN-BW-055`) and a controlled strategic area makes every order there special
  (`SPO-BW-037`), which changes the arithmetic on those planets.
- **Sequencing.** Cycle order is the lever: what is placed in cycle 4 executes first and cannot
  be covered; what is placed in cycle 1 is the bottom of every stack it joins. Our own stacks read
  bottom-up as a plan (Build below Mobilize to move and then build; Research last).

How the layers play it:

- **Belief model**: `P(type | owner, planet context, cycle, round)` priors from the arena and
  human journals, updated by reveals; an *exposure* estimate for each of our planned placements
  (how likely an opponent still to place will cover it); an *obstruction risk* number per opponent
  and for us.
- **Reflex order planner**: scores each legal `PlaceOrder` by intended use, blocking value,
  exposure, and the doctrine's order mix; places uncontested orders early and contested ones late;
  never places Research where no base exists unless the profile says bluff.
- **Tactician**: the Planning phase is a small game of its own and it is simulated as one — for
  each of our candidate four-order plans, sample the opponents' remaining placements from the
  priors (a determinization over face-down orders), play the Execution phase out with the reflex
  policies and score at Regrouping. This measures delay and obstruction effects directly rather
  than estimating them, and it is cheap: an Execution phase is 20–40 commands.
- **Strategist**: the plan's `orders[].stackPreference` and `purpose` carry blocking intents
  ("cover `player2`'s stack on Tarsonis with our Build; we have a base there so it is not wasted")
  and the belief digest shows it the stacks as a human would read them; the `DENIAL` doctrine
  makes stack play the plan's centre.

---

## 7. Implementation and deployment

### 7.1 Language and build

**The brain is a Java 24 Gradle project** in this repository, structured as modules:

```
ai/
  brain/        seat client, router, reflex policies, belief model, evaluator, journal  (no LLM dep)
  playbook/     plays as data + compiler to order placements and execution scripts + position tests (depends on brain)
  tactician/    determinizer, macro-action generators, flat MC + ISMCTS, budgets       (depends on brain, engine)
  strategist/   Strategist port + Claude adapter, context builder, generated static prefix,
                knowledge/ (strategy guide), plan schemas, scheduler, recorder/replayer  (depends on brain, tactician)
  sim/          engine embedding, Bootstrap-equivalent state construction, arena runner (depends on engine, server codec)
  brain-app/    main for the brain container: config from env, seat wiring, /healthz, metrics (depends on brain, tactician, sim)
  strategist-app/ main for the strategist container: the §7.5 API server, scheduler, adapters (depends on strategist)
  api/          the brain ↔ strategist JSON schemas (SituationReport, Plan) shared by both apps
  charts/       sc-ai-bot: one Helm release per AI seat, published on every tag
  deploy/       two Dockerfiles' notes, the release pipeline, cluster prerequisites, quota, operations
  tools/        spikes (autoplay, bench) and analysis scripts
  docs/         this document, plan records per milestone
```

Why Java rather than Kotlin or Go:

- The engine is Java records + sealed interfaces + pattern-matching `switch`; the reflex policies
  and the router are *exhaustive switches over `Command`/`Frame`/`Event`*, and the compiler's
  exhaustiveness check is the drift alarm inside the process. Kotlin would work (same SDK, same
  build) and is a legitimate team-preference choice; it buys concision, not capability.
- Go cannot link the engine. A Go brain would need either a JVM sidecar exposing `reduce`/
  `legalCommands` over gRPC (a round-trip per rollout step, killing the 0.1 ms `reduce` advantage
  unless whole playouts are pushed to the JVM side — at which point the search *is* on the JVM) or
  a second implementation of the rules (352 IDs, 101 commands, doubling with every gap-fix). Neither
  is worth what Go would give the brain. Go is the right choice *if* a Kubernetes operator or a
  fleet controller is built in v2 (§7.3); nothing in v1 needs one.

**Engine linkage**: the same composite-build trick as `server/settings.gradle.kts` (walk up to a
sibling `rulesEngine` checkout; substitute the `sc-boardgame:engine` coordinate) with an
`.engine-ref` file the CI pipeline reads, **pinned to the same revision as the server the bot will
play against** — the wire manifest check makes a mismatch a build failure rather than a runtime
surprise. The cleaner long-term fix is the one the server's settings file already names: give the
engine a `group`/`version` and publish it to the Gitea/Harbor Maven registry so both consumers pin
coordinates.

**JSON codec**: the AI needs exactly what `scboardgame.server.codec` already does
(`CommandCodec`, `IdCodec`, `OutboundJson`, `RulesetCodec`; Jackson + engine only). Preferred: split
that package into a small `server-codec` module the server and the AI both depend on. Fallback:
depend on the server project through the same composite build and import only `codec` (a contract
test forbids anything else, mirroring the server's own "facade only" rule toward the engine).

### 7.2 Container and Kubernetes — one pod per AI seat

One AI seat is one Helm release of this repository's own `charts/sc-ai-bot`, installed by the
manager as an Argo CD `Application` named `game-<shortId>-bot-<player>` beside the game's own
`sc-game-server` release. (This proposal originally put the bots in the *game server's* chart, as a
`bots:` values block. The seam moved one step out during implementation, and the reasons are the
three bullets under "Why a release per seat" below.) The values, in full:

```yaml
seat:
  gameId: 9f3c1a2b-4d5e-6f70-8192-a3b4c5d6e7f8
  player: player2
  tier: hard          # easy | medium | hard | commander — only `hard` adds the strategist container
  profile: random     # `random`, or a DOCTRINE:TEMPERAMENT pick from §5.8
  seed: "4242"        # the game's, so the bot's choices replay with the game
game:
  url: http://game-9f3c1a2b-sc-game-server.sc-games.svc:7070   # the game's Service; no Route, no CORS
tokens:
  existingSecret: game-9f3c1a2b-tokens        # the SAME Secret the game server reads
strategist:                                   # only read on a `hard` seat
  llm: { existingSecret: game-9f3c1a2b-bot-player2-llm, apiKeyKey: ANTHROPIC_API_KEY }
  models: { deep: claude-opus-5 }
  tokenCap: 2000000
# image.tag defaults to the chart's appVersion, which the release pipeline stamps with the images
# built beside it — which is why a caller picks a CHART version and never an image tag.
```

The release renders one `Deployment` (`replicas: 1`, `Recreate`) with:

- a **`brain`** container — env `SC_BASE` (the game's in-cluster `Service`, so no Route and no CORS
  are involved), `SC_SEAT`, `SC_GAME_ID`, `SC_TIER`, `SC_PROFILE`, `SC_SEED`,
  `SC_STRATEGIST_URL=http://localhost:8090` on a `hard` seat, the seat token read from the same
  `tokens.existingSecret` the server reads (`SCBG_SEAT_TOKENS` carries every seat's token; the
  brain extracts its own entry and holds nothing else), and an `emptyDir` for the journal;
- a **`strategist`** container **only on `hard`** — env `ANTHROPIC_API_KEY` from a Secret named by
  the values (never a value), the models and the cost cap, the knowledge base baked into the image.
  `commander` is a deeper search at the same cost as `medium` and runs no strategist;
- a `ServiceAccount` with no API token, and a `Service` so `/metrics` can be scraped;
- an egress-only `NetworkPolicy`: the game's own pods on 7070, DNS on 53 and 5353, and — for a
  `claude` strategist seat — 443 outside the private ranges. A policy selects pods rather than
  containers, so the brain of a hard seat shares that last allowance; it holds no credential;
- readiness on the brain's `/healthz` ("connected to the game, last event age below threshold"),
  and deliberately no liveness probe: `/healthz` goes 503 after 90 s of silence, which a slow
  *human* turn also produces.

Why this shape:

- **On demand by construction.** The bot exists exactly as long as its `Application` does, and the
  manager deletes a game's bots with the game.
- **Additive.** A bot is added to or removed from a *running* game by creating or deleting one
  `Application`: Argo syncs one `Deployment` and the game server pod is never restarted. A sidecar
  would need a `Recreate` of the game pod.
- **Isolated.** Hidden information is separated by process and pod, resource limits and logs are
  per seat, and a crash of one bot does not touch the game or the other bots. The brain
  re-bootstraps from `/api/view` on restart; tokens are injected so they survive.
- **Tier-shaped.** The strategist container's presence is decided per seat by the tier; an Easy
  bot is one small container.

**Why a release per seat, rather than the game chart's `bots:` list.** Adding a bot must not
re-render the values on the pod holding a live game — a mistake in that render lands on the game
itself. Seats are versioned independently, so an owner can pick the AI version per seat and compare
two releases inside one game; a bundled list forces one version on every bot and couples it to the
*server's* chart version. And teardown becomes a delete whose cascade finalizer takes the
`Deployment` with it, rather than a diff.

**Resource math.** Requests per hard seat ≈ 150m CPU / 576 Mi, limits 3 CPU / 1.25 Gi; a seat
without a strategist is 100m / 384 Mi. Against the current `sc-games` quota (requests 2500m CPU /
32 Gi, 115 pods — sized for 100 game servers at 20m/256Mi) the binding constraint is
**`requests.cpu`, not pods**: one hard seat reserves as much as seven game servers. The honest
options are in `deploy/README.md`. JVM sizing: `-XX:+UseSerialGC`, a 256–384 Mi heap, and a
`-XX:ActiveProcessorCount` matched to the limit so the tactician's parallel rollouts use the burst.

**Alternative kept in reserve: sidecar in the game pod.** One `brain` container in the game
server's pod hosting all AI seats of that game over `localhost`. Cheapest (one JVM per game, no
extra pods, no `Service` hop) and adequate for a first playable version; it gives up per-seat
isolation, per-seat limits and additive bots. If the pod quota is the binding constraint, ship this
first — the brain's seat-hosting code is the same either way (it must support several seats for
the arena anyway), only the `Deployment` templates differ.

Changes outside this repo: **`server`** — none. The bot chart lives here and reads the game's
Service and token Secret by name, so the game server's chart is untouched, which is the second
benefit of the seam moving. **`manager`** — `POST /api/sessions` accepts
`seats[].controller: HUMAN | AI` with `tier`, an optional `profile`, an optional `version` and an
optional `llmApiKey`; `game_seat` gains those columns (append-only migrations); the seat's
`Application` is created and deleted per seat; `claim`/`reveal` refuse AI seats; the browser lists
them as taken by "AI · Hard". No change to join, invite links or hotseat.

### 7.3 v2 options: shared strategist, simulation pool, fleet — and where Go fits

Because the strategist holds no per-decision state, it is the first thing to pool: one
`ai-strategist` `Deployment` per cluster (HPA on request rate) serving every brain over the same
API (§7.5) with a bearer token per game, a per-game cost ledger, and prompt caching shared across
seats of the same faction. Brains stay per seat. The second candidate is a *simulation pool*: the
tactician's search is a pure function of `(view, beliefs, candidates, budget)`, so a shared
service of JVMs could absorb the CPU bursts of many mostly-idle seats — worth it only if per-seat
JVMs turn out to sit idle most of the time, which the metrics of §7.4 will show. The last step is
the full *fleet*: brains hosted many-per-process, assignments in Postgres, the manager calling
`POST /fleet/assignments {gameId, baseUrl, seat, tokenRef, tier}`, which also gives late join and
human-seat replacement without touching the game's `Application`.

| | Per-seat pods (v1) | Sidecar | Shared strategist | Simulation pool | Fleet |
|---|---|---|---|---|---|
| Lifecycle | chart templates, free | pod lifecycle, free | one long-lived Deployment | one long-lived Deployment | assignment table + reconciler |
| Memory | one JVM per seat | one JVM per game | −1 container per Hard seat | brains shrink to clients | one JVM per ~10–20 seats |
| Isolation | pod per seat | in-process guard | unchanged | search state leaves the pod | in-process guard |
| Add a bot to a running game | update `Application` values | restart game pod | — | — | API call |
| Failure blast radius | one seat | one game | all Hard seats' plans (brains keep playing) | all searches (brains fall back to reflex) | many games |

A Go implementation of the fleet controller or an `AIPlayer` CRD operator is the idiomatic
Kubernetes choice and keeps the JVM brain a plain worker behind it; the brain itself stays on the
JVM for the reasons in §7.1. Do not build any v2 piece until v1 has run real games — every v2
option is a strict superset of v1's containers.

### 7.4 Observability and operations

Metrics per seat: decisions by class and provider, tactician samples/sec and budget utilisation,
strategist calls/latency/tokens/cost, `422` count (must be 0), `bot_stalled`, time-to-decision
histograms. Logs: the journal in structured form. A `/healthz` that reports "connected to game,
last event age" so the pod's readiness reflects the SSE connection. Cost caps are enforced in the
strategist client, per game, from config.

### 7.5 Internal API: brain ↔ strategist

The only API inside a bot pod. It is asynchronous by design (§5.10): the brain *posts situations*
whenever the scheduler decides a plan is worth computing, and the strategist *posts plans* back
when they are ready. By default neither call blocks a game decision; when the surprise score of §5.11 justifies a wait, the brain marks the situation `urgent` and long-polls for that specific plan up to its deadline.

| Endpoint | Direction | Body | Semantics |
|---|---|---|---|
| `POST /v1/situations` | brain → strategist | `SituationReport{seat, seq, callKind: draft \| deep \| stance \| reflection, phase, board (rendered text), panels, hand, eventCardsHeld, beliefs, candidates[], profile, lastPlan, deviations[], budget, priority: background \| urgent, deadlineMs, delta (what changed since lastPlan, for urgent reports)}` | `202 Accepted`; idempotent on `(seat, seq, callKind)`; a newer situation for the same seat and kind cancels an older in-flight one; an `urgent` report pre-empts `background` work for that seat |
| `POST /v1/plans` | strategist → brain | `Plan{seat, basedOnSeq, callKind, assumptions, plan (the §5.6 schema), usage, providerRequestId}` | the brain validates against the current view and stores it in the plan cache; `409` if the seat is unknown |
| `GET /v1/plans/wait?seat=&seq=&callKind=&timeoutMs=` | brain → strategist | — | long-poll for one specific plan; returns it as soon as it exists or `404` with the reason there is none — the blocking primitive of §5.11 |
| `GET /v1/plans/latest?seat=` | brain → strategist (fallback) | — | for a brain that restarted and lost its cache |
| `GET /healthz`, `GET /metrics` | both | — | liveness and Prometheus metrics |

Three properties keep it small:

- **The plan schema is the API schema.** The JSON schema handed to the model for structured output
  is the same one that validates `POST /v1/plans`; it lives once, in this repository, versioned,
  and the wire manifest check covers the ids it may reference.
- **The strategist never sees engine types.** Everything it needs arrives rendered (board text,
  card texts, scored candidates) in the situation report, which is what makes the container
  language-agnostic and testable with recorded reports. The `RecordedStrategist` and
  `NullStrategist` of §5.6.1 are simply alternative implementations of this API (or its absence).
- **Inside a pod, no auth; across pods, a bearer token per game.** The v1 topology is
  `localhost`; the shared-strategist option of §7.3 adds a token and a `seat` namespace prefix
  without changing the shapes.

**Why not one container per process for the tactician too?** The tactician, evaluator, belief
model and router are one call graph over the engine's immutable `GameState` records: a search
evaluates leaves thousands of times per decision, and the belief model's sample space is an input
to every rollout. Putting a process boundary there means serializing a determinized `GameState`
(tens of KB) per evaluation or per rollout batch, adds nothing to hidden-information isolation
(they are the same seat), and doubles the deployable surface. The right seam is where the data
already changes form — rendered text and scored candidates going to the LLM — and where the
runtime genuinely differs — a JVM search loop versus an HTTP client to a model provider. If a
simulation pool (§7.3) ever makes sense, the tactician's `(view, beliefs, candidates, budget) →
scores` contract is what gets exposed, and that is a batch call, not a per-leaf one.

---

## 8. Milestones

Each milestone ends with the arena ladder updated and a plan record under `docs/plans/`.

| # | Milestone | Deliverable | Acceptance |
|---|---|---|---|
| A0 | **Spikes** (done, `tools/`) | HTTP autoplay on `sc-console/core`; in-process random self-play benchmark against `Bootstrap` | Numbers in Appendix A; stalls in Appendix B filed against `rulesEngine` |
| A1 | **Legal, complete reflex bot** | `brain` with router + reflex policy for every command kind, both rulesets, seat client, journal; the core playbook (`EXPAND_FOUND_BASE`, `REINFORCE`, `ASSAULT`, `BLOCK`, `TECH_UP`, `ECONOMY_TURN`, `EVACUATE`, a setup opening per faction — §5.13) with its position tests; `sim` arena runs bot-vs-bot in process | 1 000 arena games, 0 rejections, 0 non-engine stalls; a whole game over HTTP vs. a human in `ui-console`; beats the random policy > 95 % |
| A2 | **Evaluator, profiles, tuned reflex** | evaluator with per-faction weights; policy profiles (doctrines, temperaments, temperatures, mid-game switching); payment planner; opening book per doctrine; arena tuning loop and the doctrine × faction matrix | beats A1 > 65 %; average game length within human norms; no profile degenerate in the matrix |
| A3 | **Tactician: battles** | determinizer, belief model (cards), ISMCTS for card placement, flat MC for arrangement/support/retreat | beats A2 > 65 % in 2-player; battle-outcome regression suite from journaled positions |
| A4 | **Tactician: movement, build, research, planning** | macro-action generators, flat MC over determinizations to end of round, order priors and the Planning-phase simulation (§6.6), the tech value table (§6.5) | beats A3 > 60 %; 6-player arena games stable; the value table reproduces known-good tech paths |
| A5 | **Strategist** | the `Strategist` port and Claude adapter (§5.6.1), the context builder with the generated static prefix and pre-evaluated candidates (§5.6.2), the strategy knowledge base (§5.6.3), plan schema with contingencies, the asynchronous scheduler and plan cache (§5.10), draft/deep refinement, deviation feedback, reflection memo, recorder/replayer, cost caps | Hard beats Medium > 55 % *and* human raters prefer its play (plausibility survey); plan-deviation rate < 30 %; p95 reaction time of a Hard bot equal to Medium's on routine decisions, surprise decisions inside the thinking clock, and the worked example of §5.11 reproduced as a position test |
| A6 | **Deployment** | brain and strategist images, the `sc-ai-bot` chart (one release per seat, §7.2), the pod-internal API (§7.5), manager seat kinds and UI, quota change, CI wire-manifest gate, metrics | a game with two AI seats created from the manager plays to completion on the cluster; a third bot added to the running game joins without a server restart; teardown leaves nothing behind |
| A7 | **Commander tier & polish** | order priors from human journals, personalities, commander's log in the UI, pacing | player feedback |
| A8 | (optional) **Self-play learning** | value network on the arena's data as an evaluator replacement | only if A4's tactician is CPU-bound in practice |

A1 is the milestone that makes the game *shippable* with bots; everything after raises the
ceiling. A5 can be developed in parallel with A3/A4 once A2's evaluator exists, because the plan
contract of §5.6 is defined against the evaluator, not against the tactician.

---

## 9. Risks and open questions

**Risks.** Engine gaps stall bot games (Appendix B) — mitigated by the watchdog and by the arena as
a fuzzer, but the fixes live in `rulesEngine`. `legalCommands` cost bounds search depth — the
constructed-move rollout policy sidesteps it; an engine-side cheaper generator would help further.
Six-player games multiply hidden information and shrink search signal — the evaluator carries most
of the load there. LLM cost per game is real money; caps and the tier ladder keep it opt-in. A JVM per
AI seat pushes on the namespace quota, pod count first (§7.2); the sidecar variant is the escape
hatch. Every card added to the engine needs an
evaluator opinion (a reflex default exists, so the bot stays legal, only weaker).

**Open questions for the owner.**

1. Sidecar (v1) is proposed; is late-join/replacement of a human seat by a bot a v1 requirement?
   If yes, the fleet model moves forward.
2. LLM budget per game and whether Hard is on by default or a paid/opt-in tier.
3. Should AI seats be visible as AI to other players (proposed: yes, always)?
4. Publish `rulesEngine` as a Maven artifact now (two consumers, soon three), or keep the sibling-
   checkout composite build?
5. Do you want the bot's "commander's log" surfaced in `ui-browser`? It changes nothing in the
   architecture but it is the feature that makes the LLM layer visible to players.

---

## Appendix A — measurements from the play-throughs

All numbers from the spikes in [`tools/`](../tools), run on 2026-09-05 against `rulesEngine`
`bc42b36` with the server built from the sibling checkout (JDK 24). Random-policy play with light
heuristics (`tools/autoplay/autoplay.mjs`, seeds 7/11/21) over HTTP against `server` on
`localhost:7070`:

| Game | Ruleset | Rounds | Commands | Battles | Legal list p50 / p90 / max | Ended by | Wall clock |
|---|---|---|---|---|---|---|---|
| 1 (seed 7) | base | 7 | 333 | 2 | 12 / 23 / 660 | elimination (random self-destruction) | 4.1 s |
| 2 (seed 11) | base | 7 | 245 | 0 | 9 / 15 / 2 385 | End-game Victory, 15–12 CP | 3.0 s |
| 3 (seed 21, aggressive) | base | 5 | 214 | 2 | 9 / 13 / 360 | End-game Victory, 11–1 CP | 3.3 s |
| 4 (seed 5) | Brood War | 1 | 62 | 0 | 6 / 20 / 29 | **stalled** in Regrouping (Appendix B-1) | 1.7 s |

Per-phase legal-list sizes (base game, seeds 7 and 11): Setup p50 6–10, max 660/2 385
(`PlaceStartingForces`); Planning p50 9–12, max 24; Execution p50 11, max 34; Regrouping p50 3, max
234 (`PlayEventCard` resolutions). Command mix across the three base games: `PlaceOrder`/
`RevealOrder` 2 × 40–56, `ExecuteOrder` 30–42, `TakeEventCardOption` 10–19, `PassMobilizeStep`
12–19, `PassBuildStep` 2–23, `PlayEventCard` 8–11, build/purchase commands 0–25, battle commands
0–20. `status.round` stayed at 1 throughout (the engine carries `round` for `SCEN-BW-050` only;
rounds were counted from `PlanningPhaseBegan` events).

Observed battle sequence (game 3): `PassMobilizeStep` → `OrderTokenPlacedInBattle` → start-of-battle
abilities (attacker `PassStartOfBattleAbilities`, defender `UseEventCardStartOfBattleAbility`) →
`CombatCardsDrawn` ×2 → `PairSkirmish` → `ConfirmArrangement` → attacker `ConfirmSupport` → defender
`AssignSupport`, `ConfirmSupport` → attacker `PlaceCombatCardFromDeck`, `ConfirmCardPlacement` →
defender `PlaceStandardCard`, `ConfirmCardPlacement` → `ResolveSkirmish` → `SkirmishCardsRevealed`,
`UnitDestroyed` ×2, `SplashTriggerCredited`, `SkirmishResolved`, `BattleConcluded`. Thirteen commands
for a one-skirmish battle.

In-process (`tools/bench/Bench.java`, uniform random over offered commands minus self-destruction
and undo kinds, single thread, JDK 24, warm):

| Run | Games finished | Commands | `reduce` avg | `legalCommands` avg (size) | Whole-game time |
|---|---|---|---|---|---|
| base, 10 games | 7 of 10 (3 stalled) | 1 509 | 58 µs | 2.6 ms (10.2) | ≈ 0.6 s/game |
| Brood War, 5 games | 0 of 5 (all stalled) | 301 | 107 µs | 2.2 ms (15.0) | — |

Wire sizes: `GET /api/view` 7–8 KB early game; `GET /api/catalog` 435 KB (`schemaVersion` 65);
the console's text board for a 4-planet Brood War galaxy: 33 lines.

## Appendix B — engine gaps surfaced by random play

Reported here because the AI's arena will hit them constantly; they belong to `rulesEngine`.
Evidence is the frame dump at the stall; root causes are stated only where the code was read.

1. **Regrouping installation decision is never offered.** Brood War, HTTP game 4: after Stage II
   Leadership resolution, `RegroupingFrame.pendingInstallationDecision = {player2, cerebrate_token}`
   and both seats' `legal-commands` are empty. `LegalCommandGenerator.legalPlaceInstallations`
   (`rulesEngine/src/main/java/engine/LegalCommandGenerator.java:322`) only inspects
   `Frame.SetupFrame.pendingInstallationDecision`, so the `Command.PlaceInstallation` that BW10.9's
   Cerebrate Doggath needs in Regrouping is never generated, and the server validates commands
   against `legalCommands`, so the game cannot proceed.
2. **Base game stall at `RegroupingFrame[step=PLAY_EVENT_CARDS]`** with nothing pending (in-process
   seeds 1000 and 1001): one player holds 3–4 `Revealed` Event cards (e.g. ids 55, 67, 68, 69) and
   neither `PlayEventCard` nor `DeclineEventCards` is offered to anyone. Not diagnosed; reproducible
   with `Bench 2`.
3. **Brood War Stage III Leadership choice with no cards**: `pendingLeadershipChoice{stage=III,
   awaiting=[both]}` and no `ChooseLeadershipCard` offered — consistent with Stage III Leadership
   cards being a later milestone (`CLAUDE.md`), but a game that reaches Stage III is then
   unplayable rather than skipping the step.
4. **Brood War Setup stalls at `PLACE_STARTING_FORCES`**: once with nothing pending (seed 1001) and
   once with `pendingInstallationDecision{player2, warp_gate_token}` and no legal placement and no
   decline (seed 1003). The first resembles the already-fixed "no legal commands for anyone during
   PLACE_STARTING_FORCES under Brood War" (`rulesEngine` `4150b57`) under a different roster/seed.

## Appendix C — references

Techniques:

- Cowling, Powley, Whitehouse, *Information Set Monte Carlo Tree Search*, IEEE TCIAIG 2012 —
  [PDF](https://eprints.whiterose.ac.uk/id/eprint/75048/1/CowlingPowleyWhitehouse2012.pdf);
  Whitehouse, *Monte Carlo Tree Search for games with Hidden Information and Uncertainty*, PhD
  thesis, York 2014 — [link](https://etheses.whiterose.ac.uk/8117/); Powley, Whitehouse, Cowling,
  *Determinization and ISMCTS for Dou Di Zhu*, CIG 2011 —
  [IEEE](https://ieeexplore.ieee.org/document/6031993/).
- Meta FAIR, *Human-level play in the game of Diplomacy by combining language models with strategic
  reasoning* (Cicero), Science 2022 — [Science](https://www.science.org/doi/10.1126/science.ade9097),
  [code](https://github.com/facebookresearch/diplomacy_cicero).
- Schultz et al., *Mastering Board Games by External and Internal Planning with Language Models*,
  2024 — [arXiv 2412.12119](https://arxiv.org/html/2412.12119); *Monte Carlo Planning with Large
  Language Model for Text-Based Game Agents* (MC-DML), 2025 — [arXiv 2504.16855](https://arxiv.org/abs/2504.16855).

LLM strategy-game benchmarks (the tactical-weakness evidence in §4):

- DSGBench (2025) — [arXiv 2503.06047](https://arxiv.org/html/2503.06047v2); CivBench (2026) —
  [arXiv 2604.07733](https://arxiv.org/html/2604.07733); GameBench (2024) —
  [arXiv 2406.06613](https://arxiv.org/pdf/2406.06613); CHBench (2025) —
  [arXiv 2508.11944](https://arxiv.org/pdf/2508.11944).

Project sources cited: `rulesEngine/docs/{rules,architecture,api-reference}.md`,
`rulesEngine/src/main/java/engine/{Engine,LegalCommandGenerator}.java`,
`rulesEngine/src/main/java/engine/view/PlayerView.java`, `server/docs/api-reference.md`,
`server/docs/design/*.md`, `server/charts/sc-game-server`, `ui-console/src/core/**`,
`manager/docs/implementation/**`, `manager/server/lib/provisioner/**`.

Anthropic model pricing quoted in §5.6 is the first-party API rate card as of June 2026
(`claude-opus-5` $5/$25, `claude-sonnet-5` $2/$10, `claude-haiku-4-5` $1/$5 per million
input/output tokens).
