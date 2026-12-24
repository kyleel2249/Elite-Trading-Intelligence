/**
 * JP SIGMA pair-level setup engine for Sigmael Auto Trade.
 * Read-only: it creates a fully evidenced setup plan and never submits an order.
 * The same endpoint is consumed by the deterministic agent autopilot before its
 * existing council, strategy quorum, Risk Manager and broker execution checks.
 */
import { loadMarket } from "../agents/route.ts";
import type { AgentsEnv } from "../agents/route.ts";
import { PAIR_PROFILES, activeTradingSessions, closedCandles, INTERVAL_MS, type Style } from "./profiles.ts";
export { PAIR_PROFILES, activeTradingSessions, closedCandles } from "./profiles.ts";
import { getMarketData, providerOrder, type Kline } from "../market.ts";
import { analyzeLiquidityFvg } from "../analysis/liquidity-fvg.ts";
import { marketStructure } from "../algo/timeframes.ts";
import { detectBreakoutRetest } from "./breakout-retest.ts";
import { classify, oandaInstrument } from "../markets.ts";

type Provider = "binance" | "bybit" | "bitget" | "oanda";
const HEADERS = { "content-type": "application/json; charset=utf-8", "cache-control": "no-store", "x-content-type-options": "nosniff" };
const reply = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: HEADERS });

function validProvider(v: string | null): v is Provider { return !!v && ["binance", "bybit", "bitget", "oanda"].includes(v); }
function validSymbol(s: string) { return /^[A-Z0-9_./:-]{3,40}$/.test(s); }

export async function handlePairStrategy(request: Request, env: AgentsEnv): Promise<Response> {
  const url = new URL(request.url), symbol = (url.searchParams.get("symbol") || "").toUpperCase();
  const styleRaw = url.searchParams.get("style") || "day_trading";
  const style: Style = styleRaw === "scalping" ? "scalping" : "day_trading";
  const profile = PAIR_PROFILES[style];
  const requestedSetups = (url.searchParams.get("setups") || "liquidity_sweep_fvg,breakout_retest").split(",").map(x => x.trim()).filter((x): x is "liquidity_sweep_fvg" | "breakout_retest" => x === "liquidity_sweep_fvg" || x === "breakout_retest");
  if (!requestedSetups.length) return reply({ error: "no_selected_setup_families" }, 400);
  const providerRaw = url.searchParams.get("provider") || (symbol.includes("_") ? "oanda" : "bitget");
  if (!validSymbol(symbol) || !validProvider(providerRaw) || !["scalping", "day_trading"].includes(styleRaw)) {
    return reply({ error: "invalid_pair_strategy_request", acceptedStyles: Object.keys(PAIR_PROFILES), acceptedProviders: ["binance", "bybit", "bitget", "oanda"] }, 400);
  }
  const marketRaw = url.searchParams.get("market") || (providerRaw === "oanda" ? "spot" : "futures");
  if (!["spot", "futures"].includes(marketRaw) || (providerRaw === "oanda" && marketRaw !== "spot")) return reply({ error: "unsupported_market_route", provider: providerRaw, market: marketRaw }, 422);
  const market = marketRaw as "spot" | "futures";
  let dataSymbol = symbol;
  if (providerRaw === "oanda") {
    const instrument = classify(symbol, "oanda");
    const mapped = oandaInstrument(instrument);
    if (!mapped) return reply({ error: "oanda_instrument_unavailable", symbol, assetClass: instrument.asset_class }, 422);
    dataSymbol = mapped;
  }
  const category = providerRaw === "bitget" ? (market === "futures" ? "USDT-FUTURES" : "SPOT") : providerRaw === "bybit" ? (market === "futures" ? "linear" : "spot") : undefined;
  const now = Date.now(), sessions = activeTradingSessions(now);
  const intervals = [profile.executionTimeframe, ...profile.contextTimeframes] as const;
  const loaded: Record<string, Kline[]> = {}, sources: Record<string, unknown> = {}, failures: Record<string, string> = {};
  let executionProvider: string | null = null;
  // Fetch the execution snapshot once (candles + tape + depth); higher timeframes need candles only.
  // This keeps the endpoint bounded on Workers Free while preserving same-venue provenance.
  try {
    const m = await loadMarket(env, dataSymbol, profile.executionTimeframe, { provider: providerRaw, market, category: category as any });
    executionProvider = m.provider;
    loaded[profile.executionTimeframe] = closedCandles(m.candles, profile.executionTimeframe, now);
    sources[profile.executionTimeframe] = { provider: m.provider, fetchedAt: new Date(m.fetchedAt).toISOString(), candleCount: loaded[profile.executionTimeframe].length, orderFlowAvailable: !!m.orderFlow, depthAvailable: !!m.depth };
    sources.execution = { provider: m.provider, fetchedAt: new Date(m.fetchedAt).toISOString(), orderFlow: m.orderFlow, orderFlowAvailable: !!m.orderFlow, depth: m.depth ? { bidLevels: m.depth.bids.length, askLevels: m.depth.asks.length } : null };
  } catch (e) { failures[profile.executionTimeframe] = e instanceof Error ? e.message : "market_data_unavailable"; }
  await Promise.all(profile.contextTimeframes.map(async tf => {
    try {
      if (providerRaw === "oanda") {
        const m = await loadMarket(env, dataSymbol, tf, { provider: providerRaw, market, category: category as any });
        loaded[tf] = closedCandles(m.candles, tf, now);
        sources[tf] = { provider: m.provider, fetchedAt: new Date(m.fetchedAt).toISOString(), candleCount: loaded[tf].length };
      } else {
        const r = await getMarketData("klines", { symbol: dataSymbol, interval: tf, limit: 300, market, category: category as any }, executionProvider ? [executionProvider as any] : providerOrder(env, providerRaw));
        loaded[tf] = closedCandles(r.data as Kline[], tf, now);
        sources[tf] = { provider: r.provider, fetchedAt: new Date(now).toISOString(), candleCount: loaded[tf].length };
      }
    } catch (e) { failures[tf] = e instanceof Error ? e.message : "market_data_unavailable"; }
  }));
  const execution = loaded[profile.executionTimeframe] || [];
  const htf = Object.fromEntries(profile.contextTimeframes.map(tf => [tf, loaded[tf] || []]));
  const missing = intervals.filter(tf => (loaded[tf]?.length || 0) < 40);
  const freshness = intervals.map(tf => {
    const last = loaded[tf]?.at(-1);
    const duration = INTERVAL_MS[tf] || 0;
    const ageMs = last && duration ? now - (last[0] + duration) : Number.POSITIVE_INFINITY;
    return { timeframe: tf, ageMs: Number.isFinite(ageMs) ? ageMs : null, passed: !!last && ageMs >= 0 && ageMs <= duration * 2 };
  });
  const candlesFresh = freshness.every(x => x.passed);
  const analysis = execution.length >= 40 ? analyzeLiquidityFvg(execution, profile.executionTimeframe, { symbol, higherTimeframes: htf, minScore: profile.minimumSetupScore, minRewardRisk: profile.minimumRewardRisk }) : null;
  const breakoutRetest = execution.length >= 40 ? detectBreakoutRetest(execution, profile.minimumRewardRisk) : null;
  const breakoutDirection = breakoutRetest?.direction === "BUY" ? "bull" : breakoutRetest?.direction === "SELL" ? "bear" : null;
  const contextBiases = profile.contextTimeframes.map(tf => {
    const rows = loaded[tf] || [];
    return rows.length >= 40 ? marketStructure(rows).bias : "neutral";
  });
  const breakoutContextPass = requestedSetups.includes("breakout_retest") && !!breakoutRetest && !!breakoutDirection
    && contextBiases.length === profile.contextTimeframes.length
    && contextBiases.every(bias => bias === breakoutDirection);
  const fvgPass = requestedSetups.includes("liquidity_sweep_fvg") && analysis?.autopilotEligible === true;
  const setupType = fvgPass ? "liquidity_sweep_fvg" : breakoutContextPass ? "breakout_retest" : null;
  const setupPlan = fvgPass ? analysis!.setup : breakoutContextPass && breakoutRetest ? {
    direction: breakoutRetest.direction, entry: breakoutRetest.entry, stopLoss: breakoutRetest.stopLoss,
    targets: [{ price: breakoutRetest.target, rewardRisk: breakoutRetest.rewardRisk, source: breakoutRetest.source }],
  } : null;
  const executionSource = sources.execution as any;
  const orderFlow = executionSource?.orderFlow;
  const tapeDeltaPct = Number(orderFlow?.tape?.deltaPct);
  const depthImbalance = Number(orderFlow?.depth?.imbalance);
  const tradeAgeMs = Number(orderFlow?.dataQuality?.tradeAgeMs);
  const tradeCount = Number(orderFlow?.dataQuality?.tradeCount);
  const spreadBps = Number(orderFlow?.depth?.spreadBps);
  const orderFlowAvailable = executionSource?.orderFlowAvailable === true
    && Number.isFinite(tapeDeltaPct) && Number.isFinite(depthImbalance)
    && Number.isFinite(tradeAgeMs) && tradeAgeMs >= 0 && tradeAgeMs <= profile.maxTradeAgeMs
    && Number.isFinite(tradeCount) && tradeCount >= profile.minTapeTrades
    && Number.isFinite(spreadBps) && spreadBps >= 0 && spreadBps <= profile.maxSpreadBps;
  const candidateDirection = setupPlan?.direction;
  const tapeAligned = candidateDirection === "BUY" ? tapeDeltaPct > 0 : candidateDirection === "SELL" ? tapeDeltaPct < 0 : false;
  const depthNotStronglyOpposed = candidateDirection === "BUY" ? depthImbalance >= -0.15 : candidateDirection === "SELL" ? depthImbalance <= 0.15 : false;
  const orderFlowAligned = orderFlowAvailable && tapeAligned && depthNotStronglyOpposed;
  const sessionPass = sessions.length > 0;
  const structuralPass = fvgPass || breakoutContextPass;
  const checks = [
    { id: "closed_candle_history", passed: missing.length === 0, detail: missing.length ? "Insufficient completed candles: " + missing.join(", ") : "All required timeframes have at least 40 completed candles." },
    { id: "candle_freshness", passed: candlesFresh, detail: candlesFresh ? "All execution and context candles are fresh (no more than two timeframe intervals old)." : "At least one timeframe is stale or has an invalid close timestamp: " + JSON.stringify(freshness) },
    { id: "london_new_york_session", passed: sessionPass, detail: sessionPass ? "Active confirmation window: " + sessions.join(", ") : "Neither London nor New York is in its weekday 08:00–17:00 local window." },
    { id: "selected_setup_family", passed: structuralPass, detail: fvgPass ? "Selected liquidity-sweep/FVG setup confirmed." : breakoutContextPass ? "Selected breakout-retest setup confirmed." : "No selected setup family is confirmed. Selected: " + requestedSetups.join(", ") + ". " + (analysis?.blocks || []).join(" ") },
    { id: "tape_and_orderflow", passed: orderFlowAligned, detail: !orderFlowAvailable ? "Execution-venue trade tape/order-book evidence is unavailable; no trade is authorised." : "Tape delta " + tapeDeltaPct.toFixed(2) + "%; depth imbalance " + depthImbalance.toFixed(3) + "; trade age " + tradeAgeMs + "ms; trades " + tradeCount + "; spread " + spreadBps.toFixed(2) + "bps" + (orderFlowAligned ? " supports " + candidateDirection + "." : " is stale, thin, costly or does not confirm " + candidateDirection + ".") },
    { id: "market_data_integrity", passed: Object.keys(failures).length === 0 && missing.length === 0, detail: Object.keys(failures).length ? JSON.stringify(failures) : "No timeframe fetch failures." },
  ];
  const tradeable = checks.every(x => x.passed) && !!setupPlan;
  const result = {
    schema: "sigmael.pair-strategy/1",
    engine: "JP SIGMA Market Structure + Liquidity Strategy",
    mode: "read_only_strategy_plan",
    symbol, dataSymbol, provider: providerRaw, market, style, profile, selectedSetups: requestedSetups,
    asOf: new Date(now).toISOString(),
    session: { active: sessions, required: ["London", "New York"], passed: sessionPass, basis: "DST-correct local weekday 08:00–17:00 centre time" },
    timeframes: Object.fromEntries(intervals.map(tf => [tf, { completedCandles: loaded[tf]?.length || 0, lastClosedAt: loaded[tf]?.at(-1)?.[0] ?? null }])),
    freshness,
    analysis, breakoutRetest, setupType,
    checks,
    decision: tradeable ? setupPlan!.direction : "NO_TRADE",
    tradeable,
    entry: tradeable ? setupPlan!.entry : null,
    stop: tradeable ? setupPlan!.stopLoss : null,
    targets: tradeable ? setupPlan!.targets : [],
    execution: { submitsOrder: false, requiresExistingCouncil: true, requiresRiskManager: true, note: "This plan never places an order. The existing agent council, strategy quorum, execution gateway, protective-order verification and kill switch remain mandatory." },
    sources, failures,
  };
  return reply(result, missing.length && !analysis ? 503 : 200);
}

interface App<E> { fetch(request: Request, env: E): Promise<Response> | Response }
export function withPairStrategy<E extends AgentsEnv>(base: App<E>): App<E> {
  return { async fetch(request, env) {
    const path = new URL(request.url).pathname;
    if (path === "/api/strategy/pair") {
      if (request.method !== "GET") return reply({ error: "method_not_allowed" }, 405);
      return handlePairStrategy(request, env);
    }
    if (path === "/api/strategy/profiles" && request.method === "GET") return reply({ profiles: PAIR_PROFILES, strategy: "higher-timeframe bias → liquidity map → sweep/breakout → displacement → BOS/CHoCH → FVG/order-block retest → tape/order-flow → council and Risk Manager" });
    return base.fetch(request, env);
  }};
}
