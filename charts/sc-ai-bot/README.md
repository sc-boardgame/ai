# `sc-ai-bot` — one AI player

One Helm release is **one AI seat of one game**: a `Deployment` running the `ai-brain` container,
plus an `ai-strategist` sidecar when the seat has a provider key, a `ServiceAccount`, a metrics `Service` and an
egress `NetworkPolicy`.

The manager installs it as an Argo CD `Application` named `game-<shortId>-bot-<player>`, beside the
game's own `sc-game-server` release, and deletes it when the seat goes back to humans or the game
is torn down. See [`../../deploy/README.md`](../../deploy/README.md) for the whole path from the
web UI to a running pod.

## Why per seat, and not per game

The obvious alternative is a `bots:` list inside the game server's own chart. A seat is the wrong
thing to bury inside another release for three concrete reasons:

* **Adding a bot must not touch the game server.** Handing seat 3 to a bot mid-game is a `create`
  of one Application here. In the bundled design it is a re-render of the game's values, and any
  mistake in that render lands on the pod holding the live game.
* **Seats are versioned independently.** The AI ships from the `ai` repository on its own cadence,
  and the manager lets an owner pick the version per seat. A bundled list forces one version on
  every bot of a game, and couples it to the *server's* chart version.
* **Teardown is a delete, not a diff.** `kubectl delete application game-x-bot-player3` is the
  whole operation, and Argo's cascade finalizer takes the Deployment with it.

## Values that matter

| Value | What it is |
|---|---|
| `seat.gameId` | the game's uuid — the `sc-boardgame.io/game-id` label and `SC_GAME_ID` |
| `seat.player` | the engine `PlayerId` (`player2`) — the seat played AND the key its token lives under |
| `seat.seed` | the game's seed, **as a string** → `SC_SEED` |
| `game.url` | the game server's in-cluster Service → `SC_BASE` |
| `tokens.existingSecret` | the game's token Secret; the packed `seatTokens` key → `SCBG_SEAT_TOKENS` |
| `strategist.mode` | whose models think: `anthropic`, `openai` or `gemini` |
| `strategist.llm.existingSecret` | the Secret holding that provider's key; empty means no strategist |
| `strategist.models` / `.effort` | `SC_MODEL_<KIND>` / `SC_EFFORT_<KIND>`, per call kind |
| `strategist.tokenCap` | `SC_TOKEN_CAP` — what this seat may spend on planning, whole game |
| `brain.waitForGameSeconds` | how long a game server that is still starting is given to answer → `SC_WAIT_FOR_GAME` |
| `image.tag` | empty ⇒ `.Chart.AppVersion`. **The manager never sets it.** |

Everything else has a working default. `values.schema.json` rejects the mistakes that would
otherwise surface as a pod that starts and plays nothing.

### A seat may be filled before its game answers

A bot is seated from the game page, which allows it while the game is still being provisioned, so
this Deployment is routinely created before the game server has a ready endpoint — and a connection
to a Service with no endpoints is *refused*, not queued. The brain treats that as "not yet": it
retries the bootstrap with a growing back-off for `brain.waitForGameSeconds` (default 600) before
failing.

Without the wait, the container exits on the first refused connection; the kubelet restarts it with
a back-off that grows to five minutes, so a seat that could have joined in twenty seconds misses
the opening of the game. The readiness probe reports 503 throughout the wait, which is honest — the
seat is not playing yet — and nothing routes to a bot, so nothing is affected by it.

Set it to `0` for a deployment that would rather fail fast than wait.

### The strategist follows the key

There is one AI. With a provider key its strategist sidecar plans each round and
thinks again at every order, battle and big choice; without one, or
whenever an answer does not arrive in time, the seat plays from the plans written by rule.
`seat.tier` and `seat.profile` are accepted and ignored, because older managers still send them.

### The provider key is never a value

`strategist.llm.apiKey` is refused by the schema. Chart values travel into the Argo CD
`Application`'s `spec`, come back out of `helm get values`, and appear in anything that echoes
either; only a Secret **name** belongs here. The manager writes the seat owner's key straight into
`game-<shortId>-bot-<player>-llm` and passes that name — there is no shared, operator-provided
credential anywhere in the system.

### `models` and `effort`

The strategist is asked for the round's plan (`deep`), for the rest of it before every further order
(`revise`), for a correction when a plan does not work in the rehearsal (`repair`), and for battles
and other big choices (`choice`). `deep` sets the model of all four and the effort of all but
`repair`, unless they are named themselves.

### Why the seat token is one packed key

`SCBG_SEAT_TOKENS` carries every seat as `player1=…,player2=…` and the brain takes its own entry.
That is the shape the game server already reads, and Helm cannot assemble one environment variable
out of N Secret keys — so one key it is, for both consumers, rather than two shapes of the same
fact drifting apart.

### Readiness, but deliberately no liveness

`/healthz` answers 503 after 90 seconds without an event. A slow *human* turn produces exactly
that, so as a liveness probe it would restart a perfectly healthy bot in the middle of somebody
else's thinking. `values.schema.json` refuses a `probes.liveness` block for that reason. A brain
that starts before its game server exits on its own and is restarted with back-off — expected
during a game's first minute.

### The NetworkPolicy is per pod

`policyTypes: [Egress]` only, so ingress is untouched and `/metrics` stays scrapeable. Egress is
the game's own server pods (selected by the `game-id` label its chart sets), DNS on **53 and
5353** — 5353 is the pod port OpenShift's CoreDNS listens on, and a policy naming only 53 blocks
every lookup on this cluster — and, for a seat with a provider key, 443 to everything outside the
private ranges. Kubernetes policies select pods rather than containers, so the brain
shares that last allowance; it holds no credential to use it with, and a pod without a strategist
has no route out at all.

## Testing

```sh
helm lint charts/sc-ai-bot --strict -f charts/sc-ai-bot/ci/manager-values.yaml
bash charts/sc-ai-bot/tests/render.sh --check     # what CI runs
bash charts/sc-ai-bot/tests/render.sh             # regenerate after a template change
```

`tests/golden/` is the real guard: it is what catches a dropped `SCBG_SEAT_TOKENS`, a strategist
that appears without a key, an `SC_TOKEN_CAP` that renders as `2e+06`, or a bot pod that
starts carrying labels the *game's* Service would select. `tests/invalid/` holds the values
files the schema must refuse. Never hand-edit a golden — regenerate it and read the diff.
