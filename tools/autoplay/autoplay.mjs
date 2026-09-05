// Random/heuristic autoplayer for the SC board game server, built on sc-console/core.
// This is the A0 spike described in docs/architecture.md: it proves the seat-client loop
// (status -> legal-commands -> pick -> POST) and produces the decision-surface measurements quoted there.
//
// Usage: node autoplay.mjs --base http://localhost:7070 --token T1 --token T2 [--max 5000] [--seed 1] [--log file] [--verbose] [--aggressive]
import fs from 'node:fs';
import path from 'node:path';
import { pathToFileURL } from 'node:url';

// sc-console/core is consumed from the sibling ui-console checkout (build it first: `npm run build` there),
// or point SC_CONSOLE_CORE at another built copy of dist/core/index.js.
const coreEntry = process.env.SC_CONSOLE_CORE
  ?? path.resolve(path.dirname(new URL(import.meta.url).pathname), '../../../ui-console/dist/core/index.js');
const { ServerClient, RejectionError } = await import(pathToFileURL(coreEntry).href);

const args = process.argv.slice(2);
const opt = { base: 'http://localhost:7070', tokens: [], max: 20000, seed: 1, log: null, verbose: false };
for (let i = 0; i < args.length; i++) {
  const a = args[i];
  if (a === '--base') opt.base = args[++i];
  else if (a === '--token') opt.tokens.push(args[++i]);
  else if (a === '--max') opt.max = Number(args[++i]);
  else if (a === '--seed') opt.seed = Number(args[++i]);
  else if (a === '--log') opt.log = args[++i];
  else if (a === '--verbose') opt.verbose = true;
  else if (a === '--aggressive') opt.aggressive = true;
}
// xorshift rng for reproducible policy
let s = (opt.seed >>> 0) || 1;
const rnd = () => { s ^= s << 13; s >>>= 0; s ^= s >>> 17; s ^= s << 5; s >>>= 0; return s / 4294967296; };

const clients = opt.tokens.map(t => new ServerClient({ baseUrl: opt.base, seatToken: t }));
const seatOf = new Map();
for (const c of clients) { const { view } = await c.getView(); seatOf.set(c, view.player); }

// --- policy -------------------------------------------------------------------------------
const PASS_LIKE = new Set(['PassBuildStep','PassMobilizeStep','PassResearchStep','PassStartOfBattleAbilities','PassDefendMoveUnits',
  'ConfirmArrangement','ConfirmSupport','ConfirmCardPlacement','DeclineEventCards','DeclineBasePlacement','DeclineOrderRevealReaction',
  'DeclineCloakWithdrawal','DeclineRecharge','DeclineStrategyChoice','DeclineHeroRespawn','DeclineHeroRetaliation','DeclineFreeHeroTechnology',
  'DeclineWarpGateRelocation','DeclineInfestCommandCenterSwap','DeclinePreemptiveAction','DeclineUnexpectedAction']);
const AVOID = new Set(['UnpairSkirmish','UnassignSupport','UnplaceCombatCard','DestroyUnit','DestroyBase','DestroyTransport']);
const weights = {
  ExecuteOrder: 6, TakeEventCardOption: 1, RevealOrder: 10,
  BuildUnit: 5, BuildBase: 6, PurchaseBuildingOrModule: 4, BuildTransport: 2, BuildWorkers: 2, PurchaseTechnology: 4, DrawResearchCombatCards: 5,
  MoveUnit: 3, TransportUnit: 3, PairSkirmish: 8, AssignSupport: 6, PlaceStandardCard: 8, PlaceReinforcementCard: 2, PlaceCombatCardFromDeck: 1,
  ResolveSkirmish: 8, Retreat: 5, PlayEventCard: 4, PlaceOrder: 5, DiscardCombatCards: 5,
};
const history = []; // last chosen kinds
function pick(legal) {
  const byKind = new Map();
  for (const c of legal) { const k = c['@type']; if (!byKind.has(k)) byKind.set(k, []); byKind.get(k).push(c); }
  const kinds = [...byKind.keys()];
  const recentSame = (k) => history.slice(-6).filter(x => x === k).length;
  let total = 0; const scored = [];
  for (const k of kinds) {
    let w = weights[k] ?? 3;
    if (PASS_LIKE.has(k)) w = 1.5;
    if (opt.aggressive) { if (k === 'PassMobilizeStep') w = recentSame('MoveUnit') + recentSame('TransportUnit') >= 3 ? 3 : 0.3; if (k === 'TakeEventCardOption') w = 0.3; if (k === 'MoveUnit' || k === 'TransportUnit') w = 6; if (k === 'BuildUnit') w = 8; }
    if (AVOID.has(k)) w = kinds.length === 1 ? 1 : 0;
    // loop breaker: the same non-pass kind chosen many times in a row -> favour pass-like
    if (!PASS_LIKE.has(k) && recentSame(k) >= 4) w *= 0.15;
    if (k === 'BuildWorkers' && recentSame(k) >= 1) w = 0.2;
    if (k === 'MoveUnit' && recentSame(k) >= 2) w = 0.5;
    scored.push([k, w]); total += w;
  }
  let r = rnd() * total; let chosenKind = scored[scored.length - 1][0];
  for (const [k, w] of scored) { r -= w; if (r <= 0) { chosenKind = k; break; } }
  const cands = byKind.get(chosenKind);
  const cmd = cands[Math.floor(rnd() * cands.length)];
  history.push(chosenKind);
  return cmd;
}

// --- stats --------------------------------------------------------------------------------
const stats = { steps: 0, byPhase: {}, byKind: {}, legalSizes: [], rejections: 0, battles: 0, maxRound: 0, events: 0, eventsByKind: {} };
const logLines = [];
const t0 = Date.now();
let idleSweeps = 0;
outer: for (let step = 0; step < opt.max; step++) {
  const status = await clients[0].getStatus();
  stats.maxRound = Math.max(stats.maxRound, status.round ?? 0);
  if (status.phase === 'GAME_OVER') { logLines.push(`GAME OVER at step ${step}: ${JSON.stringify(status)}`); break; }
  let acted = false;
  for (const c of clients) {
    const legal = await c.getLegalCommands();
    if (legal.length === 0) continue;
    acted = true;
    const cmd = pick(legal);
    const kind = cmd['@type'];
    const ph = status.phase;
    stats.steps++;
    stats.byPhase[ph] = (stats.byPhase[ph] ?? 0) + 1;
    stats.byKind[kind] = (stats.byKind[kind] ?? 0) + 1;
    stats.legalSizes.push({ phase: ph, n: legal.length, kinds: new Set(legal.map(x => x['@type'])).size });
    try {
      const events = await c.postCommand(cmd);
      stats.events += events.length;
      for (const e of events) {
        const ek = e.event['@kind']; stats.eventsByKind[ek] = (stats.eventsByKind[ek] ?? 0) + 1;
        if (ek === 'BattleConcluded') stats.battles++;
        if (ek === 'PlanningPhaseBegan') stats.rounds = (stats.rounds ?? 0) + 1;
        if (ek === 'GameEnded' || ek === 'PlayerEliminated') logLines.push(`   !!! ${JSON.stringify(e.event).slice(0, 600)}`);
      }
      if (opt.verbose) logLines.push(`[${step}] r${status.round} ${ph} ${seatOf.get(c)} legal=${legal.length} -> ${JSON.stringify(cmd).slice(0, 160)} => ${events.map(e => e.event['@kind']).join(',')}`);
      else logLines.push(`[${step}] r${status.round} ${ph} ${seatOf.get(c)} legal=${legal.length}/${new Set(legal.map(x => x['@type'])).size} kinds -> ${kind} => ${events.length} ev`);
    } catch (err) {
      stats.rejections++;
      logLines.push(`[${step}] REJECTED ${kind}: ${err instanceof RejectionError ? JSON.stringify(err.rejection) : String(err)}`);
      if (!(err instanceof RejectionError)) break outer;
    }
    break; // one command per sweep, re-read status
  }
  if (!acted) { idleSweeps++; if (idleSweeps > 3) { logLines.push(`STUCK: nobody has legal commands. status=${JSON.stringify(status)}`); break; } await new Promise(r => setTimeout(r, 100)); }
  else idleSweeps = 0;
}
const secs = ((Date.now() - t0) / 1000).toFixed(1);
const sizes = stats.legalSizes.map(x => x.n).sort((a, b) => a - b);
const q = p => sizes[Math.min(sizes.length - 1, Math.floor(p * sizes.length))] ?? 0;
const summary = {
  seconds: secs, rounds: stats.rounds, steps: stats.steps, rejections: stats.rejections, maxRound: stats.maxRound, battles: stats.battles, events: stats.events,
  legal: { min: sizes[0], p50: q(0.5), p90: q(0.9), p99: q(0.99), max: sizes[sizes.length - 1] },
  byPhase: stats.byPhase,
  byKind: Object.fromEntries(Object.entries(stats.byKind).sort((a, b) => b[1] - a[1])),
  legalByPhase: Object.fromEntries(['SETUP','PLANNING','EXECUTION','REGROUPING'].map(p => { const v = stats.legalSizes.filter(x => x.phase === p).map(x => x.n).sort((a,b)=>a-b); return [p, v.length ? { n: v.length, p50: v[Math.floor(v.length/2)], max: v[v.length-1] } : null]; })),
  topEvents: Object.fromEntries(Object.entries(stats.eventsByKind).sort((a, b) => b[1] - a[1]).slice(0, 25)),
};
console.log(JSON.stringify(summary, null, 2));
if (opt.log) fs.writeFileSync(opt.log, logLines.join('\n') + '\n');
else console.log(logLines.slice(-40).join('\n'));
