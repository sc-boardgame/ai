{{/*
Name helpers — the standard Helm shapes, kept verbatim so anyone who has read another chart
already knows what they do.

The manager installs with releaseName `game-<shortId>-bot-<player>`, so `fullname` is that name
and every object in the release shares it. Names derive from the RELEASE, never from the seat:
that keeps `helm install foo .` working by hand, and means a name and its objects cannot disagree.
*/}}
{{- define "sc-ai-bot.name" -}}
{{- default .Chart.Name .Values.nameOverride | trunc 63 | trimSuffix "-" }}
{{- end }}

{{- define "sc-ai-bot.fullname" -}}
{{- if .Values.fullnameOverride }}
{{- .Values.fullnameOverride | trunc 63 | trimSuffix "-" }}
{{- else }}
{{- $name := default .Chart.Name .Values.nameOverride }}
{{- if contains $name .Release.Name }}
{{- .Release.Name | trunc 63 | trimSuffix "-" }}
{{- else }}
{{- printf "%s-%s" .Release.Name $name | trunc 63 | trimSuffix "-" }}
{{- end }}
{{- end }}
{{- end }}

{{- define "sc-ai-bot.chart" -}}
{{- printf "%s-%s" .Chart.Name .Chart.Version | replace "+" "_" | trunc 63 | trimSuffix "-" }}
{{- end }}

{{/*
Labels. The sc-boardgame.io ones are the manager's convention (contracts.md §6): `game-id` finds
every object of one game — server and bots alike — and `component: ai-player` finds every bot.

`app.kubernetes.io/name` is deliberately NOT the game server's, which is what keeps the game's
Service from ever selecting a bot pod: the Service selects `name: sc-game-server`, these pods say
`sc-ai-bot`.
*/}}
{{- define "sc-ai-bot.labels" -}}
helm.sh/chart: {{ include "sc-ai-bot.chart" . }}
{{ include "sc-ai-bot.selectorLabels" . }}
{{- if .Chart.AppVersion }}
app.kubernetes.io/version: {{ .Chart.AppVersion | quote }}
{{- end }}
app.kubernetes.io/managed-by: {{ .Release.Service }}
app.kubernetes.io/part-of: sc-boardgame
sc-boardgame.io/component: ai-player
{{- with .Values.seat.gameId }}
sc-boardgame.io/game-id: {{ . | quote }}
{{- end }}
sc-boardgame.io/seat: {{ .Values.seat.player | quote }}
sc-boardgame.io/tier: {{ .Values.seat.tier | quote }}
{{- with .Values.commonLabels }}
{{ toYaml . }}
{{- end }}
{{- end }}

{{- define "sc-ai-bot.selectorLabels" -}}
app.kubernetes.io/name: {{ include "sc-ai-bot.name" . }}
app.kubernetes.io/instance: {{ .Release.Name }}
{{- end }}

{{- define "sc-ai-bot.serviceAccountName" -}}
{{- if .Values.serviceAccount.create }}
{{- default (include "sc-ai-bot.fullname" .) .Values.serviceAccount.name }}
{{- else }}
{{- default "default" .Values.serviceAccount.name }}
{{- end }}
{{- end }}

{{/*
Does this seat run the strategist sidecar?

**`hard` and nothing else**, and that is a statement about the binary rather than a preference:
`ai.app.Main` wires `HardTier` — the only thing that dials SC_STRATEGIST_URL — for `hard`, and
gives `commander` a plain tactical bot at a bigger search budget. A chart that started a
strategist beside a commander seat would pay for a container nothing talks to and demand an LLM
credential the seat never reads.
*/}}
{{- define "sc-ai-bot.usesStrategist" -}}
{{- eq .Values.seat.tier "hard" -}}
{{- end }}

{{/*
Fully-qualified image references. A digest pins the exact bytes and wins over a tag; a tag falls
back to the chart's appVersion — which CI stamps with the images built alongside this chart — so
a values file that sets no tag still renders something traceable rather than `:latest`.
*/}}
{{- define "sc-ai-bot.brainImage" -}}
{{- include "sc-ai-bot.imageRef" (dict "root" . "repository" .Values.image.brainRepository "digest" .Values.image.brainDigest) -}}
{{- end }}

{{- define "sc-ai-bot.strategistImage" -}}
{{- include "sc-ai-bot.imageRef" (dict "root" . "repository" .Values.image.strategistRepository "digest" .Values.image.strategistDigest) -}}
{{- end }}

{{- define "sc-ai-bot.imageRef" -}}
{{- $root := .root -}}
{{- $registry := $root.Values.image.registry | trimSuffix "/" -}}
{{- $repo := .repository | trimPrefix "/" -}}
{{- $base := ternary $repo (printf "%s/%s" $registry $repo) (empty $registry) -}}
{{- if .digest -}}
{{- printf "%s@%s" $base .digest -}}
{{- else -}}
{{- printf "%s:%s" $base (default $root.Chart.AppVersion $root.Values.image.tag) -}}
{{- end -}}
{{- end }}

{{/*
The environment both containers share for the seat's identity, and the checks that make a
misconfigured release fail at render time instead of at 3am in a CrashLoopBackOff.
*/}}
{{- define "sc-ai-bot.requiredSeat" -}}
{{- required "seat.player is required — it is both the seat the bot plays and the key its token is stored under" .Values.seat.player -}}
{{- end }}
