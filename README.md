# ai

AI players for the digital *StarCraft: The Board Game* — the seat-side counterpart to
[`rulesEngine`](../rulesEngine) (the rules), [`server`](../server) (one game over HTTP/SSE),
[`ui-console`](../ui-console)/[`ui-browser`](../ui-browser) (human clients) and
[`manager`](../manager) (lobby and provisioning).

**Status: architecture proposal.** Nothing here plays a game competently yet. What exists:

- [`docs/architecture.md`](docs/architecture.md) — the design: what kind of decision problem the
  game is, how board-game AIs are normally built, why a layered hybrid (rule-based reflex →
  simulation search on the embedded engine → optional LLM strategist) is the right shape here, and
  how to build and deploy it on the existing Kubernetes setup. Read this first.
- [`tools/autoplay`](tools/autoplay) — a random/heuristic seat client built on `sc-console/core`
  that plays whole games against a running `server`. It produced the decision-surface measurements
  in the document's Appendix A.
- [`tools/bench`](tools/bench) — an in-process random self-play benchmark that drives the engine
  directly (no server) and measures `reduce`/`legalCommands` cost. Also the reproducer for the
  engine stalls listed in Appendix B.

## The design in one paragraph

A bot is an ordinary seat: it reads the redacted `PlayerView`, asks the server what is legal, and
submits one of the offered commands. Inside, decisions are routed by class. Mechanical decisions
(~45 % of a round) go to rule-based *reflex* policies. Tactical clusters — moving units, arranging
skirmishes, playing Combat cards, buying things — go to a *tactician* that samples the hidden
information (hands, decks, face-down orders) and evaluates candidate macro-actions by running the
real `rulesEngine` in-process. Strategic decisions — the four orders of a Planning phase, which
Event card to play, what to research — take a plan from an optional LLM *strategist* that thinks
asynchronously on the opponents' time, publishes plans with precomputed contingencies, and never
emits commands directly; the fast layers wait for it only when a surprise score says the board
changed enough to be worth it, within a per-round thinking clock. Plans are expressed in named *plays* from a
playbook — multi-order procedures such as "Build below Mobilize to found a base" with their
preconditions, stack constraints and execution scripts — which the reflex planner, the tactician and
the strategist all share. A per-seat *policy profile*
(doctrine such as Special-Victory rush or turtle, temperament, evaluator weights, decision
temperature, persona) is chosen or randomized per game and shapes every layer. Every layer is a
complete player without the layers above it, which is also the difficulty ladder. Deployment v1 is
one pod per AI seat with two containers — a JVM `brain` and, for LLM tiers, a `strategist` —
rendered by the game server's Helm chart from the game's values and torn down with the game.

## Layout (planned)

```
brain/       seat client, decision router, reflex policies, belief model, evaluator, journal
playbook/    named plays as data, compiler to order placements, position tests
tactician/   determinizer, macro-actions, flat Monte Carlo + ISMCTS
strategist/  LLM client, prompts, plan schema, recorder/replayer
sim/         engine embedding, arena (bot vs bot in process)
app/         main, config, health, metrics
deploy/      image, chart values fragment, kustomize
tools/       spikes and analysis scripts
docs/        architecture, milestone plan records
```

Requires a **Java 24 JDK** and the `rulesEngine` sibling checkout, exactly like `server`.
