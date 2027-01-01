# `ci/` — test fixtures, not deployment inputs

**Nothing installs these files. Nothing reads them at runtime. They are not part of how an AI
player gets deployed.**

They exist for one purpose: giving `helm lint` and `helm template` a complete set of values to
render, so CI can check the chart against committed golden output
([`../tests/golden/`](../tests/golden)). `ci/*-values.yaml` is the standard Helm chart-testing
convention for exactly this, which is why they live here and are named this way.

They are overlays on [`../tests/baseline-values.yaml`](../tests/baseline-values.yaml), **not** on
the chart's own `values.yaml` — `../tests/render.sh` substitutes the baseline for it, so editing a
real default never moves a golden.

## How an AI player is actually deployed

The manager never writes or reads a values file. It builds the values **inline, in TypeScript**, as
`spec.sources[0].helm.valuesObject` on a per-seat Argo CD `Application`
(`manager/server/lib/provisioner/argocd/botApplication.ts`, `buildBotValues`), one release named
`game-<shortId>-bot-<player>`. Deleting the `Application` deletes the bot; deleting the game
deletes all of them.

## The fixtures

| File | What it is for |
|---|---|
| `manager-values.yaml` | **A mirror of `buildBotValues`' output** for a seat with an owner-supplied LLM key, kept byte-comparable to what the manager really emits. If the chart stops rendering this correctly, the manager is broken. Keep it in sync when `buildBotValues` changes — including what it deliberately *omits*. |
| `openai-values.yaml` | The same seat with another provider: its name reaches the strategist, and its key the variable that provider's client reads. |
| `minimal-values.yaml` | Only the four values with no sensible default. Proves the claim that "anything the manager does not set must have a working default in the chart" — a claim that is otherwise just hope. |
| `offline-values.yaml` | A seat with `strategist.mode: "null"`, no Service and no NetworkPolicy. Nothing here is how a real game runs; it exists so a change that quietly makes a provider credential mandatory, or the chart OpenShift-only, fails in CI rather than the next time someone tries to smoke-test a bot without an API key. |
| `suspended-values.yaml` | A seat of a suspended game: no pod, and the tokens it has used so far are kept. |

## Keeping `manager-values.yaml` honest

It is only worth having if it matches reality. Notably absent, and absent on purpose:

* **`image.tag`** — the manager never sets it. The chart falls back to `.Chart.AppVersion`, which
  CI stamps with the images built alongside the chart, so a released chart already names its
  images and the two cannot disagree. That is the whole reason the manager's "AI version" selector
  offers *chart* versions.
* **`imagePullSecrets`, `probes`, `resources`, `securityContext`, `networkPolicy`** — all defaulted
  by the chart. Their absence here is what proves the defaults work.

When `buildBotValues` changes, change this file, run `bash ../tests/render.sh`, and read the diff.
