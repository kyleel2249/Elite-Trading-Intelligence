/**
 * Scheduled deterministic multi-agent autopilot.
 * Runs separate one-minute short-scalping and fifteen-minute long day-trading profiles.
 * Demo mode uses the credential-free internal futures simulator for both long and short agents.
 * Live orders require all Worker, account, exchange, audit and kill-switch gates.
 */
import { internalRequest } from "../auth/internal.ts";
import { demoPositions, demoState } from "../demo-simulator.ts";
import { ensureInit } from "../portfolio/engine.ts";
import { openStore } from "../portfolio/store.ts";
import { bitgetCreds, getOpenOrders, getPositions } from "../bitget/api.ts";
import type { BitgetMarket } from "../bitget/api.ts";
import type { ExecutionEnv } from "../execution.ts";
import { saveReports } from "../trade-desk/intelligence.ts";
import { TRADING_PORTFOLIOS, TRADING_SYMBOLS, tradingAssignment } from "./portfolio-config.ts";

/** Agreement is signed by direction; strength is its absolute magnitude. */
export function agreementMagnitudeMeetsThreshold(agreement: number, minimum: number): boolean {
  return Number.isFinite(agreement) && Number.isFinite(minimum) && minimum >= 0 && Math.abs(agreement) >= minimum;
}

export interface AgentAutopilotEnv extends ExecutionEnv {
  ETI_PORTFOLIO_DB?: any;
  ETI_AGENT_DB?: any;
  ETI_AGENT_AUTOPILOT_ENABLED?: string;
  ETI_AGENT_AUTOPILOT_CONFIG?: string;
  BITGET_DEMO_TRADING?: string;
  ETI_BITGET_DEMO_ENABLED?: string;
  ETI_BITGET_DEMO_EGRESS_VERIFIED?: string;
  ETI_AGENT_AUTOPILOT_EXECUTION_MODE?: string;
  ETI_AGENT_AUTOPILOT_LEVERAGE?: string;
  ETI_AGENT_AUTOPILOT_MARGIN_MODE?: string;
}
type App = { fetch(request: Request, env: any): Promise<Response> | Response };
export interface AutopilotLiveState { positions: any[]; orders: any[] }
export interface AutopilotDeps {
  loadBitgetState?: (env: AgentAutopilotEnv, market: BitgetMarket) => Promise<AutopilotLiveState>;
  /** Phone-direct: run every gate, but return order intents for the phone to sign and send. Nothing is sent from here. */
  phone?: { accountFor: (symbol: string) => Record<string, number> | undefined };
}
function autopilotMode(env: AgentAutopilotEnv) {
  const demoRequested = env.ETI_AGENT_AUTOPILOT_EXECUTION_MODE === "bitget_demo";
  const liveRequested = env.ETI_AGENT_AUTOPILOT_EXECUTION_MODE === "bitget_live";
  const creds = bitgetCreds(env as any);
  const ready = demoRequested
    ? !!env.ETI_AGENT_DB && !!env.ETI_EXECUTION_LOG && env.ETI_KILL_SWITCH !== "true"
    : liveRequested && env.ETI_BITGET_LIVE_ENABLED === "true" && env.ETI_BITGET_EGRESS_VERIFIED === "true" && creds.complete && !!env.ETI_AGENT_DB && !!env.ETI_EXECUTION_LOG && env.ETI_KILL_SWITCH !== "true";
  return { mode: demoRequested ? "bitget_demo" : liveRequested ? "bitget_live" : "internal_paper_only", liveOrdersAllowed: ready };
}
async function loadBitgetState(env: AgentAutopilotEnv, market: BitgetMarket): Promise<AutopilotLiveState> {
  const [positions, orders] = await Promise.all([getPositions(env as any, market), getOpenOrders(env as any, market)]);
  return { positions: Array.isArray(positions) ? positions : [], orders: Array.isArray(orders) ? orders : [] };
}
export const AGENT_AUTOPILOT_CRON = "*/15 * * * *";
export const AGENT_AUTOPILOT_SCALP_CRON = "* * * * *";
export const AGENT_AUTOPILOT_DAY_CRON = "*/15 * * * *";
const ALLOWED_INTERVALS = new Set(["1m", "3m", "5m", "15m", "30m", "1h", "4h", "1d"]);
const clamp = (n: number, lo: number, hi: number) => Math.min(hi, Math.max(lo, n));
const num = (v: unknown, fallback = 0) => Number.isFinite(Number(v)) ? Number(v) : fallback;
const json = (x: unknown) => JSON.stringify(x);
const envNum = (v: string | undefined, fallback: number, lo: number, hi: number) => clamp(num(v, fallback), lo, hi);

export interface AutopilotConfig {
  symbols: string; interval: string; maxPerCycle: number; minConfidence: number; minAgreement: number;
  maxPositions: number; strategies: string; minStrategyAgreement: number; minOmniConfidence: number;
}
export function autopilotSlot(style: "scalping" | "day_trading", now: number) { return Math.floor(now / (style === "scalping" ? 60_000 : 900_000)); }

export function autopilotTradingProfile(style: "scalping" | "day_trading") {
  return { style, interval: style === "scalping" ? "1m" : "15m" } as const;
}

export function readAutopilotConfig(env: AgentAutopilotEnv): AutopilotConfig {
  let raw: any = {};
  try { raw = JSON.parse(env.ETI_AGENT_AUTOPILOT_CONFIG || "{}"); } catch { raw = {}; }
  const value = (key: keyof AutopilotConfig, fallback: unknown) => raw[key] ?? fallback;
  return {
    symbols: TRADING_SYMBOLS.join(","),
    interval: "15m",
    maxPerCycle: TRADING_PORTFOLIOS.length,
    minConfidence: envNum(String(value("minConfidence", 0.65)), 0.65, 0.5, 0.95),
    minAgreement: envNum(String(value("minAgreement", 0.65)), 0.65, 0.5, 0.95),
    maxPositions: envNum(String(value("maxPositions", 3)), 3, 1, 3),
    strategies: [...new Set(TRADING_PORTFOLIOS.map((p) => p.strategy))].join(","),
    minStrategyAgreement: 1,
    minOmniConfidence: envNum(String(value("minOmniConfidence", 60)), 60, 40, 95),
  };
}

const ASSUMED_RISK_FRACTION = 0.02;

function accountFromLedger(ledger: any, symbol: string, now: number) {
  const cash = Number(ledger.cash), start = Number(ledger.startingBalance);
  if (!Number.isFinite(cash) || !Number.isFinite(start) || start <= 0) return null;
  const positions = Object.values(ledger.positions ?? {}) as any[];
  const equity = cash + positions.reduce((s, p) => s + Number(p.qty || 0) * Number(ledger.marks?.[p.symbol] || p.avgEntry || 0), 0);
  if (!(equity > 0) || !Number.isFinite(equity)) return null;
  const today = new Date(now); const midnight = Date.UTC(today.getUTCFullYear(), today.getUTCMonth(), today.getUTCDate());
  const points = (ledger.curve ?? []).filter((p: any) => Number(p.t) >= midnight && Number(p.equity) > 0);
  const dayStart = points.length ? Number(points[0].equity) : start;
  const peak = Math.max(start, ...(ledger.curve ?? []).map((p: any) => Number(p.equity) || 0));
  let openRiskUsd = 0;
  const unknownStop = false;
  for (const p of positions) {
    // No stop loss is held (TPSL only), so an open position counts an assumed share of its cost as risk.
    openRiskUsd += Math.max(0, Number(p.avgEntry || 0) * Number(p.qty || 0)) * ASSUMED_RISK_FRACTION;
  }
  return {
    equityUsd: equity, availableUsd: Math.max(0, cash),
    positionQuantity: Number(ledger.positions?.[symbol]?.qty || 0),
    dailyPnlPct: ((equity - dayStart) / dayStart) * 100,
    drawdownPct: ((peak - equity) / peak) * 100,
    openRiskPct: (openRiskUsd / equity) * 100,
    unknownOpenRisk: unknownStop,
    openPositions: positions.length,
  };
}

/** Persist early scheduler/preflight outcomes so the dashboard never keeps showing an old successful cycle. */
async function skippedResult(env: AgentAutopilotEnv, disabled: { enabled: boolean; mode: string; liveOrdersAllowed: boolean }, reason: string, now: number) {
  const summary = { ...disabled, at: new Date(now).toISOString(), submitted: 0, evaluated: 0, outcomes: [], skipped: reason };
  if (env.ETI_EXECUTION_LOG) await env.ETI_EXECUTION_LOG.put("agent-autopilot:last", json(summary), { expirationTtl: 60 * 60 * 24 * 30 }).catch(() => undefined);
  return summary;
}

/** Schedule independent one-minute scalping and fifteen-minute intraday cycles. */
export function scheduleAgentAutopilot(cron: string | undefined, env: AgentAutopilotEnv, app: App, ctx: { waitUntil(promise: Promise<unknown>): void }): boolean {
  if (cron !== AGENT_AUTOPILOT_SCALP_CRON && cron !== AGENT_AUTOPILOT_DAY_CRON) return false;
  const style = cron === AGENT_AUTOPILOT_SCALP_CRON ? "scalping" : "day_trading";
  ctx.waitUntil((async () => {
    const startedAt = new Date().toISOString();
    const writeHeartbeat = async (value: Record<string, unknown>) => {
      if (env.ETI_EXECUTION_LOG) await env.ETI_EXECUTION_LOG.put("agent-autopilot:heartbeat", json(value), { expirationTtl: 60 * 60 * 24 * 30 }).catch(() => undefined);
    };
    const mode = autopilotMode(env);
    // Persist dispatch before doing expensive analysis. This distinguishes a missing Cron Trigger
    // from a slow or failed cycle, even when the final summary has not yet been written.
    await writeHeartbeat({ status: "started", cron, at: startedAt, enabled: env.ETI_AGENT_AUTOPILOT_ENABLED === "true", ...mode });
    try {
      const result = await runAgentAutopilotCycle(env, app, Date.now(), style);
      const completedAt = new Date().toISOString();
      await writeHeartbeat({
        status: "completed", cron, at: startedAt, completedAt,
        enabled: (result as any).enabled === true, mode: (result as any).mode, liveOrdersAllowed: (result as any).liveOrdersAllowed === true,
        submitted: Number((result as any).submitted || 0), evaluated: Number((result as any).evaluated || 0),
        skipped: (result as any).skipped || null,
      });
      if ((result as any).submitted) console.log("agent autopilot orders", (result as any).mode, (result as any).submitted, "evaluated", (result as any).evaluated);
      else console.log("agent autopilot cycle completed without orders", (result as any).skipped || (result as any).evaluated || 0);
    } catch (e) {
      const message = e instanceof Error ? e.message : "unknown_error";
      const completedAt = new Date().toISOString();
      const failure = { enabled: env.ETI_AGENT_AUTOPILOT_ENABLED === "true", ...mode, at: startedAt, completedAt, submitted: 0, evaluated: 0, outcomes: [], skipped: "cycle_error", error: message };
      await writeHeartbeat({ status: "failed", cron, at: startedAt, completedAt, enabled: failure.enabled, mode: failure.mode, liveOrdersAllowed: failure.liveOrdersAllowed, error: message });
      if (env.ETI_EXECUTION_LOG) await env.ETI_EXECUTION_LOG.put("agent-autopilot:last", json(failure), { expirationTtl: 60 * 60 * 24 * 30 }).catch(() => undefined);
      console.error("agent autopilot cycle failed", failure.error);
    }
  })());
  return true;
}

/** Runs one bounded batch. A run is a no-op unless explicitly enabled in Worker configuration. */
export async function runAgentAutopilotCycle(env: AgentAutopilotEnv, app: App, now = Date.now(), style: "scalping" | "day_trading" = "day_trading", deps: AutopilotDeps = {}) {
  const mode = autopilotMode(env);

  const phone = deps.phone;
  if (phone) { mode.mode = "bitget_live"; mode.liveOrdersAllowed = false; }
  const liveMode = mode.mode === "bitget_live";
  const demoMode = mode.mode === "bitget_demo";
  const exchangeMode = liveMode || demoMode;
  const disabled = { enabled: env.ETI_AGENT_AUTOPILOT_ENABLED === "true", ...mode, tradingStyle: style };
  if (!disabled.enabled) return skippedResult(env, disabled, "autopilot_disabled", now);
  if (env.ETI_KILL_SWITCH === "true") return skippedResult(env, disabled, "kill_switch_active", now);
  if (style === "scalping" && now % 900_000 < 60_000) return skippedResult(env, disabled, "intraday_cycle_reserved_slot", now);
  if (!env.ETI_EXECUTION_LOG) return skippedResult(env, disabled, "audit_log_missing", now);
  if (exchangeMode && !phone && !env.ETI_AGENT_DB) return skippedResult(env, disabled, "agent_audit_database_missing", now);
  if (exchangeMode && !phone && !mode.liveOrdersAllowed) return skippedResult(env, disabled, demoMode ? "bitget_demo_gates_not_ready" : "bitget_live_gates_not_ready", now);
  if (!exchangeMode && !env.ETI_PORTFOLIO_DB && !env.ETI_EXECUTION_LOG) return skippedResult(env, disabled, "portfolio_storage_missing", now);

  const config = readAutopilotConfig(env);
  const symbols = [...TRADING_SYMBOLS];
  const profile = autopilotTradingProfile(style);
  const interval = profile.interval;
  if (!ALLOWED_INTERVALS.has(interval)) return skippedResult(env, disabled, "invalid_interval", now);
  const maxPerCycle = TRADING_PORTFOLIOS.length;
  const minConfidence = config.minConfidence, minAgreement = config.minAgreement;
  const maxPositions = Math.floor(config.maxPositions);
  const strategies = [...new Set(TRADING_PORTFOLIOS.map((p) => p.strategy))];
  const minStrategyAgreement = 1;
  const minOmniConfidence = config.minOmniConfidence;
  if (!symbols.length) return skippedResult(env, disabled, "no_valid_symbols", now);
  const bitgetMarket: BitgetMarket = "usdt-futures";
  if (!strategies.length || minStrategyAgreement > strategies.length) return skippedResult(env, disabled, "invalid_strategy_configuration", now);

  // Live futures cycles must not touch the internal-paper D1 ledger. Paper-only state is loaded
  // only for the day-trader paper profile; this prevents redundant D1 reads/writes on live scans.
  const store = exchangeMode ? null : openStore(env as any, "internal_paper");
  if (!exchangeMode && !store) return skippedResult(env, disabled, "portfolio_storage_missing", now);
  if (store) await ensureInit(env as any, now);
  const ledgerResult = store ? await store.ledgerFast(now) : null;
  const ledger: any = ledgerResult?.ledger ?? { positions: {}, orders: {} };
  const accountBySymbol = (symbol: string) => store ? accountFromLedger(ledger, symbol, now) : null;
  const activePositions = Object.values(ledger.positions ?? {}).filter((p: any) => Number(p.qty) > 0);
  const activeOrders = Object.values(ledger.orders ?? {}).filter((o: any) => ["pending", "open", "partially_filled"].includes(o.status));
  const pendingEntryCount = activeOrders.filter((o: any) => o.side === "buy").length;
  let liveState: AutopilotLiveState = { positions: [], orders: [] };
  if (exchangeMode) {
    if (demoMode) liveState = { positions: (await demoPositions(env as any)).map((p) => ({ symbol: p.symbol, total: p.quantity, holdSide: p.direction })), orders: [] };
    else try { liveState = await (deps.loadBitgetState ?? loadBitgetState)(env, bitgetMarket); }
    catch (e) { return skippedResult(env, disabled, "bitget_account_state_unavailable:" + (e instanceof Error ? e.message : "unknown"), now); }
  }
  const livePositions = liveState.positions.filter((p: any) => Number(p.total ?? p.size ?? p.available ?? 0) > 0);
  const livePositionSymbols = new Set(livePositions.map((p: any) => String(p.symbol ?? "").toUpperCase()));
  const liveOrderSymbols = new Set(liveState.orders.filter((o: any) => Number(o.leavesQty ?? o.qty ?? 0) > 0).map((o: any) => String(o.symbol ?? "").toUpperCase()));
  const liveActiveSymbols = new Set([...livePositionSymbols, ...liveOrderSymbols]);
  const slot = autopilotSlot(style, now);
  const outcomes: any[] = [];
  let submitted = 0;
  const evidence = new Map<string, { analysis?: any; liquidity?: any; execution?: any }>();
  const scheduledSymbols = [...symbols];
  for (const symbol of scheduledSymbols) {
    const assignment = tradingAssignment(symbol, style)!;
    const pairStrategy = assignment.strategy;
    const recordOutcome = (value: Record<string, unknown>) => outcomes.push({ portfolio: assignment.portfolioId, agentId: assignment.agentId, role: assignment.role, assignedSide: assignment.side, strategy: pairStrategy, symbol, ...value });
    // Paper runs claim separately, so an on-demand demo run can never take the live schedule's slot.
    const claim = "agent-autopilot:slot:" + (exchangeMode ? (demoMode ? "demo:" : "") : "paper:") + symbol + ":" + interval + ":" + slot;
    if (await env.ETI_EXECUTION_LOG.get(claim)) { recordOutcome({ symbol, status: "skipped", reason: "already_processed_this_slot" }); continue; }
    // Claim before analysis; a duplicate cron delivery must not submit a second order.
    await env.ETI_EXECUTION_LOG.put(claim, "running", { expirationTtl: 60 * 60 * 24 * 3 });
    try {
      const account = exchangeMode ? undefined : accountBySymbol(symbol);
      const clientOrderId = ("eti-" + symbol + "-" + slot).slice(0, 36);
      const body: Record<string, unknown> = { symbol, interval, strategy: pairStrategy, provider: "bitget", market: "futures" };
      if (phone) { const own = phone.accountFor(symbol); if (own) body.account = own; }
      else if (exchangeMode) body.execution = { broker: demoMode ? "bitget_demo" : "bitget", marketDataProvider: "bitget", bitgetMarket, leverage: envNum(env.ETI_AGENT_AUTOPILOT_LEVERAGE, 1, 1, 20), marginMode: env.ETI_AGENT_AUTOPILOT_MARGIN_MODE === "crossed" ? "crossed" : "isolated", tradeSide: "open", reduceOnly: false };
      if (account) body.account = {
        equityUsd: account.equityUsd, availableUsd: account.availableUsd,
        positionQuantity: account.positionQuantity, dailyPnlPct: account.dailyPnlPct,
        drawdownPct: account.drawdownPct, openRiskPct: account.openRiskPct,
      };
      else if (demoMode) {
        const sim = (await demoState(env as any)).account;
        body.account = { equityUsd: sim.equity, availableUsd: sim.available, positionQuantity: 0, dailyPnlPct: 0, drawdownPct: 0, openRiskPct: 0 };
      }
      const headers = { "content-type": "application/json" };
      const paperExpectedAction = assignment.side;
      const accountPayload = body.account as Record<string, number> | undefined;
      if (accountPayload && paperExpectedAction === "SELL" && account) accountPayload.availableUsd = account.equityUsd;
      // Run the deterministic evidence-analysis and independent risk/security controls first for every scheduled symbol.
      // Authenticated opt-in recording keeps every automatic decision (including NO_TRADE)
      // in the durable D1 archive before any strategy gate can short-circuit the cycle.
      const preflightBody = { ...body, record: true };
      const preflight = await app.fetch(internalRequest("https://eti.internal/api/agents/analyze", { method: "POST", headers, body: json(preflightBody) }), env);
      const analysis: any = await preflight.json().catch(() => ({}));
      const seen: { analysis?: any; liquidity?: any; execution?: any } = { analysis };
      evidence.set(symbol, seen);
      const decision = analysis.decision, confidence = Number(decision?.confidence || 0), agreement = Number(decision?.consensus?.agreement || 0);
      const tradeAction = assignment.side;
      const actionAllowed = decision?.action === tradeAction;
      const councilApproved = preflight.ok && actionAllowed
        && confidence >= minConfidence && agreementMagnitudeMeetsThreshold(agreement, minAgreement)
        && analysis.risk?.approved === true && !["high", "critical"].includes(analysis.security?.severity);
      const councilDiagnostics = {
        rationale: decision?.rationale || [],
        vetoedBy: decision?.vetoedBy || null,
        proposalAvailable: !!decision?.proposal,
        consensus: decision?.consensus || null,
        deliberation: analysis.deliberation ? {
          direction: analysis.deliberation.direction, reason: analysis.deliberation.reason,
          coverage: analysis.deliberation.coverage, participating: analysis.deliberation.participating,
          abstaining: analysis.deliberation.abstaining,
        } : null,
        risk: analysis.risk ? {
          decision: analysis.risk.decision, approved: analysis.risk.approved, vetoes: analysis.risk.vetoes || [],
          failedChecks: (analysis.risk.checks || []).filter((x: any) => !x.passed).map((x: any) => ({ id: x.id, severity: x.severity, detail: x.detail })),
        } : null,
        dataQuality: analysis.dataQuality || null,
        reports: Array.isArray(analysis.reports) ? analysis.reports.map((x: any) => ({
          agent: x.agent, status: x.status, stance: x.stance, confidence: x.confidence,
          summary: x.summary, missingInputs: x.missingInputs || [],
        })) : [],
      };
      if (!councilApproved) {
        recordOutcome({
          symbol, status: "no_trade", action: decision?.action || "NO_TRADE",
          reason: !preflight.ok ? "agent_analysis_unavailable" : decision?.vetoedBy || "agent_council_or_risk_gate_not_met",
          ...(!preflight.ok ? { analysisFailure: {
            httpStatus: preflight.status,
            error: typeof analysis.error === "string" ? analysis.error : "analysis_request_failed",
            detail: analysis.detail ?? analysis.message ?? null,
            dataQuality: analysis.dataQuality ?? null,
          } } : {}),
          councilDiagnostics, downstreamChecksSkipped: true,
          council: { action: decision?.action || "NO_TRADE", confidence, agreement, riskApproved: analysis.risk?.approved === true, security: analysis.security?.severity || "unknown", auditPersistence: analysis.auditPersistence || "unknown" },
          vetoes: analysis.risk?.vetoes || [],
        });
        continue;
      }

      // Only run expensive downstream gates after the council and Risk Manager approve a direction.
      // These checks can veto a candidate but can never revive a rejected council decision.
      let liquidityFvg: any = null, liquidityFvgHttpStatus = 0;
      try {
        const lfUrl = "https://eti.internal/api/analysis/liquidity-fvg?symbol=" + encodeURIComponent(symbol) + "&timeframe=" + encodeURIComponent(interval) + "&venue=bitget&market=futures";
        const lfResponse = await app.fetch(new Request(lfUrl), env);
        liquidityFvgHttpStatus = lfResponse.status;
        liquidityFvg = await lfResponse.json().catch(() => null);
      } catch { liquidityFvg = null; }
      seen.liquidity = liquidityFvg;
      const liquidityFvgApproved = liquidityFvgHttpStatus >= 200 && liquidityFvgHttpStatus < 300
        && liquidityFvg?.autopilotEligible === true && liquidityFvg?.direction === tradeAction
        && liquidityFvg?.safety?.submitsOrder === false && liquidityFvg?.safety?.bypassesRiskManager === false;

      const strategyResults: any[] = [];
      for (const strategy of [pairStrategy]) {
        try {
          const u = "https://eti.internal/api/omnisignal?symbol=" + encodeURIComponent(symbol) + "&strategy=" + encodeURIComponent(strategy) + "&engines=swift,gainz&venue=bitget&market=futures";
          const response = await app.fetch(new Request(u), env);
          const result: any = await response.json().catch(() => ({}));
          strategyResults.push({ strategy, httpStatus: response.status, decision: result.decision || "DATA_UNRELIABLE", tradeable: result.tradeable === true, confidence: Number(result.confidence || 0), hardFailures: result.validation?.hardFailures || [], error: result.error || null });
        } catch (e) {
          strategyResults.push({ strategy, httpStatus: 0, decision: "DATA_UNRELIABLE", tradeable: false, confidence: 0, hardFailures: ["provider_request_failed"], error: e instanceof Error ? e.message : "unknown_error" });
        }
      }
      const alignedStrategies = strategyResults.filter(x => x.httpStatus >= 200 && x.httpStatus < 300 && x.tradeable && x.decision === tradeAction && x.confidence >= minOmniConfidence && x.hardFailures.length === 0);
      const councilSummary = {
        action: decision.action, confidence, agreement,
        riskApproved: analysis.risk?.approved === true, security: analysis.security?.severity || "unknown",
        auditPersistence: analysis.auditPersistence || "unknown", councilDiagnostics,
        liquidityFvg: { eligible: liquidityFvgApproved, direction: liquidityFvg?.direction || "WAIT", score: Number(liquidityFvg?.score || 0), manipulationRisk: liquidityFvg?.manipulation?.level || "unavailable", blocks: liquidityFvg?.blocks || ["Liquidity-FVG analysis unavailable"], httpStatus: liquidityFvgHttpStatus },
      };
      if (!liquidityFvgApproved) {
        recordOutcome({ symbol, status: "no_trade", action: "WAIT", reason: "liquidity_fvg_gate_not_met", council: councilSummary, liquidityFvg: liquidityFvg ? { direction: liquidityFvg.direction, score: liquidityFvg.score, manipulation: liquidityFvg.manipulation, blocks: liquidityFvg.blocks } : null, strategies: strategyResults });
        continue;
      }
      if (alignedStrategies.length < minStrategyAgreement) {
        recordOutcome({ symbol, status: "no_trade", action: tradeAction, reason: "omnisignal_strategy_consensus_not_met", council: councilSummary, alignedStrategies: alignedStrategies.length, required: minStrategyAgreement, strategies: strategyResults });
        continue;
      }
      if (exchangeMode) {
        const liveLock = "agent-autopilot:live-lock:" + symbol;
        if (await env.ETI_EXECUTION_LOG.get(liveLock)) { recordOutcome({ symbol, status: "skipped", reason: "live_symbol_lock_active" }); continue; }
        await env.ETI_EXECUTION_LOG.put(liveLock, clientOrderId, { expirationTtl: 55 });
        if (livePositionSymbols.has(symbol)) { recordOutcome({ symbol, status: "skipped", reason: "live_position_already_open", council: councilSummary, strategies: strategyResults }); continue; }
        if (liveOrderSymbols.has(symbol)) { recordOutcome({ symbol, status: "skipped", reason: "live_order_already_open", council: councilSummary, strategies: strategyResults }); continue; }
        if (liveActiveSymbols.size + submitted >= maxPositions) { recordOutcome({ symbol, status: "skipped", reason: "max_live_positions", council: councilSummary, strategies: strategyResults }); continue; }
      } else {
        // The internal-paper ledger is spot/long-only. Never translate a SELL-only futures scalper
        // assignment into a paper BUY or a spot sell-to-close. Short scalping is enabled only on
        // the explicitly configured Bitget USDT-futures live route.
        if (assignment.side === "SELL") {
          recordOutcome({ symbol, status: "blocked", reason: "short_scalping_requires_bitget_live_futures", assignedSide: assignment.side, council: councilSummary, strategies: strategyResults });
          continue;
        }
        if (!account) { recordOutcome({ symbol, status: "blocked", reason: "paper_account_unavailable", council: councilSummary, strategies: strategyResults }); continue; }
        if (activeOrders.some((o: any) => o.symbol === symbol)) { recordOutcome({ symbol, status: "skipped", reason: "active_order_already_exists", council: councilSummary, strategies: strategyResults }); continue; }
        if (account.positionQuantity > 0) { recordOutcome({ symbol, status: "skipped", reason: "portfolio_position_already_open" }); continue; }
        if (paperExpectedAction === "BUY" && activePositions.length + pendingEntryCount + submitted >= maxPositions) { recordOutcome({ symbol, status: "skipped", reason: "max_open_positions", council: councilSummary, strategies: strategyResults }); continue; }
      }
      if (phone) {
        const proposal = decision.proposal, quantity = Number(analysis.risk?.sizing?.quantity);
        if (!proposal || !(quantity > 0) || !(Number(proposal.entry) > 0)) { recordOutcome({ symbol, status: "blocked", reason: "no_sized_entry", council: councilSummary }); continue; }
        const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(clientOrderId));
        submitted++;
        recordOutcome({ symbol, status: "phone_intent", action: tradeAction, confidence, agreement, intent: {
          symbol, side: tradeAction.toLowerCase(), type: "limit", quantity, price: Number(proposal.entry), takeProfit: Number(proposal.targets?.[0]) || null, agentId: assignment.agentId,
          clientOrderId: "eti" + Array.from(new Uint8Array(digest).slice(0, 12)).map((v) => v.toString(16).padStart(2, "0")).join(""),
        } });
        continue;
      }
      const executeBody = { ...body, execution: exchangeMode ? {
        broker: demoMode ? "bitget_demo" : "bitget", bitgetMarket, leverage: envNum(env.ETI_AGENT_AUTOPILOT_LEVERAGE, 1, 1, 20),
        marginMode: env.ETI_AGENT_AUTOPILOT_MARGIN_MODE === "crossed" ? "crossed" : "isolated", tradeSide: "open", reduceOnly: false,
        clientOrderId, riskConfirmed: true,
        executionSource: { actorType: "automation", actorId: assignment.agentId, sourceName: assignment.portfolioLabel + " " + assignment.role, strategyId: pairStrategy, signalId: clientOrderId, triggerReason: "Scheduled " + assignment.role + " " + assignment.side + " strategy for " + assignment.portfolioLabel },
      } : {
        broker: "eti_paper", clientOrderId, riskConfirmed: true,
        executionSource: { actorType: "automation", actorId: assignment.agentId, sourceName: assignment.portfolioLabel + " " + assignment.role, strategyId: pairStrategy, signalId: clientOrderId, triggerReason: "Scheduled " + assignment.role + " " + assignment.side + " strategy for " + assignment.portfolioLabel + "; internal paper only" },
      } };
      const response = await app.fetch(internalRequest("https://eti.internal/api/agents/execute", { method: "POST", headers, body: json(executeBody) }), env);
      const result: any = await response.json().catch(() => ({}));
      seen.execution = result;
      if (response.status >= 200 && response.status < 300 && result.ok) {
        submitted++;
        // Kept so the open position can show why it was entered and which agents agreed.
        await env.ETI_EXECUTION_LOG.put("trade-reason:" + clientOrderId, json({ style, confidence, agreement, rationale: councilDiagnostics.rationale, strategies: alignedStrategies.map(x => x.strategy),
          agents: councilDiagnostics.reports.filter((r: any) => r.stance === "bullish" || r.stance === "bearish").map((r: any) => r.agent + ": " + r.stance).slice(0, 12) }), { expirationTtl: 60 * 60 * 24 * 90 }).catch(() => undefined);
        recordOutcome({ portfolio: assignment.portfolioId, agentId: assignment.agentId, role: assignment.role, assignedSide: assignment.side, strategy: pairStrategy, symbol, status: exchangeMode ? (demoMode ? "demo_order_accepted" : (result.broker?.outcome === "filled" ? "live_order_filled" : "live_order_accepted")) : "paper_order_submitted", action: result.decision?.action, confidence, agreement, alignedStrategies: alignedStrategies.length, strategies: strategyResults, broker: exchangeMode ? (demoMode ? "bitget_demo" : "bitget") : "eti_paper", mode: demoMode ? "demo" : liveMode ? "live" : "paper", simulated: !exchangeMode, exchangeOrderPlaced: exchangeMode, order: result.broker?.order ?? result.broker?.fill ?? null });
      } else {
        recordOutcome({ symbol, status: response.status === 409 ? "risk_veto_or_no_trade" : "blocked", httpStatus: response.status, error: result.error || result.reason || "agent_execution_rejected", reasons: result.reasons || result.risk?.vetoes || [] });
      }
    } catch (e) {
      recordOutcome({ symbol, status: "error", error: e instanceof Error ? e.message : "unknown_error" });
    } finally {
      await env.ETI_EXECUTION_LOG.put(claim, "complete", { expirationTtl: 60 * 60 * 24 * 3 }).catch(() => undefined);
    }
  }
  const summary = { ...disabled, at: new Date(now).toISOString(), interval, tradingStyle: style, symbols, portfolios: TRADING_PORTFOLIOS, assignments: TRADING_PORTFOLIOS.map((p) => tradingAssignment(p.symbol, style)), submitted, evaluated: outcomes.length, outcomes, policy: { minConfidence, minAgreement, minOmniConfidence, strategies, minStrategyAgreement, maxPositions, maxPerCycle, market: "bitget_perpetual_futures", noPyramiding: true, noDuplicateLiveOrders: true, riskManagerVetoBinding: true } };
  await env.ETI_EXECUTION_LOG.put("agent-autopilot:last", json(summary), { expirationTtl: 60 * 60 * 24 * 30 });
  await env.ETI_EXECUTION_LOG.put("agent-autopilot:last:" + style, json(summary), { expirationTtl: 60 * 60 * 24 * 30 }).catch(() => undefined);
  if (outcomes.length) await env.ETI_EXECUTION_LOG.put("feed:cycle:" + summary.at + ":" + style, json(summary), { expirationTtl: 60 * 60 * 24 * 3 }).catch(() => undefined);
  await saveReports(env.ETI_EXECUTION_LOG, summary, evidence).catch((e) => console.error("trade intelligence not saved", e instanceof Error ? e.message : e));
  // A scan succeeded only if at least one pair was actually analysed.
  const scanned = outcomes.filter((o) => o.status !== "error" && o.status !== "skipped" && o.reason !== "agent_analysis_unavailable").length;
  if (scanned) await env.ETI_EXECUTION_LOG.put("agent-autopilot:last-success", json({ at: summary.at, scanned, tradingStyle: style }), { expirationTtl: 60 * 60 * 24 * 30 }).catch(() => undefined);
  return summary;
}
