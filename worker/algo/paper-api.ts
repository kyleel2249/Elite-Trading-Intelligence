// Authenticated paper-trading API. SIMULATED fills only: it never contacts a broker and exposes no withdrawal,
// transfer or live-mode concept. Every simulated order passes the in-process safeguards in paper.ts (kill switch,
// idempotency, limits, quantity cap, simulated balance); no external risk service is involved. Orders that should reach
// a paper broker (Alpaca Paper / Binance Testnet) go through POST /api/orders instead.
//
//   GET  /api/paper/status
//   POST /api/paper/evaluate   {symbol, strategy}               read-only legacy signal analysis; execution is retired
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
import { ParamRegistry, KVParamStore } from "./optimizer.ts";
import { fitCalibration, loadCalibration, outcomesFrom, saveCalibration } from "./calibration.ts";
import { KVPaperStore, PaperEngine, type KVLike, type PaperConfig } from "./paper.ts";
import { calibration, reportsBy, reportsByEngine, windowedReports } from "./performance.ts";
import { TRADING_SYMBOLS } from "../agents/portfolio-config.ts";

export interface PaperEnv extends ExecutionEnv, MarketEnv { ETI_PAPER_AUTOEXECUTE?: string; ETI_ROUND_TRIP_COST_BPS?: string; ETI_PAPER_RISK_FRACTION?: string; ETI_PAPER_MAX_NOTIONAL_FRACTION?: string; ETI_PAPER_MAX_OPEN_POSITIONS?: string; ETI_PAPER_MAX_DAILY_LOSS_PCT?: string; ETI_PAPER_MAX_CONSECUTIVE_LOSSES?: string; ETI_RISK_PER_TRADE?: string; ETI_RISK_MAX_NOTIONAL?: string; ETI_RISK_MAX_POSITIONS?: string; ETI_RISK_MAX_DAILY_LOSS?: string; ETI_RISK_MAX_CONSECUTIVE_LOSSES?: string }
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
  const body: any = req.method === "POST" ? await req.json().catch(() => null) : {};
  if (req.method === "POST" && (body === null || typeof body !== "object")) return reply({ error: "invalid_json_body" }, 400);
  if (path === "/api/paper/evaluate" && body?.execute === true) return reply({ error: "legacy_autonomous_trader_retired", message: "New entries are restricted to the six registered portfolio agents or authenticated manual orders.", allowedSymbols: TRADING_SYMBOLS }, 403);
  if (!env.ETI_EXECUTION_LOG) return reply({ error: "audit_log_not_configured", message: "Bind the ETI_EXECUTION_LOG KV namespace; paper state and audit trail are stored there." }, 503);
  const kv = env.ETI_EXECUTION_LOG as unknown as KVWithList, store = new KVPaperStore(kv);
  const envKill = env.ETI_KILL_SWITCH === "true";
  const engine = await PaperEngine.create(store, paperConfigFrom(env), now);
  const symbolOf = () => String(body?.symbol ?? "XAUUSDT").toUpperCase();
  const validSymbol = (s: string) => /^[A-Z0-9]{5,20}$/.test(s);

  if (path === "/api/paper/status") {
    const s = engine.state;
    return reply({ mode: "paper", simulated: true, equity: s.equity, startingEquity: engine.cfg.startingEquity, openPositions: s.positions, closedTrades: s.closed.length, killSwitch: s.killSwitch || envKill, envKillSwitch: envKill,
      safeguards: { engine: "in_process", externalRiskGateway: false }, config: engine.cfg, withdrawalPermissions: false, liveTradingAvailable: false, stateVersion: s.version,
      scheduler: { enabled: false, reason: "legacy_generic_paper_cycle_retired", lastRun: await readLastRun(env) },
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
  if (path === "/api/paper/tick") { const r = await tickSymbol(engine, env, symbol, now, deps.fetchImpl); return reply(r.body, r.status); }

  const strategy = String(body?.strategy ?? "intraday") as Strategy;
  if (!STRATEGIES.includes(strategy)) return reply({ error: "invalid_strategy", strategies: STRATEGIES }, 400);
  if (body?.execute !== undefined && typeof body.execute !== "boolean") return reply({ error: "invalid_request", message: "'execute' must be boolean" }, 400);
  const r = await evaluateSymbol(engine, env, symbol, strategy, body?.execute === true, now, deps.fetchImpl);
  return reply(r.body, r.status);
}

export interface OpResult { status: number; body: Record<string, unknown> }
/** Advance an open position with closed 1-minute bars (each bar is applied once). */
export async function tickSymbol(engine: PaperEngine, env: PaperEnv, symbol: string, now: number, fetchImpl?: typeof fetch): Promise<OpResult> {
  const p = engine.state.positions.find(x => x.symbol === symbol);
  if (!p) return { status: 200, body: { symbol, events: [], position: null, message: "No open paper position on this symbol" } };
  let m; try { m = await loadMinuteBars(env, symbol, null, now, "spot", fetchImpl); } catch (e) { return { status: 503, body: { error: "market_data_unavailable", detail: e instanceof Error ? e.message : "unknown" } }; }
  // Bars that opened before the fill are excluded (their range pre-dates the position); the partial minute containing the fill is unmonitored.
  const bars = m.bars.filter(k => k[0] >= p.openedAt).map(k => ({ ts: k[0] + 60_000, high: k[2], low: k[3], close: k[4] }));
  const pending = bars.filter(b => b.ts > (p.lastBarTs ?? p.openedAt)).length, events = await engine.processBars(symbol, bars);
  return { status: 200, body: { symbol, barsPending: pending, events, position: engine.state.positions.find(x => x.symbol === symbol) ?? null, equity: engine.state.equity, granularity: "closed 1-minute bars; stop-first when a bar touches both stop and target" } };
}
/** Read-only legacy signal analysis. The generic strategy runner has no trading authority. */
export async function evaluateSymbol(engine: PaperEngine, env: PaperEnv, symbol: string, strategy: Strategy, execute: boolean, now: number, fetchImpl?: typeof fetch): Promise<OpResult> {
  if (execute) return { status: 403, body: { error: "legacy_autonomous_trader_retired", allowedSymbols: TRADING_SYMBOLS, submitsOrder: false } };
  let active; try { active = await activeOptions(env.ETI_EXECUTION_LOG as any, () => now); } catch { return { status: 503, body: { error: "params_unavailable", message: "The parameter registry could not be read, so no new analysis or entry is made.", submitsOrder: false } }; }
  const { version, name, ...opts } = active;
  const inputs = await loadSignalInputs(env, symbol, strategy, null, now, "spot", undefined, fetchImpl);
  if ("error" in inputs) return { status: 503, body: { decision: "DATA_UNRELIABLE", ...inputs, parameters: { version, name }, executed: false, event: null, submitsOrder: false } };
  const plan = runOmnisignal({ symbol, strategy, candles: inputs.candles, depth: inputs.depth, now }, { roundTripCostBps: costBpsFrom(env), ...opts, ...expectancyOptions(await expectancyFor(env, strategy, symbol, now)) });
  const out: Record<string, unknown> = { symbol, strategy, parameters: { version, name }, plan, executed: false, event: null, submitsOrder: false };
  return { status: 200, body: out };
}

export interface CycleItem { symbol: string; action: "tick" | "evaluate"; decision?: string; event?: string; reasons?: string[]; events?: string[]; error?: string }
export interface CycleSummary { ran: boolean; reason?: string; at: string; items: CycleItem[] }
const LASTRUN_KEY = "eti:paper:lastrun";

/** One scheduled pass: manage every open position, then evaluate configured symbols. Disabled unless ETI_PAPER_SYMBOLS is set.
 *  Opening new positions additionally requires ETI_PAPER_AUTOEXECUTE=true and no kill switch; managing open positions never stops.
 *  With ETI_PAPER_SYMBOLS=ALL the symbols come from the scanned market universe, a few per run in rotation, so every pair is covered over time. */
export async function runPaperCycle(env: PaperEnv, deps: PaperDeps = {}): Promise<CycleSummary> {
  const now = (deps.now ?? Date.now)();
  return { ran: false, reason: "legacy_generic_paper_cycle_retired", at: new Date(now).toISOString(), items: [] };
}
export async function readLastRun(env: PaperEnv): Promise<CycleSummary | null> {
  try { const v = await (env.ETI_EXECUTION_LOG as unknown as KVWithList | undefined)?.get(LASTRUN_KEY); return v ? JSON.parse(v) : null; } catch { return null; }
}
