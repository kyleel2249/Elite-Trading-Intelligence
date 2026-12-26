/**
 * HTTP surface for the multi-agent system (wrapped around the existing application by worker/main.ts):
 *   GET  /agents                      Agent Intelligence Center dashboard
 *   GET  /api/agents                  roster, integration status, latest audit summary
 *   GET  /api/agents/providers        live health check of the research data providers
 *   GET|POST /api/agents/analyze      read-only analysis (providers auto-fetched unless providers=0 / providers:false)
 *   POST /api/agents/execute          bearer-authenticated; reaches /api/orders only if Commander AND Risk Manager approve and exchange filters pass
 *   GET  /api/agents/audit            bearer-authenticated; Performance Auditor over recorded decisions
 */
import { agentSchedule, MONITOR_HEARTBEAT } from "./schedule.ts";
import { internalRequest, isInternal } from "../auth/internal.ts";
import { authenticate, isOperator, rateLimit } from "../auth/session.ts";
import { AllProvidersFailed, INTERVALS, createMarketFetcher, getMarketData, providerOrder, bitgetProductFor, type BitgetProductType } from "../market.ts";
import { bitgetOnly } from "../trade-desk/instruments.ts";
import { buildOrderFlow, normalizeDepth, normalizeTrades } from "../analysis/orderflow.ts";
import type { MarketEnv, Ticker } from "../market.ts";
import { handleExecution } from "../execution.ts";
import type { ExecutionEnv } from "../execution.ts";
import { AGENT_ROSTER } from "./types.ts";
import { isAllowedPortfolioSymbol, portfolioForSymbol, TRADING_PORTFOLIOS, TRADING_SYMBOLS, tradingAssignment, tradingAssignmentByAgentId } from "./portfolio-config.ts";
import { agentRuntimeStatus } from "./health.ts";
import { demoState } from "../demo-simulator.ts";
import type { AccountState, Integrity, MarketInput, SuppliedData } from "./types.ts";
import { analyze, toDecisionRecord } from "./orchestrator.ts";
import type { AnalysisResult } from "./orchestrator.ts";
import { auditSummary, evaluateDecision } from "./controls.ts";
import type { AuditSummary, DecisionRecord, ExecutionRequest } from "./controls.ts";
import { finite } from "./math.ts";
import { fetchProviderData } from "./providers.ts";
import type { ProviderEnv, ProviderStatus } from "./providers.ts";
import { getAssets as getBitgetAssets, getOpenOrders as getBitgetOpenOrders, getPositions as getBitgetPositions } from "../bitget/api.ts";
import type { BitgetMarket } from "../bitget/api.ts";
import type { SymbolFilters } from "./filters.ts";
import { DASHBOARD_HTML } from "./dashboard.ts";
import { readAutopilotConfig, runAgentAutopilotCycle } from "./autopilot.ts";
import { CONTROL_KEY, readControl, parseControl, overrides } from "../trade-desk/control.ts";
import type { Strategy } from "../algo/timeframes.ts";
import { listAgentDecisions, persistAgentDecision, persistAgentOutcome, summarizeAgentMemory } from "./persistence.ts";
import type { AgentAuditDb, AgentDecisionSnapshot } from "./persistence.ts";

export type AgentsEnv = MarketEnv & ExecutionEnv & ProviderEnv & { ETI_PORTFOLIO_DB?: unknown; ETI_AGENT_DB?: AgentAuditDb; ETI_AGENT_AUTOPILOT_ENABLED?: string; ETI_AGENT_AUTOPILOT_CONFIG?: string; ETI_BITGET_DEMO_ENABLED?: string; ETI_BITGET_DEMO_EGRESS_VERIFIED?: string; BITGET_DEMO_API_KEY?: string; BITGET_DEMO_API_SECRET?: string; BITGET_DEMO_API_PASSPHRASE?: string };
interface App<E> { fetch(request: Request, env: E): Promise<Response> | Response }
export type MarketLoader = (env: AgentsEnv, symbol: string, interval: string, opts: { provider?: string | null; benchmark?: string | null; market?: "spot" | "futures"; category?: "spot" | "linear" | "inverse" | BitgetProductType }) => Promise<MarketInput>;
export type ProviderLoader = (env: AgentsEnv, symbol: string, now: number) => Promise<{ supplied: SuppliedData; status: ProviderStatus[] }>;
export type AccountLoader = (env: AgentsEnv, symbol: string, lastPrice: number) => Promise<{ account?: AccountState; error?: string }>;
export type FilterLoader = (symbol: string) => Promise<SymbolFilters | null>;
export interface AgentsDeps { loadMarket?: MarketLoader; loadProviders?: ProviderLoader; loadAccount?: AccountLoader; loadFilters?: FilterLoader; now?: () => number }

const HEADERS = { "content-type": "application/json; charset=utf-8", "cache-control": "no-store", "access-control-allow-origin": "*" };
const reply = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: HEADERS });
const SYMBOL = /^[A-Z0-9_]{5,24}$/, MAX_BODY = 200_000, TTL = 60 * 60 * 24 * 90;

/** Normalize only exchange-reported Bitget balances. Unknown schemas fail closed; no synthetic equity is created. */
export function normalizeBitgetAgentAccount(market: BitgetMarket, symbol: string, assets: unknown, positions: unknown = [], referencePrice = 0): AccountState | undefined {
  const rows = Array.isArray(assets) ? assets : assets && typeof assets === "object" ? [assets] : [];
  const stable = market === "usdc-futures" ? "USDC" : market === "coin-futures" ? symbol.replace(/USD$/, "") : "USDT";
  const row = (rows as any[]).find((x: any) => String(x?.marginCoin ?? x?.coin ?? x?.asset ?? "").toUpperCase() === stable) ?? rows[0] as any;
  if (!row || typeof row !== "object") return undefined;
  const pick = (...keys: string[]) => { for (const key of keys) { const n = Number((row as any)[key]); if (Number.isFinite(n) && n >= 0) return n; } return undefined; };
  let equity = pick("accountEquity", "equity", "totalEquity", "usdtEquity", "usdcEquity");
  let available = pick("available", "availableBalance", "crossedMaxAvailable", "isolatedMaxAvailable", "availableEquity");
  if (market === "coin-futures") {
    if (!(referencePrice > 0)) return undefined;
    if (equity !== undefined) equity *= referencePrice;
    if (available !== undefined) available *= referencePrice;
  }
  let positionQuantity = 0;
  if (market === "spot" || market.startsWith("margin-")) {
    const baseCoin = symbol.replace(/(USDT|USDC|USD)$/, "");
    const baseRow = (rows as any[]).find((x: any) => String(x?.coin ?? x?.asset ?? "").toUpperCase() === baseCoin);
    if (baseRow) positionQuantity = Math.max(0, Number(baseRow.available ?? baseRow.availableAmount ?? 0) || 0) + Math.max(0, Number(baseRow.frozen ?? baseRow.locked ?? 0) || 0);
    if (equity === undefined && String((row as any).coin ?? (row as any).asset ?? "").toUpperCase() === stable) {
      equity = (pick("available", "availableBalance", "availableAmount") ?? 0) + (pick("frozen", "locked", "lock", "frozenAmount") ?? 0);
    }
  } else {
    for (const p of (Array.isArray(positions) ? positions : []) as any[]) {
      if (String(p?.symbol ?? "").toUpperCase() !== symbol) continue;
      const q = Number(p?.total ?? p?.available ?? p?.size ?? 0);
      if (!Number.isFinite(q) || q <= 0) continue;
      positionQuantity += String(p?.holdSide ?? p?.posSide ?? "").toLowerCase() === "short" ? -q : q;
    }
  }
  if (!(equity !== undefined && equity > 0 && available !== undefined)) return undefined;
  // PnL, drawdown and aggregate open risk are deliberately omitted until a complete account-history reconciliation exists.
  return { equityUsd: equity, availableUsd: available, positionQuantity };
}

export function integrityFromEnv(env: ExecutionEnv): Integrity {
  return {
    killSwitch: env.ETI_KILL_SWITCH === "true", liveFlagSet: env.ETI_BITGET_LIVE_ENABLED === "true",
    auditLogConfigured: !!env.ETI_EXECUTION_LOG,
  };
}

async function bearerOk(req: Request, env: ExecutionEnv): Promise<boolean> {
  const token = env.ETI_EXECUTION_TOKEN, supplied = req.headers.get("authorization")?.replace(/^Bearer\s+/i, "");
  if (!token || !supplied || supplied.length !== token.length) return false;
  const [a, b] = await Promise.all([token, supplied].map((v) => crypto.subtle.digest("SHA-256", new TextEncoder().encode(v))));
  const x = new Uint8Array(a), y = new Uint8Array(b); let d = 0;
  for (let i = 0; i < x.length; i++) d |= x[i] ^ y[i];
  return d === 0;
}

/** Live read-only market snapshot. Throws AllProvidersFailed if candles cannot be obtained; never substitutes data. */
export const loadMarket: MarketLoader = async (env, symbol, interval, opts) => {
  const order = providerOrder(env, opts.provider ?? null), failures: Record<string, string> = {};
  const marketFetch = createMarketFetcher(env, fetch);
  const name = (e: unknown) => (e instanceof AllProvidersFailed ? "all_providers_failed" : e instanceof Error ? e.message : "unknown");
  const kP = getMarketData("klines", { symbol, interval, limit: 300, market: opts.market, category: opts.category }, order, marketFetch);
  const dP = getMarketData("depth", { symbol, interval, limit: 100, market: opts.market, category: opts.category }, order, marketFetch).catch((e) => { failures.depth = name(e); return null; });
  const tP = getMarketData("trades", { symbol, interval, limit: 100, market: opts.market, category: opts.category }, order, marketFetch).catch((e) => { failures.trades = name(e); return null; });
  const bP = opts.benchmark ? getMarketData("klines", { symbol: opts.benchmark, interval, limit: 300, market: opts.market, category: opts.category }, order, marketFetch).catch((e) => { failures.benchmark = name(e); return null; }) : Promise.resolve(null);
  const [k, d, t, b] = await Promise.all([kP, dP, tP, bP]);
  let crossCheck: MarketInput["crossCheck"] = null;
  // Forex perpetuals have a single source, so a second request would not be an independent cross-check.
  const other = bitgetOnly(symbol, opts.market) ? undefined : order.find((p) => p !== k.provider);
  if (other) {
    try { const t = await getMarketData("ticker", { symbol, interval, limit: 1, market: opts.market, category: opts.category }, [other], marketFetch); crossCheck = { provider: t.provider, price: (t.data as Ticker).lastPrice }; }
    catch (e) { failures.cross_check = name(e); }
  }
  let orderFlow: MarketInput["orderFlow"] = null;
  if (t && d && t.provider === k.provider && d.provider === k.provider) {
    try {
      const trades = normalizeTrades(t.data), depth = normalizeDepth(d.data);
      if (trades && depth) {
        const analysis = buildOrderFlow({ symbol, venue: k.provider.startsWith("bitget") ? "bitget" : "bybit", market: opts.market ?? (k.provider === "bitget_mix" || k.provider === "binance_usdm" ? "futures" : "spot"), provider: k.provider, trades, depth, candles: k.data as MarketInput["candles"], now: Date.now() });
        orderFlow = { provider: analysis.provider, generatedAt: analysis.generatedAt, tape: analysis.tape, depth: { spreadBps: analysis.depth.spreadBps, imbalance: analysis.depth.imbalance, microprice: analysis.depth.microprice, bidNotional: analysis.depth.bidNotional, askNotional: analysis.depth.askNotional }, dataQuality: { tradeAgeMs: analysis.dataQuality.tradeAgeMs, tradeCount: analysis.dataQuality.tradeCount, notes: analysis.dataQuality.notes } };
      } else failures.orderflow = "trade_or_depth_validation_failed";
    } catch (e) { failures.orderflow = name(e); }
  } else if (!t) failures.orderflow = "trade_tape_unavailable";
  else if (!d) failures.orderflow = "depth_unavailable";
  else if (t.provider !== k.provider || d.provider !== k.provider) failures.orderflow = "venue_source_mismatch";
  return { symbol, interval, candles: k.data as MarketInput["candles"], depth: d ? (d.data as MarketInput["depth"]) : null, orderFlow, provider: k.provider, fetchedAt: Date.now(), crossCheck, benchmark: b && opts.benchmark ? { symbol: opts.benchmark, candles: b.data as MarketInput["candles"] } : null, failures };
};

function parseAccount(v: unknown): AccountState | undefined {
  if (!v || typeof v !== "object") return undefined;
  const o = v as Record<string, unknown>, out: AccountState = {};
  for (const k of ["equityUsd", "availableUsd", "positionQuantity", "dailyPnlPct", "drawdownPct", "openRiskPct"] as const) { const n = finite(o[k]); if (n !== undefined) out[k] = n; }
  return out;
}
const supplied = (b: Record<string, unknown>): SuppliedData => ({ fundamentals: b.fundamentals, macro: b.macro, news: b.news, onchain: b.onchain, orderFlow: b.orderFlow });
/** Caller-supplied data always wins over provider data, key by key. */
export function mergeSupplied(provider: SuppliedData, caller: SuppliedData): SuppliedData {
  const out: SuppliedData = {};
  for (const k of ["fundamentals", "macro", "news", "onchain", "orderFlow"] as const) { const v = caller[k] !== undefined && caller[k] !== null ? caller[k] : provider[k]; if (v !== undefined) out[k] = v; }
  return out;
}

async function readBody(req: Request): Promise<Record<string, unknown> | null> {
  const text = await req.text();
  if (text.length > MAX_BODY) throw new Error("body_too_large");
  if (!text.trim()) return {};
  const j = JSON.parse(text);
  return j && typeof j === "object" && !Array.isArray(j) ? j : null;
}

async function record(env: AgentsEnv, r: AnalysisResult, executed: boolean): Promise<"d1" | "kv_fallback" | "none"> {
  if (!isAllowedPortfolioSymbol(r.symbol)) return "none";
  if (env.ETI_AGENT_DB) {
    try {
      await persistAgentDecision(env.ETI_AGENT_DB, r as unknown as AgentDecisionSnapshot, executed);
      return "d1";
    } catch { /* Fall through to the existing compact KV audit sink. */ }
  }
  if (env.ETI_EXECUTION_LOG) {
    try {
      const rec = toDecisionRecord(r, executed), inv = String(9_999_999_999_999 - Date.parse(rec.at)).padStart(13, "0");
      await env.ETI_EXECUTION_LOG.put(`agentrun:${inv}:${rec.id}`, JSON.stringify(rec), { expirationTtl: TTL });
      return "kv_fallback";
    } catch { /* Report persistence unavailable; never claim a failed write succeeded. */ }
  }
  return "none";
}

export function withAgents<E extends AgentsEnv>(base: App<E>, deps: AgentsDeps = {}): App<E> {
  const load = deps.loadMarket ?? loadMarket, clock = deps.now ?? Date.now;
  const loadProv: ProviderLoader = deps.loadProviders ?? ((env, symbol, now) => fetchProviderData(env, symbol, now));
  return {
    async fetch(request, env) {
      const url = new URL(request.url), path = url.pathname;
      if ((path === "/agents" || path === "/agents/") && request.method === "GET")
        return new Response(DASHBOARD_HTML, { headers: { "content-type": "text/html; charset=utf-8", "cache-control": "no-store", "x-content-type-options": "nosniff", "content-security-policy": "default-src 'none'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; connect-src 'self'; base-uri 'none'; frame-ancestors 'none'" } });
      if (path === "/api/autotrade") {
        if (request.method === "GET") {
          const control = await readControl(env.ETI_EXECUTION_LOG);
          const mode = control?.mode ?? "demo";
          const enabled = control?.enabled === true;
          const runtime = agentRuntimeStatus({ ...env, ETI_AGENT_AUTOPILOT_ENABLED: String(enabled), ETI_AGENT_AUTOPILOT_EXECUTION_MODE: mode === "live" ? "bitget_live" : "bitget_demo" } as any);
          return reply({ enabled, mode, schedule: "manual", control, liveBlockers: runtime.autopilot.blockers, last: null });
        }
        if (request.method !== "POST") return reply({ error: "method_not_allowed" }, 405);
        if (!env.ETI_EXECUTION_LOG) return reply({ error: "execution_audit_log_missing" }, 503);
        const auth = await authenticate(request, env, clock());
        if (!auth.master && !auth.agent && !isOperator(auth) && !auth.scopes.has("testnet")) return reply({ error: "unauthorized" }, 401);
        let body: any;
        try { body = await request.json(); } catch { return reply({ error: "invalid_json" }, 400); }
        const action = String(body?.action ?? "");
        const mode = body?.mode === "live" ? "live" : "demo";
        if (!["start", "stop", "run", "sync"].includes(action)) return reply({ error: "invalid_action" }, 400);
        if (mode === "live" && action !== "stop" && body?.confirm !== "LIVE") return reply({ error: "live_confirmation_required" }, 400);
        if (mode === "live" && !auth.master && !isOperator(auth) && !auth.agent) return reply({ error: "live_requires_operator" }, 403);
        if (mode === "demo" && !auth.master && !auth.agent && !isOperator(auth) && !auth.scopes.has("testnet")) return reply({ error: "demo_requires_exchange_session" }, 403);
        const previous = await readControl(env.ETI_EXECUTION_LOG);
        const control = parseControl({ ...(previous ?? {}), enabled: action === "stop" ? false : action === "start" ? true : previous?.enabled === true, mode, leverage: body?.leverage, marginMode: body?.marginMode, updatedAt: new Date(clock()).toISOString() })!;
        await env.ETI_EXECUTION_LOG.put(CONTROL_KEY, JSON.stringify(control), { expirationTtl: 60 * 60 * 24 * 30 });
        if (action === "stop" || action === "start" || action === "sync") return reply({ ok: true, enabled: control.enabled, mode: control.mode, control, message: action === "stop" ? "Auto-trade stopped. Existing Bitget positions remain open." : action === "start" ? "Auto-trade enabled. The mobile service triggers agent cycles until stopped." : "Agent configuration synchronized." });
        const cycleEnv = { ...env, ...overrides({ ...control, enabled: true }), ETI_BITGET_DEMO_ENABLED: env.ETI_BITGET_DEMO_ENABLED, ETI_BITGET_DEMO_EGRESS_VERIFIED: env.ETI_BITGET_DEMO_EGRESS_VERIFIED };
        const styles = Array.isArray(body?.styles) ? body.styles : ["scalping", "day_trading"];
        const results = [];
        for (const style of ["scalping", "day_trading"] as const) if (styles.includes(style)) results.push(await runAgentAutopilotCycle(cycleEnv as any, withAgents(base, deps), clock(), style));
        return reply({ ok: true, results, mode: control.mode });
      }
      if (!path.startsWith("/api/agents")) return base.fetch(request, env);
      if (request.method === "OPTIONS") return new Response(null, { status: 204, headers: { ...HEADERS, "access-control-allow-methods": "GET,POST,OPTIONS", "access-control-allow-headers": "authorization,content-type" } });
      const integrity = integrityFromEnv(env);
      const stored = async (): Promise<AuditSummary | null> => { try { return env.ETI_EXECUTION_LOG ? JSON.parse((await env.ETI_EXECUTION_LOG.get("agentaudit:summary")) || "null") : null; } catch { return null; } };

      if (path === "/api/agents/autopilot") {
        if (request.method !== "GET") return reply({ error: "method_not_allowed" }, 405);
        let latest: unknown = null, lastDispatch: unknown = null, monitor: unknown = null;
        try {
          if (env.ETI_EXECUTION_LOG) {
            const [latestRaw, heartbeatRaw, monitorRaw] = await Promise.all([
              env.ETI_EXECUTION_LOG.get("agent-autopilot:last"),
              env.ETI_EXECUTION_LOG.get("agent-autopilot:heartbeat"),
              env.ETI_EXECUTION_LOG.get(MONITOR_HEARTBEAT),
            ]);
            monitor = monitorRaw ? JSON.parse(monitorRaw) : null;
            latest = latestRaw ? JSON.parse(latestRaw) : null;
            lastDispatch = heartbeatRaw ? JSON.parse(heartbeatRaw) : null;
          }
        } catch { latest = null; lastDispatch = null; monitor = null; }
        const dispatchAt = lastDispatch && typeof lastDispatch === "object" && typeof (lastDispatch as any).at === "string" ? Date.parse((lastDispatch as any).at) : NaN;
        const lastDispatchAgeMs = Number.isFinite(dispatchAt) ? Math.max(0, clock() - dispatchAt) : null;
        const lastDispatchFresh = lastDispatchAgeMs !== null && lastDispatchAgeMs <= 10 * 60_000;
        const config = readAutopilotConfig(env);
        const enabled = env.ETI_AGENT_AUTOPILOT_ENABLED === "true";
        const latestAt = latest && typeof latest === "object" && typeof (latest as any).at === "string" ? Date.parse((latest as any).at) : NaN;
        const lastCycleAgeMs = Number.isFinite(latestAt) ? Math.max(0, clock() - latestAt) : null;
        const lastCycleFresh = lastCycleAgeMs !== null && lastCycleAgeMs <= 10 * 60_000;
        const symbols = [...TRADING_SYMBOLS];
        const strategies = [...new Set(TRADING_PORTFOLIOS.map((p) => p.strategy))];
        const portfolioStorageConfigured = !!(env.ETI_PORTFOLIO_DB || env.ETI_EXECUTION_LOG);
        const runtimeStatus = agentRuntimeStatus(env);
        const autopilotMode = runtimeStatus.autopilot.mode;
        const liveOrdersAllowed = runtimeStatus.autopilot.liveOrdersAllowed === true;
        const blockedReasons = [
          ...(!enabled ? ["autopilot_disabled"] : []),
          ...(integrity.killSwitch ? ["kill_switch_active"] : []),
          ...(!integrity.auditLogConfigured ? ["execution_audit_log_missing"] : []),
          ...(!env.ETI_AGENT_DB ? ["agent_audit_database_missing"] : []),
          ...(!portfolioStorageConfigured ? ["paper_portfolio_storage_missing"] : []),
          ...(!symbols.length ? ["no_valid_symbols"] : []),
          ...(!INTERVALS.includes(config.interval) ? ["invalid_interval"] : []),
          ...(!strategies.length || config.minStrategyAgreement > strategies.length ? ["invalid_strategy_configuration"] : []),
        ];
        return reply({
          enabled, ready: blockedReasons.length === 0, blockedReasons,
          mode: autopilotMode, executionModeRequested: runtimeStatus.autopilot.executionModeRequested, liveOrdersAllowed, liveBlockers: runtimeStatus.autopilot.blockers, killSwitch: integrity.killSwitch,
          scheduler: {
            enabled, mode: agentSchedule(env), cron: "*/15 * * * *", scalpCron: "* * * * *", cadenceMinutes: 15, scalpCadenceMinutes: 1,
            sharesCronWithUniverse: false,
            dispatchOrder: "portfolio_autopilot_only",
            dispatchRegistered: true,
          },
          lastCycleAgeMs, lastCycleFresh,
          lastDispatchAgeMs, lastDispatchFresh, lastDispatch,
          lastMonitor: monitor,
          lastCycleStatus: latest && typeof latest === "object" ? ((latest as any).skipped || ((latest as any).submitted > 0 ? ((latest as any).mode === "bitget_live" ? "live_orders_submitted" : "paper_orders_submitted") : "completed_without_orders")) : "not_observed",
          lastCycleError: latest && typeof latest === "object" ? ((latest as any).error || null) : null,
          auditLogConfigured: integrity.auditLogConfigured,
          durableAuditConfigured: !!env.ETI_AGENT_DB, portfolioStorageConfigured,
          councilRunsBeforeStrategyGates: true, recordsNoTradeDecisions: true,
          symbols, intervals: { scalping: "1m", day_trading: "15m" }, maxPerCycle: TRADING_PORTFOLIOS.length,
          minConfidence: config.minConfidence, minAgreement: config.minAgreement,
          maxPositions: config.maxPositions, strategies,
          minStrategyAgreement: 1, minOmniConfidence: config.minOmniConfidence, assignments: TRADING_PORTFOLIOS.map((p) => ({ portfolio: p.id, symbol: p.symbol, strategy: p.strategy, dayAgent: p.dayAgent, scalperAgent: p.scalpAgent })), latest,
        });
      }

      if (path === "/api/agents/runtime") {
        if (request.method !== "GET") return reply({ error: "method_not_allowed" }, 405);
        return reply(agentRuntimeStatus(env));
      }

      if (path === "/api/agents") {
        if (request.method !== "GET") return reply({ error: "method_not_allowed" }, 405);
        return reply({ schema: "eti.agents.roster/1", agents: AGENT_ROSTER, runtime: agentRuntimeStatus(env), endpoints: ["GET /agents (dashboard)", "GET /api/agents/runtime (runtime and integration readiness)", "GET|POST /api/agents/analyze", "GET /api/agents/providers", "GET /api/agents/decisions (bearer, durable D1 audit)", "GET /api/agents/insights (public-safe aggregate memory)", "POST /api/agents/execute (bearer)", "GET /api/agents/audit (bearer)"], integrity, durableAuditConfigured: !!env.ETI_AGENT_DB, fredConfigured: !!env.FRED_API_KEY, liveExecutionAllowed: agentRuntimeStatus(env).bitget.gatewayPreflightReady, riskVeto: "binding", auditSummary: await stored() });
      }

      const symbolOf = (v: unknown) => (typeof v === "string" ? v.toUpperCase() : "XAUUSDT");
      const intervalOf = (v: unknown) => (typeof v === "string" && v ? v : "1h");

      if (path === "/api/agents/providers") {
        if (request.method !== "GET") return reply({ error: "method_not_allowed" }, 405);
        const symbol = symbolOf(url.searchParams.get("symbol"));
        if (!SYMBOL.test(symbol)) return reply({ error: "invalid_symbol" }, 400);
        if (!isAllowedPortfolioSymbol(symbol)) return reply({ error: "portfolio_not_enabled", allowedSymbols: TRADING_SYMBOLS }, 403);
        try { const p = await loadProv(env, symbol, clock()); return reply({ symbol, providers: p.status, provided: Object.keys(p.supplied) }); }
        catch { return reply({ error: "provider_check_failed" }, 502); }
      }

      if (path === "/api/agents/insights") {
        if (request.method !== "GET") return reply({ error: "method_not_allowed" }, 405);
        const rawSymbol = url.searchParams.get("symbol");
        const symbol = rawSymbol ? rawSymbol.toUpperCase() : undefined;
        if (symbol && !SYMBOL.test(symbol)) return reply({ error: "invalid_symbol" }, 400);
        if (symbol && !isAllowedPortfolioSymbol(symbol)) return reply({ error: "portfolio_not_enabled", allowedSymbols: TRADING_SYMBOLS }, 403);
        if (!env.ETI_AGENT_DB) return reply({
          schema: "eti.agent.memory.summary/1", durable: false,
          reason: "durable_memory_not_configured",
          summary: { total: 0, buy: 0, sell: 0, noTrade: 0, executedPaper: 0, averageConfidence: 0, latestAt: null, symbol: symbol ?? null },
        }, 200);
        try {
          const summary = await summarizeAgentMemory(env.ETI_AGENT_DB, { symbol, since: clock() - 30 * 24 * 60 * 60 * 1000 });
          return reply({ schema: "eti.agent.memory.summary/1", durable: true, windowDays: 30, summary });
        } catch {
          return reply({ error: "agent_memory_unavailable", durable: false }, 503);
        }
      }

      if (path === "/api/agents/outcomes") {
        if (request.method !== "POST") return reply({ error: "method_not_allowed" }, 405);
        if (!(await bearerOk(request, env))) return reply({ error: "unauthorized" }, 401);
        if (!env.ETI_AGENT_DB) return reply({ error: "durable_outcomes_not_configured" }, 503);
        let body: Record<string, unknown>;
        try { const parsed = await readBody(request); if (!parsed) return reply({ error: "invalid_json" }, 400); body = parsed; }
        catch (e) { const big = e instanceof Error && e.message === "body_too_large"; return reply({ error: big ? "body_too_large" : "invalid_json" }, big ? 413 : 400); }
        if (!isAllowedPortfolioSymbol(String(body.symbol ?? ""))) return reply({ error: "portfolio_not_enabled", allowedSymbols: TRADING_SYMBOLS }, 403);
        try {
          const result = await persistAgentOutcome(env.ETI_AGENT_DB, body as any, clock());
          return reply({ schema: "eti.agent.outcome.receipt/1", durable: true, ...result }, result.status === "stored" ? 201 : 200);
        } catch (e) { return reply({ error: e instanceof Error ? e.message : "invalid_outcome" }, 400); }
      }

      if (path === "/api/agents/decisions") {
        if (request.method !== "GET") return reply({ error: "method_not_allowed" }, 405);
        if (env.ETI_OPEN_TRADING !== "true" && !(await bearerOk(request, env))) return reply({ error: "unauthorized" }, 401);
        if (!env.ETI_AGENT_DB) return reply({ error: "durable_audit_not_configured", fallback: !!env.ETI_EXECUTION_LOG }, 503);
        const rawLimit = Number(url.searchParams.get("limit") ?? 25);
        const rawBefore = url.searchParams.get("before");
        const before = rawBefore === null ? undefined : Number(rawBefore);
        const beforeId = url.searchParams.get("beforeId") ?? undefined;
        const symbol = url.searchParams.get("symbol")?.toUpperCase();
        if (!Number.isFinite(rawLimit) || (before !== undefined && (!Number.isFinite(before) || before <= 0)) || (beforeId !== undefined && (!beforeId || beforeId.length > 128 || before === undefined))) return reply({ error: "invalid_pagination" }, 400);
        if (symbol && !SYMBOL.test(symbol)) return reply({ error: "invalid_symbol" }, 400);
        if (symbol && !isAllowedPortfolioSymbol(symbol)) return reply({ error: "portfolio_not_enabled", allowedSymbols: TRADING_SYMBOLS }, 403);
        try {
          const page = await listAgentDecisions(env.ETI_AGENT_DB, { limit: rawLimit, before, beforeId, symbol });
          return reply({ schema: "eti.agent.audit.page/1", ...page, durable: true });
        } catch {
          return reply({ error: "durable_audit_unavailable", durable: false }, 503);
        }
      }

      if (path === "/api/agents/audit") {
        if (request.method !== "GET") return reply({ error: "method_not_allowed" }, 405);
        if (env.ETI_OPEN_TRADING !== "true" && !(await bearerOk(request, env))) return reply({ error: "unauthorized" }, 401);
        if (!env.ETI_EXECUTION_LOG) return reply({ error: "audit_log_not_configured" }, 503);
        // Decisions are written to D1 first and to KV only as a fallback, so the audit has to read both.
        const durable: DecisionRecord[] = [];
        let durableFailed = false;
        if (env.ETI_AGENT_DB) {
          try {
            const page = await listAgentDecisions(env.ETI_AGENT_DB, { limit: 100, actionableOnly: true });
            for (const snap of page.records as unknown as (AnalysisResult & { audit?: { executed?: boolean } })[]) durable.push(toDecisionRecord(snap, snap.audit?.executed === true));
          } catch { durableFailed = true; }
        }
        const listed = await env.ETI_EXECUTION_LOG.list({ prefix: "agentrun:", limit: 50 });
        const fallback = (await Promise.all(listed.keys.map(async (k) => JSON.parse((await env.ETI_EXECUTION_LOG!.get(k.name)) || "null") as DecisionRecord | null))).filter((x): x is DecisionRecord => !!x);
        const recs = [...new Map([...fallback, ...durable].map((r) => [r.id, r])).values()].filter((r) => isAllowedPortfolioSymbol(r.symbol));
        const pairs = [...new Set(recs.filter((r) => r.action !== "NO_TRADE").map((r) => r.symbol + "|" + r.interval))].slice(0, 5), series = new Map<string, MarketInput["candles"]>(), failures: string[] = [];
        await Promise.all(pairs.map(async (p) => { const [symbol, interval] = p.split("|"); try { const result = await getMarketData("klines", { symbol, interval, limit: 1000 }, providerOrder(env), createMarketFetcher(env, fetch)); series.set(p, result.data as MarketInput["candles"]); } catch { failures.push(p); } }));
        // Only score a decision when the candle history reaches back to it; otherwise it would be miscounted as unfilled.
        const covered = recs.filter((r) => { if (r.action === "NO_TRADE") return true; const c = series.get(r.symbol + "|" + r.interval); return !!c?.length && c[0][0] <= Date.parse(r.at); });
        const outcomes = covered.map((r) => evaluateDecision(r, series.get(r.symbol + "|" + r.interval) ?? []));
        const summary = auditSummary(recs, outcomes, clock());
        if (covered.length < recs.length) summary.notes.push(`${recs.length - covered.length} decision(s) not scored: candle history does not cover them.`);
        if (failures.length) summary.notes.push("Candle history unavailable for: " + failures.join(", "));
        if (durableFailed) summary.notes.push("D1 decision history was unavailable; only KV fallback records were audited.");
        await env.ETI_EXECUTION_LOG.put("agentaudit:summary", JSON.stringify(summary), { expirationTtl: 60 * 60 * 24 * 7 });
        return reply({ summary, outcomes });
      }

      if (path !== "/api/agents/analyze" && path !== "/api/agents/execute") return reply({ error: "not_found" }, 404);
      const isExec = path === "/api/agents/execute";
      if (isExec && request.method !== "POST") return reply({ error: "method_not_allowed" }, 405);
      if (!isExec && request.method !== "GET" && request.method !== "POST") return reply({ error: "method_not_allowed" }, 405);

      let body: Record<string, unknown> = {};
      // Analysis may read configured providers; autonomous entries are restricted to the six assignments on Bitget futures.
      const auth = isExec || request.method === "POST" ? await authenticate(request, env, clock()) : null;
      const privileged = !!auth && (auth.agent === true || isOperator(auth));
      if (isExec && !privileged && !auth?.scopes.size) return reply({ error: "unauthorized" }, 401);
      if (isExec && integrity.killSwitch) return reply({ error: "execution_disabled", reason: "Emergency kill switch is active" }, 423);
      if (request.method === "POST") {
        try { const b = await readBody(request); if (!b) return reply({ error: "invalid_json" }, 400); body = b; }
        catch (e) { const big = e instanceof Error && e.message === "body_too_large"; return reply({ error: big ? "body_too_large" : "invalid_json" }, big ? 413 : 400); }
      }
      const exReq = (body.execution && typeof body.execution === "object" ? body.execution : {}) as ExecutionRequest;
      if (isExec && !["bitget", "bitget_demo", "eti_paper"].includes(String(exReq.broker ?? ""))) return reply({ error: "legacy_broker_entries_retired", message: "Only Bitget live futures, credential-free Demo simulation, and legacy assigned internal-paper execution are enabled." }, 410);
      if (isExec && (exReq.broker === "bitget" || exReq.broker === "bitget_demo") && exReq.bitgetMarket && exReq.bitgetMarket !== "usdt-futures") return reply({ error: "portfolio_contract_type_not_enabled", required: "usdt-futures" }, 400);
      if (isExec && exReq.broker === "eti_paper") {
        const actorId = String((exReq as any).executionSource?.actorId ?? "");
        const assignment = tradingAssignmentByAgentId(actorId);
        if (!assignment || assignment.role !== "day_trader") return reply({ error: "paper_role_not_enabled", message: "Internal paper execution is reserved for the three assigned long-only day traders; short-only scalpers require live Bitget futures." }, 403);
      }
      const venueScope = !exReq.broker || exReq.broker === "eti_paper" || exReq.broker === "bitget_demo" ? "paper" : null;
      const sessionOk = !!venueScope && !!auth?.scopes.has(venueScope);
      const authed = privileged || !!auth?.open || sessionOk;
      if (isExec && !authed) return venueScope
        ? reply({ error: "environment_scope_mismatch", required_session: venueScope }, 403)
        : reply({ error: "live_requires_operator", message: "Live orders come from the Worker's agents, or from an administrator signed in with MFA (or a master API token)." }, 403);
      if (!privileged && authed && (isExec || body.record === true)) {
        const rl = await rateLimit(env, "agents:" + (auth!.refs[venueScope ?? "paper"] || "anon"), 30, 600, clock());
        if (!rl.ok) return reply({ error: "rate_limited" }, 429);
      }
      const symbol = symbolOf(request.method === "GET" ? url.searchParams.get("symbol") : body.symbol);
      const interval = intervalOf(request.method === "GET" ? url.searchParams.get("interval") : body.interval);
      if (isExec && interval !== "1m" && interval !== "15m") return reply({ error: "trading_interval_not_assigned", allowedIntervals: ["1m", "15m"] }, 400);
      const benchRaw = request.method === "GET" ? url.searchParams.get("benchmark") : body.benchmark;
      const benchmark = typeof benchRaw === "string" && benchRaw ? benchRaw.toUpperCase() : null;
      if (!SYMBOL.test(symbol) || (benchmark && !SYMBOL.test(benchmark))) return reply({ error: "invalid_symbol" }, 400);
      if (!isAllowedPortfolioSymbol(symbol)) return reply({ error: "portfolio_not_enabled", allowedSymbols: TRADING_SYMBOLS }, 403);
      if (!INTERVALS.includes(interval)) return reply({ error: "invalid_interval", intervals: INTERVALS }, 400);
      const askedProvider = request.method === "GET" ? url.searchParams.get("provider") : typeof body.provider === "string" ? body.provider : null;
      const provider = isExec && exReq.broker === "bitget" ? "bitget_mix" : (askedProvider || "bitget_mix");
      const marketKind = "futures" as const;
      const marketCategory = bitgetProductFor(symbol);

      let market: MarketInput;
      try { market = await load(env, symbol, interval, { provider, benchmark, market: marketKind, category: marketCategory }); }
      catch (e) {
        return reply({ error: "market_data_unavailable", decision: "DATA_UNRELIABLE", detail: e instanceof AllProvidersFailed ? e.attempts.map((a) => `${a.provider}:${a.errorClass}`) : "loader_error", submitsOrder: false }, 503);
      }
      const lastPrice = market.lastPrice ?? market.candles[market.candles.length - 1][4];
      const wantProviders = request.method === "GET" ? url.searchParams.get("providers") !== "0" : body.providers !== false;
      let pSup: SuppliedData = {}, pStatus: ProviderStatus[] = [];
      if (wantProviders) {
        try { const p = await loadProv(env, symbol, clock()); pSup = p.supplied; pStatus = p.status; }
        catch { pStatus = [{ provider: "providers", ok: false, latencyMs: 0, fetchedAt: new Date(clock()).toISOString(), detail: "loader_error" }]; }
      }
      let account = parseAccount(body.account), accountNote: string | undefined;
      let exchangePositions: any[] = [];

      if (exReq.broker === "bitget_demo") {
        // The simulator is the source of truth for Demo balances and positions; no exchange account is read.
        const sim = await demoState(env as any, async (s) => (s === symbol ? lastPrice : null));
        exchangePositions = sim.positions.map((p) => ({ symbol: p.symbol, total: p.quantity, holdSide: p.direction }));
        const held = sim.positions.find((p) => p.symbol === symbol);
        account = { equityUsd: sim.account.equity, availableUsd: sim.account.available, positionQuantity: held ? (held.direction === "long" ? held.quantity : -held.quantity) : 0, dailyPnlPct: 0, drawdownPct: 0, openRiskPct: 0 };
      }

      if (authed && exReq.broker === "bitget") {
        const selectedMarket = "usdt-futures" as BitgetMarket;
        try {
          const assets = await getBitgetAssets(env as any, selectedMarket);
          exchangePositions = selectedMarket.endsWith("futures") ? await getBitgetPositions(env as any, selectedMarket) : [];
          const exchangeAccount = normalizeBitgetAgentAccount(selectedMarket, symbol, assets, exchangePositions, lastPrice);
          if (!exchangeAccount) throw new Error("bitget_account_schema_unrecognized");
          account = exchangeAccount; // Live risk always uses server-read balances, never client-entered equity.
        } catch (e) { account = undefined; accountNote = e instanceof Error ? e.message : "bitget_account_unavailable"; }
      }

      const audit = await stored(), maxQty = Number(env.ETI_MAX_ORDER_QUANTITY ?? "100");
      const result = analyze({ market, supplied: mergeSupplied(pSup, supplied(body)), account, integrity, audit, strategy: portfolioForSymbol(symbol)?.strategy as Strategy | undefined, execution: isExec ? exReq : undefined, maxOrderQuantity: Number.isFinite(maxQty) && maxQty > 0 ? maxQty : undefined, now: clock() });

      if (!isExec) {
        // D1 writes are opt-in and bearer-authenticated to prevent public analysis requests from exhausting storage.
        const requested = request.method === "POST" && authed && body.record === true;
        const persistence = requested ? await record(env, result, false).catch(() => "none" as const) : "none";
        return reply({ ...result, providers: pStatus, recorded: persistence !== "none", auditPersistence: requested ? persistence : "not_requested" });
      }

      // Execution path: the Risk Manager's veto is structural: no ticket exists unless risk.approved.
      const block = async (reasons: string[]) => {
        const auditPersistence = await record(env, result, false).catch(() => "none" as const);
        return reply({ error: "blocked_by_agents", auditPersistence, vetoedBy: result.decision.vetoedBy, action: result.decision.action, reasons, accountNote, decision: result.decision, execution: result.execution, risk: result.risk }, 409);
      };
      if (!result.decision.executionEligible || !result.execution.eligible || !result.execution.ticket)
        return block(result.decision.vetoedBy ? result.risk?.vetoes ?? [] : result.execution.blockers.length ? result.execution.blockers : result.decision.rationale);
      const assignment = tradingAssignment(symbol, interval === "1m" ? "scalping" : "day_trading");
      if (!assignment) return block(["portfolio_agent_assignment_missing"]);
      if (result.decision.action !== assignment.side) return block(["assigned_agent_direction_mismatch"]);
      let ticket = result.execution.ticket; const adjustments: string[] = [];
      if (String(ticket.side).toUpperCase() !== assignment.side) return block(["execution_ticket_direction_mismatch"]);
      ticket = Object.assign({}, ticket, {
        interval: assignment.interval,
        strategyId: assignment.strategy,
        executionSource: { actorType: "automation", actorId: assignment.agentId, sourceName: assignment.portfolioLabel + " " + assignment.role, strategyId: assignment.strategy, triggerReason: "Assigned " + assignment.role + " " + assignment.side + " strategy for " + assignment.portfolioLabel },
      }) as typeof ticket;
      if ((ticket.broker === "bitget" || ticket.broker === "bitget_demo") && (ticket.bitgetMarket ?? "usdt-futures").endsWith("futures") && (ticket.tradeSide ?? "open") !== "close") {
        const existingPosition = exchangePositions.some((p: any) => String(p.symbol ?? "").toUpperCase() === symbol && Number(p.total ?? p.size ?? 0) > 0);
        if (existingPosition || Math.abs(account?.positionQuantity ?? 0) > 0) return block(["futures_position_already_open"]);
        let openOrders: any[];
        // Demo orders fill immediately, so it never has resting orders (and needs no exchange credentials).
        try { openOrders = ticket.broker === "bitget_demo" ? [] : await getBitgetOpenOrders(env as any, ticket.bitgetMarket as BitgetMarket); }
        catch { return block(["bitget_open_orders_unavailable"]); }
        if (openOrders.some((o: any) => String(o.symbol ?? "").toUpperCase() === symbol && Number(o.leavesQty ?? o.qty ?? 0) > 0)) return block(["futures_order_already_open"]);
      }
      adjustments.push("Bitget futures contract precision, margin, leverage, notional and exchange limits are validated by the live adapter.");
      const liveBitget = ticket.broker === "bitget" || ticket.broker === "bitget_demo";
      const liveOidDigest = liveBitget ? await crypto.subtle.digest("SHA-256", new TextEncoder().encode(ticket.clientOrderId)) : null;
      const liveOid = liveOidDigest ? "eti" + Array.from(new Uint8Array(liveOidDigest).slice(0, 12)).map((v) => v.toString(16).padStart(2, "0")).join("") : null;
      const liveBody = liveBitget ? { ...ticket, clientOrderId: liveOid, bitgetMarket: ticket.bitgetMarket ?? "usdt-futures", leverage: ticket.leverage ?? 1, marginMode: ticket.marginMode ?? "isolated", tradeSide: ticket.tradeSide ?? "open", reduceOnly: ticket.reduceOnly === true, referencePrice: lastPrice, referencePriceTimestamp: market.fetchedAt } : ticket;
      const orderHeaders = new Headers({ "content-type": "application/json" });
      for (const name of ["authorization", "cookie", "origin", "sec-fetch-site"]) { const value = request.headers.get(name); if (value) orderHeaders.set(name, value); }
      const orderUrl = new URL(liveBitget ? "/api/orders/live" : "/api/orders", request.url).toString();
      const orderInit = { method: "POST", headers: orderHeaders, body: JSON.stringify(liveBody) };
      const order = internalRequest(orderUrl, orderInit);
      const res = await handleExecution(order, env);
      const brokerBody = await res.json().catch(() => ({}));
      const auditPersistence = await record(env, result, res.status === 201).catch(() => "none" as const);
      return reply({ ok: res.status === 201, auditPersistence, status: res.status, broker: brokerBody, decision: result.decision, risk: result.risk, ticket, adjustments, accountNote }, res.status);
    },
  };
}
