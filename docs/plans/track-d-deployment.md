# Track D — deployment: as implemented

The steps are D1–D4 of [`../implementation-plan.md`](../implementation-plan.md) §8; the resulting
system is described in [`../system.md`](../system.md) §15 and operated from
[`../../deploy/README.md`](../../deploy/README.md). This record notes where the implementation
departs from the plan and, above all, **what could not be validated in the environment this was
built in** — no Docker daemon, no cluster, no `helm` binary (every download host for it was denied
by the egress policy: `get.helm.sh`, `mirror.openshift.com`, Docker Hub's blob CDN).

## Deviations from the plan

- **`.github/workflows/images.yml` is one file with three runner-guarded jobs**, not a mirror
  workflow plus a Gitea workflow as in `server`. The registry is only reachable from the Gitea
  runner, so the file builds (no push) on GitHub, mirrors to Gitea, and publishes with kaniko
  there — the server pipeline's rules verbatim. The strategist image is skipped by the workflow
  until `strategist-app` appears in `settings.gradle.kts`; its Dockerfile is committed against the
  §7.5 contract ahead of Track S's module.
- **The wire-manifest gate keeps a pinned copy** (`brain/src/test/resources/wire-manifest.json`)
  and compares it with what the engine on the classpath generates (`engine.WireManifest.toJson()`),
  rather than reading only the engine's own committed file — that file always agrees with its own
  sources, so reading it alone could never make an engine bump visible here. The engine's
  committed file is checked too, as a freshness assertion on the sibling checkout. CI runs the gate
  as its own step before the full build so drift reads as "the contract moved" in the job list.
- **`/metrics` is a `Journal` decorator** (`ai.app.Metrics`), so the decision counters and the
  time-to-decision histogram come from the records the seat client already writes; `Main` changed
  by three lines. Not exposed: tactician samples/sec and strategist call metrics (§7.4) — the
  tactician does not report a budget yet, and the strategist container is Track S's.
- **`bot_stalled` is a heuristic**: 1 after five minutes of silence on a connected stream. From a
  seat, an engine stall and a very slow human look the same; the metric is for alerting, the log
  and `/api/status` for the verdict.
- **The chart's NetworkPolicy is per pod, not per container** (§7.2 asked for 443 "for the
  strategist container only"). Kubernetes policies select pods; the second policy selects the pods
  labelled with a strategist, so a hard seat's brain shares the allowance. Documented in the chart.
- **The quota advice in §7.2 is stale** — the fleet was resized to 100 games (115 pods, 2500m of
  requests) after the architecture was written. `deploy/README.md` re-derives the ceiling: it is
  `requests.cpu`, not pods, and the honest options are listed there rather than a number changed
  in `manager/deploy/platform/namespace.yaml` on a node whose headroom nobody here could measure.
- **`GET /api/meta` gained no `seatKinds` field.** It would need a new server env var threaded
  through `GameConfig`/`Bootstrap`/`GameHostRegistry.Session`, the chart, the manager and the API
  reference — not the "small, well-tested change" the brief allowed. The manager's own API carries
  the seat kinds (`PublicSeat.controller`/`tier`), which is what the browser labels from.
- **The manager's update path is a merge patch of `spec`** on the game's Argo CD `Application`,
  taking the chart version back off the live object (the session row does not store it). It needs
  `patch` on `applications.argoproj.io` in the manager's Role — `contracts.md` §5 predates that
  verb and `deploy/platform` was not changed here; the first `PUT …/bot` on a cluster will say so
  with a 403, and the seat is restored (tested).
- **Doctrines offered by the manager are the five the brain implements** (`CP_RACE`,
  `ECONOMY_BOOM`, `SPECIAL_VICTORY_RUSH`, `TURTLE`, `DENIAL`), not the eight of §5.8: a name
  `Doctrine.valueOf` rejects is a bot that dies at start.

## What was validated here

| Check | Result |
|---|---|
| `./gradlew build` (ai worktree) | green; 51 tests including `MetricsTest` (3) and `WireManifestGateTest` (3) |
| manager `npm run lint`, `npm run build`, `npm test` | green; 431 passed, 2 skipped before the build and 4/4 of the bundle-boundary tests after it; all DB-backed suites ran against a real PostgreSQL 18 (an embedded binary, since no Docker) |
| manager `test/aiSeats.spec.ts`, `test/bots.spec.ts` | new; green |
| `manager-values.yaml` golden of the server chart | unchanged but for the chart version label — a plain game renders as before |
| `ci/bots-values.yaml` and `buildValues` | the manager's emitted `bots` block is asserted equal to the chart fixture's |
| chart YAML/JSON | every values file and the schema parse; the hand-rendered golden parses into the eight expected manifests |

## What could not be validated here — do these first on a machine that can

1. **`helm lint` / `helm template` of `charts/sc-game-server` 0.2.0** and, above all,
   `bash charts/sc-game-server/tests/render.sh --check`. The golden
   `tests/golden/bots-values.yaml` was **rendered by hand** (a line-level evaluator over the two
   bot templates, spliced into the manager golden) — the chart's `render.sh` header says never to
   hand-patch a golden, and this one is an exception made for want of a binary. Expect small
   differences (whitespace, `# Source` ordering); regenerate with `bash tests/render.sh`, read the
   diff against the intent in the templates, and commit the real render. The invalid fixture
   `tests/invalid/bot-bad-tier.yaml` must be rejected.
2. **Both Docker builds** (`docker build -f ai/brain-app/Dockerfile .` from the parent directory).
   The Dockerfiles mirror the server's, but no image was built; the first `build` job run of
   `images.yml` is the proof.
3. **A game with two AI seats created by the manager, playing to completion on the cluster** —
   A6's exit criterion. Needs the images in Harbor, chart 0.2.0 published, the `ai-player-llm`
   Secret, and the manager configured with `BOT_BRAIN_IMAGE`/`BOT_STRATEGIST_IMAGE`.
4. **The NetworkPolicy** against OpenShift's actual DNS namespace labels and pod port (5353), and
   that the bot pods are not selected by the game Service.
5. **The manager's `PUT …/bot` against a real Argo CD** (merge patch semantics on `spec.sources`,
   automated sync adding and pruning a Deployment, and the Role's `patch` verb).
6. **The `mirror` and `publish` jobs**: the ai repository on Gitea (`gitea_admin/ai`) and its
   secrets do not exist until someone creates them.

## Acceptance runs

None on a cluster. The in-process counterpart — two seat clients playing a whole game over
HTTP/SSE against the real server — is `wire-contract`'s `EndToEndTest`, unchanged and green.
