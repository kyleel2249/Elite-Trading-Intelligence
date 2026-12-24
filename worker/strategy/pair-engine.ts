/**
 * JP SIGMA pair-level setup engine for Sigmael Auto Trade.
 * Read-only: it creates a fully evidenced setup plan and never submits an order.
 * The same endpoint is consumed by the deterministic agent autopilot before its
 * existing council, strategy quorum, Risk Manager and broker execution checks.
 */
import { loadMarket } from "../agents/route.ts";
import type { AgentsEnv } from "../agents/route.ts";
import { getMarketData, providerOrder, type Kline } from "../market.ts";
import { analyzeLiquidityFvg } from "../analysis/liquidity-fvg.ts";
import { classify, oandaInstrument } from "../markets.ts";

type Style = "scalping" | "day_trading";
type Provider = "binance" | "bybit" | "bitget" | "oanda";
const INTERVAL_MS: Record<string, number> = { "1m": 60_000, "3m": 180_000, "5m": 300_000, "15m": 900_000, "30m": 1_800_000, "1h": 3_600_000, "4h": 14_400_000 };
const HEADERS = { "content-type": "application/json; charset=utf-8", "cache-control": "no-store", "x-content-type-options": "nosniff" };
const reply = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: HEADERS });

export interface PairProfile {
  style: Style;
  executionTimeframe: "1m" | "15m";
  contextTimeframes: readonly string[];
  minimumRewardRisk: 2;
  minimumSetupScore: 75;
  sessionConfirmation: "london_or_new_york";
}
export const PAIR_PROFILES: Record<Style, PairProfile> = {
  scalping: { style: "scalping", executionTimeframe: "1m", contextTimeframes: ["15m", "1h"], minimumRewardRisk: 2, minimumSetupScore: 75, sessionConfirmation: "london_or_new_york" },
  day_trading: { style: "day_trading", executionTimeframe: "15m", contextTimeframes: ["1h", "4h"], minimumRewardRisk: 2, minimumSetupScore: 75, sessionConfirmation: "london_or_new_york" },
};

function localClock(now: number, timeZone: string) {
  const parts = new Intl.DateTimeFormat("en-GB", { timeZone, weekday: "short", hour: "2-digit", minute: "2-digit", hourCycle: "h23" }).formatToParts(new Date(now));
  const v = Object.fromEntries(parts.map(p => [p.type, p.value]));
  const weekday = ["Mon", "Tue", "Wed", "Thu", "Fri"].includes(v.weekday);
  return { weekday, minutes: Number(v.hour) * 60 + Number(v.minute) };
}
/** DST-correct cash-session confirmation; the session clock is local to each financial centre. */
export function activeTradingSessions(now = Date.now()): string[] {
  const windows = [
    ["London", "Europe/London"],
    ["New York", "America/New_York"],
  ] as const;
  return windows.filter(([, tz]) => {
    const p = localClock(now, tz);
    return p.weekday && p.minutes >= 8 * 60 && p.minutes < 17 * 60;
  }).map(([name]) => name);
}
export function closedCandles(rows: Kline[], interval: string, now: number): Kline[] {
  const duration = INTERVAL_MS[interval];
  if (!duration) return [];
  return rows.filter(row => Number.isFinite(row[0]) && row[0] + duration <= now).sort((a,b) => a[0] - b[0]).slice(-300);
}
function validProvider(v: string | null): v is Provider { return !!v && ["binance", "bybit", "bitget", "oanda"].includes(v); }
function validSymbol(s: string) { return /^[A-Z0-9_./:-]{3,40}$/.test(s); }

export async function handlePairStrategy(request: Request, env: AgentsEnv): Promise<Response> {
  const url = new URL(request.url), symbol = (url.searchParams.get("symbol") || "").toUpperCase();
  const styleRaw = url.searchParams.get("style") || "day_trading";
  const style: Style = styleRaw === "scalping" ? "scalping" : "day_trading";
  const profile = PAIR_PROFILES[style];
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
  // Fetch the execution snapshot once (candles + tape + depth); higher timeframes need candles only.
  // This keeps the endpoint bounded on Workers Free while preserving same-venue provenance.
  try {
    const m = await loadMarket(env, dataSymbol, profile.executionTimeframe, { provider: providerRaw, market, category: category as any });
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
        const r = await getMarketData("klines", { symbol: dataSymbol, interval: tf, limit: 300, market, category: category as any }, providerOrder(env, providerRaw));
        loaded[tf] = closedCandles(r.data as Kline[], tf, now);
        sources[tf] = { provider: r.provider, fetchedAt: new Date(now).toISOString(), candleCount: loaded[tf].length };
      }
    } catch (e) { failures[tf] = e instanceof Error ? e.message : "market_data_unavailable"; }
  }));
  const execution = loaded[profile.executionTimeframe] || [];
  const htf = Object.fromEntries(profile.contextTimeframes.map(tf => [tf, loaded[tf] || []]));
  const missing = intervals.filter(tf => (loaded[tf]?.length || 0) < 40);
  const analysis = execution.length >= 40 ? analyzeLiquidityFvg(execution, profile.executionTimeframe, { symbol, higherTimeframes: htf, minScore: profile.minimumSetupScore, minRewardRisk: profile.minimumRewardRisk }) : null;
  const executionSource = sources.execution as any;
  const orderFlowAvailable = executionSource?.orderFlowAvailable === true;
  const sessionPass = sessions.length > 0;
  const structuralPass = analysis?.autopilotEligible === true;
  const checks = [
    { id: "closed_candle_history", passed: missing.length === 0, detail: missing.length ? "Insufficient completed candles: " + missing.join(", ") : "All required timeframes have at least 40 completed candles." },
    { id: "london_new_york_session", passed: sessionPass, detail: sessionPass ? "Active confirmation window: " + sessions.join(", ") : "Neither London nor New York is in its weekday 08:00–17:00 local window." },
    { id: "liquidity_sweep_fvg_structure", passed: structuralPass, detail: structuralPass ? "Confirmed first-retest FVG, same-direction liquidity sweep/reclaim, structure alignment and target threshold." : (analysis?.blocks || ["Market structure analysis unavailable."]).join(" ") },
    { id: "tape_and_orderflow", passed: orderFlowAvailable, detail: orderFlowAvailable ? "Execution-venue trade tape and order-book evidence are available." : "Trade tape/order-flow evidence is unavailable; no trade is authorised." },
    { id: "market_data_integrity", passed: Object.keys(failures).length === 0 && missing.length === 0, detail: Object.keys(failures).length ? JSON.stringify(failures) : "No timeframe fetch failures." },
  ];
  const tradeable = checks.every(x => x.passed) && !!analysis?.setup;
  const result = {
    schema: "sigmael.pair-strategy/1",
    engine: "JP SIGMA Market Structure + Liquidity Strategy",
    mode: "read_only_strategy_plan",
    symbol, dataSymbol, provider: providerRaw, market, style, profile,
    asOf: new Date(now).toISOString(),
    session: { active: sessions, required: ["London", "New York"], passed: sessionPass, basis: "DST-correct local weekday 08:00–17:00 centre time" },
    timeframes: Object.fromEntries(intervals.map(tf => [tf, { completedCandles: loaded[tf]?.length || 0, lastClosedAt: loaded[tf]?.at(-1)?.[0] ?? null }])),
    analysis,
    checks,
    decision: tradeable ? analysis!.setup!.direction : "NO_TRADE",
    tradeable,
    entry: tradeable ? analysis!.setup!.entry : null,
    stop: tradeable ? analysis!.setup!.stopLoss : null,
    targets: tradeable ? analysis!.setup!.targets : [],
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
