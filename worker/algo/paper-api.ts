// Authenticated paper-trading API. SIMULATED fills only: it never contacts a broker and exposes no withdrawal,
// transfer or live-mode concept. Every simulated order passes the in-process safeguards in paper.ts (kill switch,
// idempotency, limits, quantity cap, simulated balance); no external risk service is involved. Orders that should reach
// a paper broker (Alpaca Paper / Binance Testnet) go through POST /api/orders instead.
//
//   GET  /api/paper/status
//   POST /api/paper/evaluate   {symbol, strategy, execute?}   analyse; with execute=true open a paper position if approved
//   POST /api/paper/tick       {symbol}                        advance an open position with closed 1m bars
//   POST /api/paper/kill       {on}                            engage/release the paper kill switch
//   GET  /api/paper/performance
//   GET  /api/paper/audit?limit=100
import type { ExecutionEnv } from "../execution.ts";
import { parsePolicy } from "../risk/policy.ts";
import { authenticate, can } from "../auth/session.ts";
import type { MarketEnv } from "../market.ts";
import type { Strategy } from "./timeframes.ts";
import { STRATEGIES } from "./omni-api.ts";
import { loadMinuteBars, loadSignalInputs } from "./market-inputs.ts";
import { expectancyFor, expectancyOptions } from "./expectancy.ts";
import { costBpsFrom, runOmnisignal } from "./omnisignal.ts";
import { activeOptions, paramsOp, PARAMS_KEY } from "./params.ts";
import { raiseAlerts } from "./alerts.ts";
import { paperCycleAlerts } from "./alert-rules.ts";
import { ParamRegistry, KVParamStore, degradationStep } from "./optimizer.ts";
import { fitCalibration, loadCalibration, outcomesFrom, saveCalibration } from "./calibration.ts";
import { DEFAULT_PAPER_CONFIG, KVPaperStore, PaperEngine, type KVLike, type PaperConfig } from "./paper.ts";
import { calibration, reportsBy, reportsByEngine, windowedReports } from "./performance.ts";
import { loadUniverse } from "./universe.ts";
import { isAllowedPortfolioSymbol, TRADING_SYMBOLS } from "../agents/portfolio-config.ts";

export interface PaperEnv extends ExecutionEnv, MarketEnv { ETI_PAPER_SYMBOLS?: string; ETI_PAPER_STRATEGY?: string; ETI_PAPER_AUTOEXECUTE?: string; ETI_AUTO_ROLLBACK?: string; ETI_ROUND_TRIP_COST_BPS?: string; ETI_PAPER_RISK_FRACTION?: string; ETI_PAPER_MAX_NOTIONAL_FRACTION?: string; ETI_PAPER_MAX_OPEN_POSITIONS?: string; ETI_PAPER_MAX_DAILY_LOSS_PCT?: string; ETI_PAPER_MAX_CONSECUTIVE_LOSSES?: string; ETI_RISK_PER_TRADE?: string; ETI_RISK_MAX_NOTIONAL?: string; ETI_RISK_MAX_POSITIONS?: string; ETI_RISK_MAX_DAILY_LOSS?: string; ETI_RISK_MAX_CONSECUTIVE_LOSSES?: string }
export interface PaperDeps { now?: () => number; fetchImpl?: typeof fetch }
interface KVWithList extends KVLike { list(o: { prefix: string; limit?: number }): Promise<{ keys: { name: string }[] }> }

const HEADERS = { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" };
const reply = (body: unknown, status = 200) => new Response(JSON.stringify(body, (k, v) => (v === Infinity ? "Infinity" : v)), { status, headers: HEADERS });

/** Apply the shared, hard-ceiling risk policy to every paper entry path (scheduled and authenticated API). */
export function paperConfigFrom(env: PaperEnv): Partial<PaperConfig> {
  const cap = Number(env.ETI_MAX_ORDER_QUANTITY);
  // Paper-specific overrides take precedence, while the shared ETI_RISK_* settings remain fallbacks.
  // parsePolicy applies the same hard ceilings to either configuration surface.
  const policy = parsePolicy({
    ETI_RISK_PER_TRADE: env.ETI_PAPER_RISK_FRACTION ?? env.ETI_RISK_PER_TRADE,
    ETI_RISK_MAX_NOTIONAL: env.ETI_PAPER_MAX_NOTIONAL_FRACTION ?? env.ETI_RISK_MAX_NOTIONAL,
    ETI_RISK_MAX_POSITIONS: env.ETI_PAPER_MAX_OPEN_POSITIONS ?? env.ETI_RISK_MAX_POSITIONS,
    ETI_RISK_MAX_DAILY_LOSS: env.ETI_PAPER_MAX_DAILY_LOSS_PCT !== undefined
      ? Number(env.ETI_PAPER_MAX_DAILY_LOSS_PCT) / 100
      : env.ETI_RISK_MAX_DAILY_LOSS,
    ETI_RISK_MAX_CONSECUTIVE_LOSSES: env.ETI_PAPER_MAX_CONSECUTIVE_LOSSES ?? env.ETI_RISK_MAX_CONSECUTIVE_LOSSES,
  });
  return {
    riskFraction: policy.riskPerTrade,
    maxNotionalFraction: policy.maxPositionNotional,
    maxOpenPositions: policy.maxConcurrentPositions,
    maxDailyLossPct: policy.maxDailyLoss * 100,
    maxConsecutiveLosses: policy.maxConsecutiveLosses,
    policy,
    ...(Number.isFinite(cap) && cap > 0 ? { maxOrderQuantity: cap } : {}),
  };
}

export async function handlePaper(req: Request, env: PaperEnv, deps: PaperDeps = {}): Promise<Response> {
  const url = new URL(req.url), now = (deps.now ?? Date.now)(), path = url.pathname.replace(/\/+$/, "");
  const known: Record<string, string> = { "/api/paper/status": "GET", "/api/paper/performance": "GET", "/api/paper/audit": "GET", "/api/paper/evaluate": "POST", "/api/paper/tick": "POST", "/api/paper/kill": "POST", "/api/paper/params": "GET", "/api/paper/params/propose": "POST", "/api/paper/params/promote": "POST", "/api/paper/params/rollback": "POST", "/api/paper/calibration": "GET", "/api/paper/calibration/fit": "POST" };
  if (!(path in known)) return reply({ error: "not_found" }, 404);
  { const a = await authenticate(req, env, now); if (!can(a, "paper")) return reply({ error: a.scopes.size ? "environment_scope_mismatch" : "unauthorized", message: "The paper-trading API needs an INTERNAL PAPER session or the master execution token." }, a.scopes.size ? 403 : 401); }
  if (req.method !== known[path]) return reply({ error: "method_not_allowed", allowed: known[path] }, 405);
  if (!env.ETI_EXECUTION_LOG) return reply({ error: "audit_log_not_configured", message: "Bind the ETI_EXECUTION_LOG KV namespace; paper state and audit trail are stored there." }, 503);
  const kv = env.ETI_EXECUTION_LOG as unknown as KVWithList, store = new KVPaperStore(kv);
  const envKill = env.ETI_KILL_SWITCH === "true";
  const engine = await PaperEngine.create(store, paperConfigFrom(env), now);
  const body: any = req.method === "POST" ? await req.json().catch(() => null) : {};
  if (req.method === "POST" && (body === null || typeof body !== "object")) return reply({ error: "invalid_json_body" }, 400);
  const symbolOf = () => String(body?.symbol ?? "BTCUSDT").toUpperCase();
  const validSymbol = (s: string) => /^[A-Z0-9]{5,20}$/.test(s);

  if (path === "/api/paper/status") {
    const s = engine.state;
    return reply({ mode: "paper", simulated: true, equity: s.equity, startingEquity: engine.cfg.startingEquity, openPositions: s.positions, closedTrades: s.closed.length, killSwitch: s.killSwitch || envKill, envKillSwitch: envKill,
      safeguards: { engine: "in_process", externalRiskGateway: false }, config: engine.cfg, withdrawalPermissions: false, liveTradingAvailable: false, stateVersion: s.version,
      scheduler: { ...(({ symbols, strategy, autoExecute, ignored, allPairs }) => ({ symbols, strategy, autoExecute, ignoredSymbols: ignored, ...(allPairs ? { allPairs: true } : {}) }))(cycleConfig(env)), maxSymbolsPerRun: cycleLimit(env), lastRun: await readLastRun(env) },
      note: "Simulated fills against live public prices; no broker is contacted. State is stored in KV without transactions, so issue paper requests one at a time." });
  }
  if (path === "/api/paper/performance") {
    const t = engine.state.closed;
    return reply({ windows: windowedReports(t, now, engine.cfg.startingEquity), byEngine: reportsByEngine(t, engine.cfg.startingEquity), byRegime: reportsBy(t, "regime", engine.cfg.startingEquity), calibration: calibration(t), trades: t.length,
      disclosure: "Simulated results. Rates and ratios are withheld below 30 closed trades; past results do not guarantee future results." });
  }
  if (path === "/api/paper/audit") {
    const limit = Math.max(1, Math.min(500, Number(url.searchParams.get("limit") || 100)));
    const listed = await kv.list({ prefix: "eti:paper:audit:", limit: 1000 });
    const names = listed.keys.map(k => k.name).slice(-limit);
    const entries = (await Promise.all(names.map(async n => JSON.parse((await kv.get(n)) || "null")))).filter(Boolean);
    return reply({ count: entries.length, entries });
  }
  if (path === "/api/paper/kill") {
    if (typeof body.on !== "boolean") return reply({ error: "invalid_request", message: "'on' must be true or false" }, 400);
    return reply({ event: await engine.setKillSwitch(body.on, now), killSwitch: engine.state.killSwitch, envKillSwitch: envKill });
  }

  if (path === "/api/paper/calibration") { const t = await loadCalibration(kv).catch(() => null); return reply({ table: t, status: t?.status ?? "uncalibrated", recordedPaperOutcomes: engine.state.closed.length, note: "Fitted only from this system's own closed paper trades. Clients cannot supply outcomes." }); }
  if (path === "/api/paper/calibration/fit") { const table = fitCalibration(outcomesFrom(engine.state.closed, "paper"), now); await saveCalibration(kv, table); return reply({ table, saved: true }); }
  if (path.startsWith("/api/paper/params")) { const r = await paramsOp(path.split("/").pop() === "params" ? "get" : (path.split("/").pop() as "propose" | "promote" | "rollback"), env.ETI_EXECUTION_LOG as any, body, now);
    const op = path.split("/").pop();
    if (r.status === 200 && (op === "promote" || op === "rollback")) await raiseAlerts(env as any, [{ type: "parameter_change", severity: "warning", title: op === "promote" ? "A challenger configuration was promoted to champion" : "The champion configuration was rolled back", detail: `Active configuration is now "${(r.body as any)?.promoted?.name ?? (r.body as any)?.restored?.name ?? (r.body as any)?.champion?.name ?? "?"}". ${op === "promote" ? "Approved by " + String(body?.approver ?? "?") + "." : "Reason: " + String(body?.reason ?? "manual rollback").slice(0, 200)}`, dedupeKey: `params:${op}:${now}` }], { fetchImpl: deps.fetchImpl, now: () => now });
    return reply(r.body, r.status); }

  const symbol = symbolOf();
  if (!validSymbol(symbol)) return reply({ error: "invalid_symbol" }, 400);
  if (path === "/api/paper/evaluate" && body?.execute === true) return reply({ error: "legacy_autonomous_trader_retired", message: "New paper entries must be submitted by one of the six registered portfolio agents or an authenticated manual order.", allowedSymbols: TRADING_SYMBOLS }, 403);
  if (path === "/api/paper/tick") { const r = await tickSymbol(engine, env, symbol, now); return reply(r.body, r.status); }

  const strategy = String(body?.strategy ?? "intraday") as Strategy;
  if (!STRATEGIES.includes(strategy)) return reply({ error: "invalid_strategy", strategies: STRATEGIES }, 400);
  if (body?.execute !== undefined && typeof body.execute !== "boolean") return reply({ error: "invalid_request", message: "'execute' must be boolean" }, 400);
  const r = await evaluateSymbol(engine, env, symbol, strategy, body?.execute === true, now, envKill);
  return reply(r.body, r.status);
}

export interface OpResult { status: number; body: Record<string, unknown> }
/** Advance an open position with closed 1-minute bars (each bar is applied once). */
export async function tickSymbol(engine: PaperEngine, env: PaperEnv, symbol: string, now: number): Promise<OpResult> {
  const p = engine.state.positions.find(x => x.symbol === symbol);
  if (!p) return { status: 200, body: { symbol, events: [], position: null, message: "No open paper position on this symbol" } };
  let m; try { m = await loadMinuteBars(env, symbol, null, now); } catch (e) { return { status: 503, body: { error: "market_data_unavailable", detail: e instanceof Error ? e.message : "unknown" } }; }
  // Bars that opened before the fill are excluded (their range pre-dates the position); the partial minute containing the fill is unmonitored.
  const bars = m.bars.filter(k => k[0] >= p.openedAt).map(k => ({ ts: k[0] + 60_000, high: k[2], low: k[3], close: k[4] }));
  const pending = bars.filter(b => b.ts > (p.lastBarTs ?? p.openedAt)).length, events = await engine.processBars(symbol, bars);
  return { status: 200, body: { symbol, barsPending: pending, events, position: engine.state.positions.find(x => x.symbol === symbol) ?? null, equity: engine.state.equity, granularity: "closed 1-minute bars; stop-first when a bar touches both stop and target" } };
}
/** Analyse a symbol and, when `execute` is true, open a paper position if the plan is BUY/SELL and the in-process safeguards pass. */
export async function evaluateSymbol(engine: PaperEngine, env: PaperEnv, symbol: string, strategy: Strategy, execute: boolean, now: number, envKill: boolean): Promise<OpResult> {
  let active; try { active = await activeOptions(env.ETI_EXECUTION_LOG as any, () => now); } catch { return { status: 503, body: { error: "params_unavailable", message: "The parameter registry could not be read, so no new analysis or entry is made.", submitsOrder: false } }; }
  const inputs = await loadSignalInputs(env, symbol, strategy, null, now);
  if ("error" in inputs) return { status: 503, body: { decision: "DATA_UNRELIABLE", ...inputs, submitsOrder: false } };
  const { version, name, ...opts } = active;
  const plan = runOmnisignal({ symbol, strategy, candles: inputs.candles, depth: inputs.depth, now }, { roundTripCostBps: costBpsFrom(env), ...opts, ...expectancyOptions(await expectancyFor(env, strategy, symbol, now)) });
  const out: Record<string, unknown> = { symbol, strategy, parameters: { version, name }, plan, executed: false, event: null, submitsOrder: false };
  if (!execute) return { status: 200, body: out };
  return { status: 403, body: { ...out, error: "legacy_autonomous_trader_retired", message: "Only the six registered portfolio agents may open autonomous positions.", allowedSymbols: TRADING_SYMBOLS, submitsOrder: false } };
  if (envKill) { out.event = { type: "REJECTED", reasons: ["Emergency kill switch (ETI_KILL_SWITCH) is active"] }; return { status: 423, body: out }; }
  if (plan.decision === "BUY" || plan.decision === "SELL") {
    let m; try { m = await loadMinuteBars(env, symbol, null, now); } catch { m = { bars: [], price: null, provider: "unknown" }; }
    out.event = m.price === null ? { type: "REJECTED", reasons: ["No fresh live price available for a paper fill"] } : await engine.open(plan, m.price, now);
    out.executed = (out.event as { type: string }).type === "OPENED";
  } else out.event = { type: "REJECTED", reasons: [`Decision is ${plan.decision}; nothing to execute`] };
  return { status: 200, body: out };
}

// ---------- scheduled cycle ----------
/** Free-plan Workers allow ~50 subrequests per invocation and one symbol costs ~10, so a run is capped. */
export const MAX_CYCLE_SYMBOLS = 3;
/** Paid-plan Workers allow far more subrequests per invocation, so a paid deployment (ETI_ANALYSIS_PLAN=paid) evaluates more symbols per run. */
export const PAID_CYCLE_SYMBOLS = 20;
export const cycleLimit = (env: PaperEnv): number => ((env as any).ETI_ANALYSIS_PLAN === "paid" ? PAID_CYCLE_SYMBOLS : MAX_CYCLE_SYMBOLS);
/** ETI_PAPER_SYMBOLS may contain ALL (or *): every pair in the scanned market universe is evaluated, a few per run in rotation. */
const WILDCARDS = new Set(["ALL", "*"]);
export interface CycleConfig { symbols: string[]; strategy: Strategy; autoExecute: boolean; ignored: string[]; allPairs?: boolean }
export function cycleConfig(env: PaperEnv): CycleConfig {
  const tokens = (env.ETI_PAPER_SYMBOLS || "").split(",").map(x => x.trim().toUpperCase()).filter(Boolean);
  const allPairs = tokens.some(t => WILDCARDS.has(t)), raw = tokens.filter(t => !WILDCARDS.has(t)), limit = cycleLimit(env);
  const good = [...new Set(raw.filter(x => /^[A-Z0-9]{5,20}$/.test(x)))];
  const strategy = STRATEGIES.includes(env.ETI_PAPER_STRATEGY as Strategy) ? (env.ETI_PAPER_STRATEGY as Strategy) : "intraday";
  return { symbols: good.slice(0, limit), strategy, autoExecute: env.ETI_PAPER_AUTOEXECUTE === "true", ignored: [...raw.filter(x => !good.includes(x)), ...good.slice(limit)], ...(allPairs ? { allPairs: true } : {}) };
}
/** Pure: the next symbols to evaluate in an all-pairs rotation. Never-evaluated first, then the least recently evaluated; ties go to the more liquid pair. */
export function pickRotation(universe: { symbol: string; quoteVolume: number }[], lastEvaluated: Record<string, number>, exclude: Set<string>, slots: number): string[] {
  if (slots <= 0) return [];
  return universe.filter(u => !exclude.has(u.symbol)).sort((a, b) => (lastEvaluated[a.symbol] ?? 0) - (lastEvaluated[b.symbol] ?? 0) || b.quoteVolume - a.quoteVolume || a.symbol.localeCompare(b.symbol)).slice(0, slots).map(u => u.symbol);
}
export interface CycleItem { symbol: string; action: "tick" | "evaluate"; decision?: string; event?: string; reasons?: string[]; events?: string[]; error?: string }
export interface CycleSummary { ran: boolean; reason?: string; at: string; autoExecute?: boolean; strategy?: Strategy; items: CycleItem[]; ignoredSymbols?: string[]; killSwitch?: boolean; equity?: number; openPositions?: number; universe?: { size: number; rotatedIn: number } }
const LASTRUN_KEY = "eti:paper:lastrun";
const ROTATION_KEY = "eti:paper:rotation";

/** One scheduled pass: manage every open position, then evaluate configured symbols. Disabled unless ETI_PAPER_SYMBOLS is set.
 *  Opening new positions additionally requires ETI_PAPER_AUTOEXECUTE=true and no kill switch; managing open positions never stops.
 *  With ETI_PAPER_SYMBOLS=ALL the symbols come from the scanned market universe, a few per run in rotation, so every pair is covered over time. */
export async function runPaperCycle(env: PaperEnv, deps: PaperDeps = {}): Promise<CycleSummary> {
  const now = (deps.now ?? Date.now)(), at = new Date(now).toISOString();
  return { ran: false, reason: "legacy_generic_paper_cycle_retired", at, items: [] };
  const cfg = cycleConfig(env), limit = cycleLimit(env);
  if (!env.ETI_EXECUTION_LOG) return { ran: false, reason: "ETI_EXECUTION_LOG KV binding is not configured", at, items: [] };
  const kv = env.ETI_EXECUTION_LOG as unknown as KVWithList, engine = await PaperEngine.create(new KVPaperStore(kv), paperConfigFrom(env), now);
  const open = engine.state.positions.map(p => p.symbol);
  let rotating: string[] = [], universeSize = 0, rotation: Record<string, number> = {}, universeSymbols: string[] = [];
  if (cfg.allPairs) {
    try {
      const u = await loadUniverse(kv as any);
      if (u) {
        universeSize = u.symbols.length; universeSymbols = u.symbols.map(s => s.symbol);
        try { rotation = JSON.parse((await kv.get(ROTATION_KEY)) || "{}") || {}; } catch { rotation = {}; }
        const exclude = new Set([...open, ...cfg.symbols]);
        rotating = pickRotation(u.symbols, rotation, exclude, limit - exclude.size);
      }
    } catch { /* an unreadable universe only means no rotation this run */ }
  }
  const evalSymbols = [...cfg.symbols, ...rotating];
  if (!evalSymbols.length && !open.length) return { ran: false, reason: cfg.allPairs ? "ETI_PAPER_SYMBOLS=ALL but the market universe has not been built yet (the scheduled universe scan builds it; ETI_UNIVERSE_ENABLED must be true)" : "ETI_PAPER_SYMBOLS is not set and there are no open positions", at, items: [] };
  const envKill = env.ETI_KILL_SWITCH === "true", killed = envKill || engine.state.killSwitch, items: CycleItem[] = [];
  const targets = [...new Set([...open, ...evalSymbols])].slice(0, Math.max(limit, open.length)); // open positions always get managed
  for (const symbol of targets) {
    const holds = engine.state.positions.some(p => p.symbol === symbol);
    try {
      if (holds) {
        const r = await tickSymbol(engine, env, symbol, now), b = r.body as any;
        items.push(r.status === 200 ? { symbol, action: "tick", events: (b.events ?? []).map((e: any) => e.type) } : { symbol, action: "tick", error: String(b.error ?? `HTTP ${r.status}`) });
      } else if (evalSymbols.includes(symbol)) {
        const execute = cfg.autoExecute && !killed, r = await evaluateSymbol(engine, env, symbol, cfg.strategy, execute, now, envKill), b = r.body as any;
        const skipped = cfg.autoExecute && killed && r.status === 200; // evaluated but deliberately not executed: say why
        items.push(r.status === 200 || r.status === 423 ? { symbol, action: "evaluate", decision: b.plan?.decision, event: skipped ? "SKIPPED" : b.event?.type, reasons: skipped ? ["Kill switch active: new entries are disabled"] : b.event?.reasons } : { symbol, action: "evaluate", decision: b.decision, error: String(b.error ?? `HTTP ${r.status}`) });
      }
    } catch (e) { items.push({ symbol, action: holds ? "tick" : "evaluate", error: e instanceof Error ? e.message : "unknown" }); } // one symbol failing never stops the rest
  }
  const summary: CycleSummary = { ran: true, at, autoExecute: cfg.autoExecute, strategy: cfg.strategy, items, ignoredSymbols: cfg.ignored, killSwitch: killed, equity: engine.state.equity, openPositions: engine.state.positions.length, ...(cfg.allPairs ? { universe: { size: universeSize, rotatedIn: rotating.length } } : {}) };
  if (cfg.allPairs && universeSymbols.length) { // remember when each pair was last looked at (including failures, so one bad pair cannot block the rotation); keep only pairs still in the universe
    try {
      for (const it of items) if (it.action === "evaluate") rotation[it.symbol] = now;
      const keep = new Set(universeSymbols), pruned: Record<string, number> = {};
      for (const [k, v] of Object.entries(rotation)) if (keep.has(k)) pruned[k] = v;
      await kv.put(ROTATION_KEY, JSON.stringify(pruned));
    } catch { /* rotation memory is best effort */ }
  }
  try {
    const alerts = paperCycleAlerts(summary);
    try { // Phase 11: restore the last approved configuration when recent results breach the degradation thresholds (ETI_AUTO_ROLLBACK=false makes it advisory)
      const reg = await ParamRegistry.open(new KVParamStore(kv as any, PARAMS_KEY), () => now), d = await degradationStep(reg, engine.state.closed, engine.cfg.startingEquity, env.ETI_AUTO_ROLLBACK !== "false");
      if (d.verdict.rollback) alerts.push({ type: d.applied ? "parameter_change" : "strategy_degradation", severity: d.applied ? "critical" : "warning", title: d.applied ? `Strategy degraded: automatically restored "${d.to}" (was "${d.from}")` : `Recent paper results are below the approved baseline ("${d.from}")`,
        detail: `${d.verdict.reasons.join("; ")}. Judged on ${d.checked} trades since this configuration took over. ${d.applied ? "Only a previously human-approved version is ever restored." : d.autoEnabled ? "No earlier approved version exists to restore." : "Automatic rollback is disabled (ETI_AUTO_ROLLBACK=false); consider POST /api/paper/params/rollback."}`, dedupeKey: `degrade:${d.from}:${d.since}:${new Date(now).toISOString().slice(0, 10)}` });
    } catch { /* the degradation check never breaks the cycle */ }
    await raiseAlerts(env as any, alerts, { fetchImpl: deps.fetchImpl, now: () => now });
  } catch { /* alerting never breaks the cycle */ }
  try { await kv.put(LASTRUN_KEY, JSON.stringify(summary)); } catch { /* the summary is informational; trading state was already persisted */ }
  return summary;
}
export async function readLastRun(env: PaperEnv): Promise<CycleSummary | null> {
  try { const v = await (env.ETI_EXECUTION_LOG as unknown as KVWithList | undefined)?.get(LASTRUN_KEY); return v ? JSON.parse(v) : null; } catch { return null; }
}
