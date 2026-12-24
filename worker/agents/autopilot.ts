/**
 * Scheduled deterministic multi-agent autopilot.
 * Runs separate one-minute scalping and fifteen-minute intraday profiles. Paper is
 * the fallback; Bitget USDT perpetual live mode is available only when all
 * Worker, account, exchange, audit and kill-switch gates are satisfied.
 */
import { internalRequest } from "../auth/internal.ts";
import { ensureInit } from "../portfolio/engine.ts";
import { openStore } from "../portfolio/store.ts";
import { bitgetCreds, getOpenOrders, getPositions } from "../bitget/api.ts";
import type { BitgetMarket } from "../bitget/api.ts";
import type { ExecutionEnv } from "../execution.ts";
import { saveReports } from "../trade-desk/intelligence.ts";
import { bitgetOnly } from "../trade-desk/instruments.ts";
import { overrides, readControl } from "../trade-desk/control.ts";

/** Agreement is signed by direction; strength is its absolute magnitude. */
export function agreementMagnitudeMeetsThreshold(agreement: number, minimum: number): boolean {
  return Number.isFinite(agreement) && Number.isFinite(minimum) && minimum >= 0 && Math.abs(agreement) >= minimum;
}

export interface AgentAutopilotEnv extends ExecutionEnv {
  ETI_PORTFOLIO_DB?: any;
  ETI_AGENT_AUTOPILOT_ENABLED?: string;
  ETI_AGENT_AUTOPILOT_SYMBOLS?: string;
  ETI_AGENT_AUTOPILOT_INTERVAL?: string;
  ETI_AGENT_AUTOPILOT_MAX_PER_CYCLE?: string;
  ETI_AGENT_AUTOPILOT_MIN_CONFIDENCE?: string;
  ETI_AGENT_AUTOPILOT_MIN_AGREEMENT?: string;
  ETI_AGENT_AUTOPILOT_MAX_POSITIONS?: string;
  ETI_AGENT_AUTOPILOT_STRATEGIES?: string;
  ETI_AGENT_AUTOPILOT_MIN_STRATEGY_AGREEMENT?: string;
  ETI_AGENT_AUTOPILOT_MIN_OMNI_CONFIDENCE?: string;
  ETI_AGENT_AUTOPILOT_CONFIG?: string;
  ETI_AGENT_AUTOPILOT_SCALP_INTERVAL?: string;
  ETI_AGENT_AUTOPILOT_DAY_INTERVAL?: string;
  ETI_AGENT_AUTOPILOT_EXECUTION_MODE?: string;
  ETI_AGENT_AUTOPILOT_BITGET_MARKET?: string;
  ETI_AGENT_AUTOPILOT_LEVERAGE?: string;
  ETI_AGENT_AUTOPILOT_MARGIN_MODE?: string;
}
type App = { fetch(request: Request, env: any): Promise<Response> | Response };
export interface AutopilotLiveState { positions: any[]; orders: any[] }
export interface AutopilotDeps { loadBitgetState?: (env: AgentAutopilotEnv, market: BitgetMarket) => Promise<AutopilotLiveState> }
function autopilotMode(env: AgentAutopilotEnv) {
  const requested = env.ETI_AGENT_AUTOPILOT_EXECUTION_MODE === "bitget_live";
  const creds = bitgetCreds(env as any);
  const ready = requested && env.ETI_BITGET_LIVE_ENABLED === "true" && env.ETI_BITGET_EGRESS_VERIFIED === "true"
    && creds.complete && !!env.ETI_EXECUTION_LOG && env.ETI_KILL_SWITCH !== "true";
  return { mode: requested ? "bitget_live" : "internal_paper_only", liveOrdersAllowed: ready };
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

export function autopilotTradingProfile(style: "scalping" | "day_trading", env: AgentAutopilotEnv) {
  const interval = style === "scalping" ? (env.ETI_AGENT_AUTOPILOT_SCALP_INTERVAL || "1m") : (env.ETI_AGENT_AUTOPILOT_DAY_INTERVAL || "15m");
  return { style, interval, strategies: style === "scalping" ? ["scalp"] : ["intraday"], minStrategyAgreement: 1 } as const;
}

export function readAutopilotConfig(env: AgentAutopilotEnv): AutopilotConfig {
  let raw: any = {};
  try { raw = JSON.parse(env.ETI_AGENT_AUTOPILOT_CONFIG || "{}"); } catch { raw = {}; }
  const value = (legacy: string | undefined, key: keyof AutopilotConfig, fallback: unknown) => legacy !== undefined ? legacy : raw[key] ?? fallback;
  return {
    symbols: String(value(env.ETI_AGENT_AUTOPILOT_SYMBOLS, "symbols", "BTCUSDT,ETHUSDT,SOLUSDT")),
    interval: String(value(env.ETI_AGENT_AUTOPILOT_INTERVAL, "interval", "15m")),
    maxPerCycle: envNum(String(value(env.ETI_AGENT_AUTOPILOT_MAX_PER_CYCLE, "maxPerCycle", 2)), 2, 1, 10),
    minConfidence: envNum(String(value(env.ETI_AGENT_AUTOPILOT_MIN_CONFIDENCE, "minConfidence", 0.65)), 0.65, 0.5, 0.95),
    minAgreement: envNum(String(value(env.ETI_AGENT_AUTOPILOT_MIN_AGREEMENT, "minAgreement", 0.65)), 0.65, 0.5, 0.95),
    maxPositions: envNum(String(value(env.ETI_AGENT_AUTOPILOT_MAX_POSITIONS, "maxPositions", 3)), 3, 1, 10),
    strategies: String(value(env.ETI_AGENT_AUTOPILOT_STRATEGIES, "strategies", "scalp,intraday,swing,position")),
    minStrategyAgreement: envNum(String(value(env.ETI_AGENT_AUTOPILOT_MIN_STRATEGY_AGREEMENT, "minStrategyAgreement", 3)), 3, 1, 4),
    minOmniConfidence: envNum(String(value(env.ETI_AGENT_AUTOPILOT_MIN_OMNI_CONFIDENCE, "minOmniConfidence", 60)), 60, 40, 95),
  };
}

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
  let openRiskUsd = 0, unknownStop = false;
  for (const p of positions) {
    const stop = Number(p.levels?.stop);
    if (!(stop > 0) || !(p.avgEntry > stop)) unknownStop = true;
    else openRiskUsd += Math.max(0, (p.avgEntry - stop) * p.qty);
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
  const selectedControl = await readControl(env.ETI_EXECUTION_LOG as any).catch(() => null);
  if (selectedControl) env = { ...env, ...overrides(selectedControl) };
  const mode = autopilotMode(env);
  const liveMode = mode.mode === "bitget_live";
  const disabled = { enabled: env.ETI_AGENT_AUTOPILOT_ENABLED === "true", ...mode, tradingStyle: style };
  if (!disabled.enabled) return skippedResult(env, disabled, "autopilot_disabled", now);
  if (env.ETI_KILL_SWITCH === "true") return skippedResult(env, disabled, "kill_switch_active", now);
  if (style === "scalping" && now % 900_000 < 60_000) return skippedResult(env, disabled, "intraday_cycle_reserved_slot", now);
  if (!env.ETI_EXECUTION_LOG) return skippedResult(env, disabled, "audit_log_missing", now);
  if (liveMode && !mode.liveOrdersAllowed) return skippedResult(env, disabled, "bitget_live_gates_not_ready", now);
  if (!env.ETI_PORTFOLIO_DB && !env.ETI_EXECUTION_LOG) return skippedResult(env, disabled, "portfolio_storage_missing", now);

  const config = readAutopilotConfig(env);
  if (selectedControl && !selectedControl.enabled) return skippedResult(env, disabled, "trade_page_agents_disabled", now);
  if (selectedControl && !selectedControl.styles.includes(style)) return skippedResult(env, disabled, "trading_style_not_selected", now);
  const symbolsSource = selectedControl?.symbols.join(",") || config.symbols;
  const symbols = [...new Set(symbolsSource.split(",").map(s => s.trim().toUpperCase()).filter(s => /^[A-Z0-9]{5,20}$/.test(s)))].slice(0, 30);
  const profile = autopilotTradingProfile(style, env);
  const interval = style === "day_trading" && !env.ETI_AGENT_AUTOPILOT_DAY_INTERVAL ? config.interval : profile.interval;
  if (!ALLOWED_INTERVALS.has(interval)) return skippedResult(env, disabled, "invalid_interval", now);
  const maxPerCycle = Math.floor(config.maxPerCycle);
  const minConfidence = config.minConfidence, minAgreement = config.minAgreement;
  const maxPositions = Math.floor(config.maxPositions);
  const strategies = selectedControl ? [...selectedControl.strategies] : [...profile.strategies];
  const minStrategyAgreement = selectedControl ? strategies.length : profile.minStrategyAgreement;
  const selectedSetups = selectedControl?.setupFamilies ?? ["liquidity_sweep_fvg", "breakout_retest"];
  const minOmniConfidence = config.minOmniConfidence;
  if (!selectedSetups.length) return skippedResult(env, disabled, "no_selected_setup_families", now);
  if (!symbols.length) return skippedResult(env, disabled, "no_valid_symbols", now);
  const bitgetMarket = (env.ETI_AGENT_AUTOPILOT_BITGET_MARKET || "usdt-futures") as BitgetMarket;
  if (liveMode && !["usdt-futures", "usdc-futures", "coin-futures"].includes(bitgetMarket)) return skippedResult(env, disabled, "autopilot_requires_bitget_futures", now);
  if (!strategies.length || minStrategyAgreement > strategies.length) return skippedResult(env, disabled, "invalid_strategy_configuration", now);

  const store = openStore(env as any, "internal_paper");
  if (!store) return skippedResult(env, disabled, "portfolio_storage_missing", now);
  await ensureInit(env as any, now);
  const { ledger } = await store.ledgerFast(now);
  const accountBySymbol = (symbol: string) => accountFromLedger(ledger, symbol, now);
  const activePositions = Object.values(ledger.positions ?? {}).filter((p: any) => Number(p.qty) > 0);
  const activeOrders = Object.values(ledger.orders ?? {}).filter((o: any) => ["pending", "open", "partially_filled"].includes(o.status));
  const pendingEntryCount = activeOrders.filter((o: any) => o.side === "buy").length;
  let liveState: AutopilotLiveState = { positions: [], orders: [] };
  if (liveMode) {
    try { liveState = await (deps.loadBitgetState ?? loadBitgetState)(env, bitgetMarket); }
    catch (e) { return skippedResult(env, disabled, "bitget_account_state_unavailable:" + (e instanceof Error ? e.message : "unknown"), now); }
  }
  const livePositions = liveState.positions.filter((p: any) => Number(p.total ?? p.size ?? p.available ?? 0) > 0);
  const livePositionSymbols = new Set(livePositions.map((p: any) => String(p.symbol ?? "").toUpperCase()));
  const liveUnknownOpenRisk = livePositions.some((p: any) => !(Number(p.stopLossPrice ?? p.stopLoss ?? p.presetStopLossPrice ?? p.stopLossPx ?? 0) > 0));
  const liveOrderSymbols = new Set(liveState.orders.filter((o: any) => Number(o.leavesQty ?? o.qty ?? 0) > 0).map((o: any) => String(o.symbol ?? "").toUpperCase()));
  const liveActiveSymbols = new Set([...livePositionSymbols, ...liveOrderSymbols]);
  const slot = autopilotSlot(style, now);
  const outcomes: any[] = [];
  let submitted = 0;
  const evidence = new Map<string, { analysis?: any; liquidity?: any; execution?: any }>();
  const startIndex = (slot * maxPerCycle) % symbols.length;
  const scheduledSymbols = symbols.map((_, i) => symbols[(startIndex + i) % symbols.length]).slice(0, maxPerCycle);
  for (const symbol of scheduledSymbols) {
    // Paper runs claim separately, so an on-demand demo run can never take the live schedule's slot.
    const claim = "agent-autopilot:slot:" + (liveMode ? "" : "paper:") + symbol + ":" + interval + ":" + slot;
    if (await env.ETI_EXECUTION_LOG.get(claim)) { outcomes.push({ symbol, status: "skipped", reason: "already_processed_this_slot" }); continue; }
    // Claim before analysis; a duplicate cron delivery must not submit a second order.
    await env.ETI_EXECUTION_LOG.put(claim, "running", { expirationTtl: 60 * 60 * 24 * 3 });
    try {
      const account = liveMode ? undefined : accountBySymbol(symbol);
      const clientOrderId = ("eti-" + symbol + "-" + slot).slice(0, 36);
      const marketDataProvider = bitgetOnly(symbol, "futures") ? "bitget" : "bybit";
      const body: Record<string, unknown> = { symbol, interval, provider: marketDataProvider, market: "futures" };
      if (liveMode) body.execution = { broker: "bitget", marketDataProvider, bitgetMarket, leverage: envNum(env.ETI_AGENT_AUTOPILOT_LEVERAGE, 1, 1, 20), marginMode: env.ETI_AGENT_AUTOPILOT_MARGIN_MODE === "crossed" ? "crossed" : "isolated", tradeSide: "open", reduceOnly: false };
      if (account) body.account = {
        equityUsd: account.equityUsd, availableUsd: account.availableUsd,
        positionQuantity: account.positionQuantity, dailyPnlPct: account.dailyPnlPct,
        drawdownPct: account.drawdownPct, openRiskPct: account.openRiskPct,
      };
      const headers = { "content-type": "application/json" };
      const paperExpectedAction = account && account.positionQuantity > 0 ? "SELL" : "BUY";
      const accountPayload = body.account as Record<string, number> | undefined;
      if (accountPayload && paperExpectedAction === "SELL" && account) accountPayload.availableUsd = account.equityUsd;
      // Run the complete twelve-agent council first for every scheduled symbol.
      // Authenticated opt-in recording keeps every automatic decision (including NO_TRADE)
      // in the durable D1 archive before any strategy gate can short-circuit the cycle.
      const preflightBody = { ...body, record: true };
      const preflight = await app.fetch(internalRequest("https://eti.internal/api/agents/analyze", { method: "POST", headers, body: json(preflightBody) }), env);
      const analysis: any = await preflight.json().catch(() => ({}));
      const seen: { analysis?: any; liquidity?: any; execution?: any } = { analysis };
      evidence.set(symbol, seen);
      const decision = analysis.decision, confidence = Number(decision?.confidence || 0), agreement = Number(decision?.consensus?.agreement || 0);
      const tradeAction = liveMode ? decision?.action : paperExpectedAction;
      const actionAllowed = liveMode ? decision?.action === "BUY" || decision?.action === "SELL" : decision?.action === paperExpectedAction;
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
        outcomes.push({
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
        if (!selectedSetups.includes("liquidity_sweep_fvg" as any)) throw new Error("setup_not_selected");
        const lfUrl = "https://eti.internal/api/analysis/liquidity-fvg?symbol=" + encodeURIComponent(symbol) + "&timeframe=" + encodeURIComponent(interval) + "&venue=bitget&market=futures";
        const lfResponse = await app.fetch(new Request(lfUrl), env);
        liquidityFvgHttpStatus = lfResponse.status;
        liquidityFvg = await lfResponse.json().catch(() => null);
      } catch { liquidityFvg = null; }
      seen.liquidity = liquidityFvg;
      const liquidityFvgApproved = liquidityFvgHttpStatus >= 200 && liquidityFvgHttpStatus < 300
        && liquidityFvg?.autopilotEligible === true && liquidityFvg?.direction === tradeAction
        && liquidityFvg?.safety?.submitsOrder === false && liquidityFvg?.safety?.bypassesRiskManager === false;

      // JP SIGMA pair-level confirmation: closed candles, HTF bias, London/NY,
      // liquidity sweep + confirmed FVG retest, and venue tape/order-flow.
      let pairStrategy: any = null, pairStrategyHttpStatus = 0;
      try {
        const pairUrl = "https://eti.internal/api/strategy/pair?symbol=" + encodeURIComponent(symbol)
          + "&style=" + encodeURIComponent(style) + "&provider=" + encodeURIComponent(marketDataProvider) + "&market=futures&setups=" + encodeURIComponent(selectedSetups.join(","));
        const pairResponse = await app.fetch(new Request(pairUrl), env);
        pairStrategyHttpStatus = pairResponse.status;
        pairStrategy = await pairResponse.json().catch(() => null);
      } catch { pairStrategy = null; }
      const pairStrategyApproved = pairStrategyHttpStatus >= 200 && pairStrategyHttpStatus < 300
        && pairStrategy?.tradeable === true && pairStrategy?.decision === tradeAction
        && pairStrategy?.execution?.submitsOrder === false;

      const strategyResults: any[] = [];
      for (const strategy of strategies) {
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
        pairStrategy: { eligible: pairStrategyApproved, setupType: pairStrategy?.setupType || null, decision: pairStrategy?.decision || "NO_TRADE", checks: pairStrategy?.checks || [], session: pairStrategy?.session || null, httpStatus: pairStrategyHttpStatus },
      };
      const alternateBreakoutRetest = selectedSetups.includes("breakout_retest" as any) && pairStrategyApproved && pairStrategy?.setupType === "breakout_retest";
      if (!liquidityFvgApproved && !alternateBreakoutRetest) {
        outcomes.push({ symbol, status: "no_trade", action: "WAIT", reason: "liquidity_fvg_or_breakout_retest_gate_not_met", council: councilSummary, liquidityFvg: liquidityFvg ? { direction: liquidityFvg.direction, score: liquidityFvg.score, manipulation: liquidityFvg.manipulation, blocks: liquidityFvg.blocks } : null, strategies: strategyResults });
        continue;
      }
      if (!pairStrategyApproved) {
        outcomes.push({ symbol, status: "no_trade", action: "WAIT", reason: "jp_sigma_pair_strategy_gate_not_met", council: councilSummary, pairStrategy: pairStrategy ? { decision: pairStrategy.decision, checks: pairStrategy.checks, session: pairStrategy.session, failures: pairStrategy.failures } : null, strategies: strategyResults });
        continue;
      }
      if (alignedStrategies.length < minStrategyAgreement) {
        outcomes.push({ symbol, status: "no_trade", action: tradeAction, reason: "omnisignal_strategy_consensus_not_met", council: councilSummary, alignedStrategies: alignedStrategies.length, required: minStrategyAgreement, strategies: strategyResults });
        continue;
      }
      if (liveMode) {
        if (liveUnknownOpenRisk) { outcomes.push({ symbol, status: "blocked", reason: "existing_live_position_missing_protective_stop", council: councilSummary, strategies: strategyResults }); continue; }
        const liveLock = "agent-autopilot:live-lock:" + symbol;
        if (await env.ETI_EXECUTION_LOG.get(liveLock)) { outcomes.push({ symbol, status: "skipped", reason: "live_symbol_lock_active" }); continue; }
        await env.ETI_EXECUTION_LOG.put(liveLock, clientOrderId, { expirationTtl: 55 });
        if (livePositionSymbols.has(symbol)) { outcomes.push({ symbol, status: "skipped", reason: "live_position_already_open", council: councilSummary, strategies: strategyResults }); continue; }
        if (liveOrderSymbols.has(symbol)) { outcomes.push({ symbol, status: "skipped", reason: "live_order_already_open", council: councilSummary, strategies: strategyResults }); continue; }
        if (liveActiveSymbols.size + submitted >= maxPositions) { outcomes.push({ symbol, status: "skipped", reason: "max_live_positions", council: councilSummary, strategies: strategyResults }); continue; }
      } else {
        if (!account) { outcomes.push({ symbol, status: "blocked", reason: "paper_account_unavailable", council: councilSummary, strategies: strategyResults }); continue; }
        if (activeOrders.some((o: any) => o.symbol === symbol)) { outcomes.push({ symbol, status: "skipped", reason: "active_order_already_exists", council: councilSummary, strategies: strategyResults }); continue; }
        if (paperExpectedAction === "BUY" && account.unknownOpenRisk) { outcomes.push({ symbol, status: "blocked", reason: "existing_position_has_no_protective_stop", council: councilSummary, strategies: strategyResults }); continue; }
        if (paperExpectedAction === "BUY" && activePositions.length + pendingEntryCount + submitted >= maxPositions) { outcomes.push({ symbol, status: "skipped", reason: "max_open_positions", council: councilSummary, strategies: strategyResults }); continue; }
      }
      const strategyPlan = { direction: pairStrategy.decision, setupType: pairStrategy.setupType, entry: pairStrategy.entry, stop: pairStrategy.stop, targets: pairStrategy.targets };
      const executeBody = { ...body, strategyDirection: pairStrategy.decision, strategyPlan, execution: liveMode ? {
        broker: "bitget", bitgetMarket, leverage: envNum(env.ETI_AGENT_AUTOPILOT_LEVERAGE, 1, 1, 20),
        marginMode: env.ETI_AGENT_AUTOPILOT_MARGIN_MODE === "crossed" ? "crossed" : "isolated", tradeSide: "open", reduceOnly: false,
        clientOrderId, riskConfirmed: true,
        executionSource: { actorType: "automation", actorId: "eti-multi-agent-autopilot", sourceName: "ETI Multi-Agent Autopilot", strategyId: style, signalId: clientOrderId, triggerReason: "Scheduled deterministic " + style + " consensus; JP SIGMA " + pairStrategy.setupType + " setup" },
      } : {
        broker: "eti_paper", clientOrderId, riskConfirmed: true,
        executionSource: { actorType: "automation", actorId: "eti-multi-agent-autopilot", sourceName: "ETI Multi-Agent Autopilot", strategyId: style, signalId: clientOrderId, triggerReason: "Scheduled multi-agent consensus; JP SIGMA " + pairStrategy.setupType + " setup; internal paper" },
      } };
      const response = await app.fetch(internalRequest("https://eti.internal/api/agents/execute", { method: "POST", headers, body: json(executeBody) }), env);
      const result: any = await response.json().catch(() => ({}));
      seen.execution = result;
      if (response.status >= 200 && response.status < 300 && result.ok) {
        submitted++;
        // Kept so the open position can show why it was entered and which agents agreed.
        await env.ETI_EXECUTION_LOG.put("trade-reason:" + clientOrderId, json({ style, confidence, agreement, pairStrategy: strategyPlan, rationale: councilDiagnostics.rationale, strategies: alignedStrategies.map(x => x.strategy),
          agents: councilDiagnostics.reports.filter((r: any) => r.stance === "bullish" || r.stance === "bearish").map((r: any) => r.agent + ": " + r.stance).slice(0, 12) }), { expirationTtl: 60 * 60 * 24 * 90 }).catch(() => undefined);
        outcomes.push({ symbol, status: liveMode ? (result.broker?.outcome === "filled" ? "live_order_filled" : "live_order_accepted") : "paper_order_submitted", action: result.decision?.action, confidence, agreement, alignedStrategies: alignedStrategies.length, strategies: strategyResults, broker: liveMode ? "bitget" : "eti_paper", mode: liveMode ? "live" : "paper", simulated: !liveMode, exchangeOrderPlaced: liveMode, order: result.broker?.order ?? result.broker?.fill ?? null });
      } else {
        outcomes.push({ symbol, status: response.status === 409 ? "risk_veto_or_no_trade" : "blocked", httpStatus: response.status, error: result.error || result.reason || "agent_execution_rejected", reasons: result.reasons || result.risk?.vetoes || [] });
      }
    } catch (e) {
      outcomes.push({ symbol, status: "error", error: e instanceof Error ? e.message : "unknown_error" });
    } finally {
      await env.ETI_EXECUTION_LOG.put(claim, "complete", { expirationTtl: 60 * 60 * 24 * 3 }).catch(() => undefined);
    }
  }
  const summary = { ...disabled, at: new Date(now).toISOString(), interval, tradingStyle: style, symbols, selectedSetups, selectedStrategies: strategies, submitted, evaluated: outcomes.length, outcomes, policy: { minConfidence, minAgreement, minOmniConfidence, strategies, minStrategyAgreement, selectedSetups, maxPositions, maxPerCycle, market: "bitget_perpetual_futures", noPyramiding: true, noDuplicateLiveOrders: true, riskManagerVetoBinding: true } };
  await env.ETI_EXECUTION_LOG.put("agent-autopilot:last", json(summary), { expirationTtl: 60 * 60 * 24 * 30 });
  await env.ETI_EXECUTION_LOG.put("agent-autopilot:last:" + style, json(summary), { expirationTtl: 60 * 60 * 24 * 30 }).catch(() => undefined);
  if (outcomes.length) await env.ETI_EXECUTION_LOG.put("feed:cycle:" + summary.at + ":" + style, json(summary), { expirationTtl: 60 * 60 * 24 * 3 }).catch(() => undefined);
  await saveReports(env.ETI_EXECUTION_LOG, summary, evidence).catch((e) => console.error("trade intelligence not saved", e instanceof Error ? e.message : e));
  // A scan succeeded only if at least one pair was actually analysed.
  const scanned = outcomes.filter((o) => o.status !== "error" && o.status !== "skipped" && o.reason !== "agent_analysis_unavailable").length;
  if (scanned) await env.ETI_EXECUTION_LOG.put("agent-autopilot:last-success", json({ at: summary.at, scanned, tradingStyle: style }), { expirationTtl: 60 * 60 * 24 * 30 }).catch(() => undefined);
  return summary;
}
