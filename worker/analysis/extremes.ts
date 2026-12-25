/**
 * Read-only 24-hour extreme forecast. The three active portfolios use Bitget futures; other research symbols retain exchange-consistent failover.
 *
 * Uses completed UTC daily candles for the price-range distribution and completed
 * hourly candles for the recurring time-of-day pattern. Current 24h ticker values
 * are reported as observed context, never substituted for a forward forecast.
 * This is a read-only statistical estimate, not a trade signal.
 */
import { AllProvidersFailed, bitgetProductFor, createMarketFetcher, getMarketData, type Kline, type MarketEnv, type ProviderId, type Ticker } from "../market.ts";
import { TRADING_SYMBOLS } from "../agents/portfolio-config.ts";
import { analyzeStructure, findPivots } from "./structure.ts";

const DAY_MS = 86_400_000;
const HOUR_MS = 3_600_000;

export interface DailyExtremeSample {
  day: number;
  open: number;
  high: number;
  low: number;
  close: number;
  highAt: number;
  lowAt: number;
  upPct: number;
  downPct: number;
}

export interface ExtremeTicker {
  symbol: string;
  lastPrice: number;
  highPrice: number;
  lowPrice: number;
  priceChangePercent?: number;
  volume?: number;
  quoteVolume?: number;
}

const finite = (v: unknown): v is number => typeof v === "number" && Number.isFinite(v);
const clamp = (v: number, lo: number, hi: number) => Math.max(lo, Math.min(hi, v));
const median = (values: number[]) => {
  const a = values.filter(Number.isFinite).sort((x, y) => x - y);
  if (!a.length) return 0;
  const m = Math.floor(a.length / 2);
  return a.length % 2 ? a[m] : (a[m - 1] + a[m]) / 2;
};
const percentile = (values: number[], p: number) => {
  const a = values.filter(Number.isFinite).sort((x, y) => x - y);
  if (!a.length) return 0;
  const i = (a.length - 1) * clamp(p, 0, 1), lo = Math.floor(i), hi = Math.ceil(i);
  return a[lo] + (a[hi] - a[lo]) * (i - lo);
};
function validKline(k: Kline): boolean {
  return Array.isArray(k) && k.length >= 6 && finite(k[0]) && k[0] > 0 &&
    finite(k[1]) && k[1] > 0 && finite(k[2]) && finite(k[3]) && finite(k[4]) &&
    finite(k[5]) && k[5] >= 0 && k[2] >= Math.max(k[1], k[4]) &&
    k[3] <= Math.min(k[1], k[4]) && k[3] > 0;
}

/** Build complete UTC-day timing samples from hourly bars. Partial days are excluded. */
export function hourlyExtremeSamples(rows: Kline[], now = Date.now(), maxDays = 60): DailyExtremeSample[] {
  const groups = new Map<number, Kline[]>();
  for (const k of rows) {
    if (!validKline(k) || k[0] + HOUR_MS > now) continue;
    const day = Math.floor(k[0] / DAY_MS) * DAY_MS;
    const list = groups.get(day) ?? [];
    list.push(k);
    groups.set(day, list);
  }
  const out: DailyExtremeSample[] = [];
  for (const [day, list] of [...groups.entries()].sort((a, b) => a[0] - b[0])) {
    const sorted = [...list].sort((a, b) => a[0] - b[0]);
    // A crypto UTC day should have 24 hourly bars. Allow a small gap, reject sparse feeds.
    if (sorted.length < 18 || day + DAY_MS > now) continue;
    const open = sorted[0][1], close = sorted[sorted.length - 1][4];
    if (!(open > 0)) continue;
    let high = -Infinity, low = Infinity, highAt = 0, lowAt = 0;
    for (const k of sorted) {
      if (k[2] > high) { high = k[2]; highAt = k[0] + HOUR_MS / 2; }
      if (k[3] < low) { low = k[3]; lowAt = k[0] + HOUR_MS / 2; }
    }
    if (!(high >= open && low > 0 && low <= open)) continue;
    out.push({ day, open, high, low, close, highAt, lowAt, upPct: (high / open - 1) * 100, downPct: (1 - low / open) * 100 });
  }
  return out.slice(-Math.max(5, Math.floor(maxDays)));
}

/** Build longer-range range samples from completed daily Bybit candles. */
export function dailyRangeSamples(rows: Kline[], now = Date.now(), maxDays = 1000): DailyExtremeSample[] {
  const out: DailyExtremeSample[] = [];
  const sorted = rows.filter(validKline).slice().sort((a, b) => a[0] - b[0]);
  for (const k of sorted) {
    if (k[0] + DAY_MS > now) continue;
    const open = k[1], high = k[2], low = k[3], close = k[4];
    if (!(open > 0 && high >= open && low > 0 && low <= open)) continue;
    out.push({ day: k[0], open, high, low, close, highAt: k[0], lowAt: k[0], upPct: (high / open - 1) * 100, downPct: (1 - low / open) * 100 });
  }
  return out.slice(-Math.max(5, Math.floor(maxDays)));
}

function circularHour(values: number[]): { hour: number; concentration: number } {
  if (!values.length) return { hour: 0, concentration: 0 };
  let x = 0, y = 0;
  for (const h of values) {
    const a = ((h % 24) + 24) % 24 * Math.PI / 12;
    x += Math.cos(a); y += Math.sin(a);
  }
  const angle = (Math.atan2(y, x) + Math.PI * 2) % (Math.PI * 2);
  return { hour: angle * 12 / Math.PI, concentration: clamp(Math.hypot(x, y) / values.length, 0, 1) };
}
function utcHour(ts: number): number {
  const d = new Date(ts);
  return d.getUTCHours() + d.getUTCMinutes() / 60 + d.getUTCSeconds() / 3600;
}
function nextUtcOccurrence(now: number, hour: number): number {
  const d = new Date(now);
  const start = Date.UTC(d.getUTCFullYear(), d.getUTCMonth(), d.getUTCDate());
  const whole = Math.floor(hour), minute = Math.round((hour - whole) * 60);
  let ts = start + whole * HOUR_MS + minute * 60_000;
  if (ts <= now) ts += DAY_MS;
  return ts;
}
function stability(values: number[]): number {
  if (values.length < 2) return 0;
  const mean = values.reduce((a, b) => a + b, 0) / values.length;
  if (!(mean > 0)) return 0;
  const variance = values.reduce((a, b) => a + (b - mean) ** 2, 0) / values.length;
  return clamp(1 - Math.sqrt(variance) / mean, 0, 1);
}
const round = (v: number, n = 6) => Number(v.toFixed(n));
const average = (values: number[]) => values.length ? values.reduce((a, b) => a + b, 0) / values.length : 0;

/** Describe the current OHLCV regime without treating volume as order-book depth. */
export function buildExtremeMarketContext(hourlyRows: Kline[], dailyRows: Kline[], ticker: ExtremeTicker, now = Date.now()) {
  const hourly = hourlyRows.filter(validKline).filter(k => k[0] + HOUR_MS <= now).slice().sort((a, b) => a[0] - b[0]);
  const daily = dailyRows.filter(validKline).filter(k => k[0] + DAY_MS <= now).slice().sort((a, b) => a[0] - b[0]);
  const last24 = hourly.slice(-24), last = hourly[hourly.length - 1];
  const close24 = hourly.length >= 25 ? hourly[hourly.length - 25][4] : null;
  const close7d = hourly.length >= 169 ? hourly[hourly.length - 169][4] : null;
  const momentum24hPct = last && close24 && close24 > 0 ? (last[4] / close24 - 1) * 100 : null;
  const momentum7dPct = last && close7d && close7d > 0 ? (last[4] / close7d - 1) * 100 : null;
  const tr: number[] = [];
  for (let i = 1; i < hourly.length; i++) {
    const k = hourly[i], prev = hourly[i - 1][4];
    tr.push(Math.max(k[2] - k[3], Math.abs(k[2] - prev), Math.abs(k[3] - prev)));
  }
  const atr14 = average(tr.slice(-14)), baselineAtr = average(tr.slice(-14 * 20));
  const volatilityRatio = baselineAtr > 0 ? atr14 / baselineAtr : null;
  const volatilityRegime = volatilityRatio === null ? "undetermined" : volatilityRatio >= 1.25 ? "elevated" : volatilityRatio <= .8 ? "compressed" : "normal";
  const volume24h = last24.reduce((sum, k) => sum + k[5], 0);
  const averageDailyVolume = average(daily.slice(-20).map(k => k[5]));
  const volumeRatio = averageDailyVolume > 0 ? volume24h / averageDailyVolume : null;
  const high24 = last24.length ? Math.max(...last24.map(k => k[2])) : null;
  const low24 = last24.length ? Math.min(...last24.map(k => k[3])) : null;
  const range24hPct = high24 !== null && low24 !== null && ticker.lastPrice > 0 ? (high24 - low24) / ticker.lastPrice * 100 : null;
  const structureRows = hourly.slice(-300);
  const structure = structureRows.length >= 30 ? analyzeStructure(structureRows, findPivots(structureRows)) : null;
  return {
    trend: structure?.trend ?? "undetermined",
    recentStructureEvents: structure?.events.slice(-5).map(e => ({ type: e.type, direction: e.direction, level: e.level, time: new Date(e.time).toISOString() })) ?? [],
    momentum24hPct: momentum24hPct === null ? null : round(momentum24hPct, 3),
    momentum7dPct: momentum7dPct === null ? null : round(momentum7dPct, 3),
    range24hPct: range24hPct === null ? null : round(range24hPct, 3),
    atr14Pct: ticker.lastPrice > 0 ? round(atr14 / ticker.lastPrice * 100, 3) : null,
    volatilityRegime,
    volatilityRatio: volatilityRatio === null ? null : round(volatilityRatio, 3),
    volume24h: round(volume24h, 4),
    volumeVs20DayAverage: volumeRatio === null ? null : round(volumeRatio, 3),
    quoteVolume24h: finite(ticker.quoteVolume) ? ticker.quoteVolume : null,
    liquidityProxy: "24-hour traded volume is a liquidity proxy only; it is not order-book depth.",
    notIncludedInputs: ["order-book depth", "funding rate", "open interest"],
    candles: { closedHourly: hourly.length, completedDaily: daily.length },
  };
}

export function inferBybitCategory(symbol: string, market: "spot" | "futures"): "spot" | "linear" | "inverse" {
  if (market === "spot") return "spot";
  return /USD$/.test(symbol.toUpperCase()) && !/(USDT|USDC)$/.test(symbol.toUpperCase()) ? "inverse" : "linear";
}

export function forecast24hExtremes(
  hourlyRows: Kline[],
  dailyRows: Kline[],
  ticker: ExtremeTicker,
  now = Date.now(),
) {
  const validTicker = finite(ticker.lastPrice) && ticker.lastPrice > 0 &&
    finite(ticker.highPrice) && ticker.highPrice > 0 &&
    finite(ticker.lowPrice) && ticker.lowPrice > 0 &&
    ticker.highPrice >= ticker.lowPrice;
  const hourly = hourlyExtremeSamples(hourlyRows, now, 60);
  const dailyFromHigherTimeframe = dailyRangeSamples(dailyRows, now, 1000);
  const daily = dailyFromHigherTimeframe.length >= 5 ? dailyFromHigherTimeframe : hourly;
  const observed = validTicker ? {
    lastPrice: ticker.lastPrice,
    high24h: ticker.highPrice,
    low24h: ticker.lowPrice,
    change24hPct: finite(ticker.priceChangePercent) ? ticker.priceChangePercent : null,
    volume24h: finite(ticker.volume) ? ticker.volume : null,
    quoteVolume24h: finite(ticker.quoteVolume) ? ticker.quoteVolume : null,
  } : null;
  if (!validTicker) return {
    status: "unavailable" as const, symbol: ticker.symbol, generatedAt: new Date(now).toISOString(),
    reason: "Bybit did not return a valid last price and 24-hour high/low.", observed, forecast: null,
  };
  if (hourly.length < 5 || daily.length < 5) return {
    status: "insufficient_history" as const, symbol: ticker.symbol, generatedAt: new Date(now).toISOString(),
    reason: "At least five complete UTC days of hourly and daily Bybit candles are required before a forecast is published.",
    observed, forecast: null, history: { hourlyDays: hourly.length, dailyDays: daily.length },
  };

  const up = daily.map(x => x.upPct).filter(x => Number.isFinite(x) && x >= 0);
  const down = daily.map(x => x.downPct).filter(x => Number.isFinite(x) && x >= 0);
  const highHours = hourly.map(x => utcHour(x.highAt)), lowHours = hourly.map(x => utcHour(x.lowAt));
  const highTime = circularHour(highHours), lowTime = circularHour(lowHours);
  const upMedian = median(up), downMedian = median(down);
  const upP25 = percentile(up, .25), upP75 = percentile(up, .75);
  const downP25 = percentile(down, .25), downP75 = percentile(down, .75);
  const current = ticker.lastPrice;
  const highAt = nextUtcOccurrence(now, highTime.hour), lowAt = nextUtcOccurrence(now, lowTime.hour);
  const highPrice = current * (1 + upMedian / 100), lowPrice = current * (1 - downMedian / 100);
  const highRange = { low: current * (1 + upP25 / 100), high: current * (1 + upP75 / 100) };
  const lowRange = { low: current * (1 - downP75 / 100), high: current * (1 - downP25 / 100) };
  const rangeStability = (stability(up) + stability(down)) / 2;
  const timeStability = (highTime.concentration + lowTime.concentration) / 2;
  const historyDepth = (Math.min(hourly.length / 30, 1) + Math.min(daily.length / 180, 1)) / 2;
  const confidence = Math.round(100 * clamp(.4 * rangeStability + .35 * timeStability + .25 * historyDepth, 0, 1));
  const confidenceLabel = confidence >= 75 ? "HIGH PATTERN CONSISTENCY" : confidence >= 50 ? "MODERATE PATTERN CONSISTENCY" : "LOW PATTERN CONSISTENCY";
  const windowMinutes = 60;
  const makeTime = (at: number) => ({ expectedAt: new Date(at).toISOString(), windowStart: new Date(at - windowMinutes * 60_000).toISOString(), windowEnd: new Date(at + windowMinutes * 60_000).toISOString(), precisionMinutes: windowMinutes });
  return {
    status: "ready" as const, symbol: ticker.symbol, generatedAt: new Date(now).toISOString(),
    source: "Bybit V5 public market data",
    observed,
    forecast: {
      horizonHours: 24,
      high: { price: round(highPrice), range: { low: round(highRange.low), high: round(highRange.high) }, excursionPct: round(upMedian, 4), time: makeTime(highAt), typicalUtcHour: round(highTime.hour, 2), timeConsistency: round(highTime.concentration * 100, 1) },
      low: { price: round(lowPrice), range: { low: round(lowRange.low), high: round(lowRange.high) }, excursionPct: round(downMedian, 4), time: makeTime(lowAt), typicalUtcHour: round(lowTime.hour, 2), timeConsistency: round(lowTime.concentration * 100, 1) },
      confidence: { score: confidence, label: confidenceLabel, meaning: "Historical pattern consistency score, not a probability of profit or a guarantee." },
    },
    history: { hourlyDays: hourly.length, dailyDays: dailyFromHigherTimeframe.length, priceSampleDays: daily.length, priceSampleSource: dailyFromHigherTimeframe.length >= 5 ? "1d" : "1h_fallback", timeSampleDays: hourly.length, hourlyCandles: hourlyRows.length, dailyCandles: dailyRows.length },
    methodology: "Median completed-day high/low excursions estimate the next 24-hour price range. Circular time-of-day averages from completed hourly sessions estimate the expected high/low timing. Current Bybit 24-hour high/low are shown separately as observed context.",
    warnings: ["Forecasts are statistical estimates, not certain prices or times.", "Timing is based on hourly candles; each time window is approximate to ±60 minutes.", "Low pattern consistency or short history should reduce reliance on the estimate."],
  };
}

/** Out-of-sample rolling 24-hour validation. Every forecast is trained only on candles before its evaluation time. */
export function backtest24hExtremes(hourlyRows: Kline[], dailyRows: Kline[], now = Date.now(), sampleDays = 7) {
  const hourly = hourlyRows.filter(validKline).slice().sort((a, b) => a[0] - b[0]);
  const daily = dailyRows.filter(validKline).slice().sort((a, b) => a[0] - b[0]);
  const count = Math.max(3, Math.min(14, Math.floor(sampleDays)));
  const latestStart = Math.floor(now / HOUR_MS) * HOUR_MS - DAY_MS;
  const samples: Array<{ evaluatedAt: string; predictedHighPrice: number; actualHighPrice: number; predictedLowPrice: number; actualLowPrice: number; predictedHighAt: string; actualHighAt: string; predictedLowAt: string; actualLowAt: string; highHit: boolean; lowHit: boolean; highTimeHit: boolean; lowTimeHit: boolean; highErrorPct: number; lowErrorPct: number; highTimeErrorMinutes: number; lowTimeErrorMinutes: number }> = [];
  for (let offset = count - 1; offset >= 0; offset--) {
    const start = latestStart - offset * DAY_MS, end = start + DAY_MS;
    const dayStart = Math.floor(start / DAY_MS) * DAY_MS;
    const trainingHourly = hourly.filter(k => k[0] < start);
    // Daily candles are admitted only when their entire UTC day ended before the forecast time.
    const trainingDaily = daily.filter(k => k[0] < dayStart);
    const previous = trainingHourly.filter(k => k[0] >= start - DAY_MS);
    const target = hourly.filter(k => k[0] >= start && k[0] < end);
    if (previous.length < 20 || target.length < 20) continue;
    const prior = previous[previous.length - 1];
    const historicalTicker: ExtremeTicker = {
      symbol: "BACKTEST", lastPrice: prior[4],
      highPrice: Math.max(...previous.map(k => k[2])),
      lowPrice: Math.min(...previous.map(k => k[3])),
    };
    const prediction = forecast24hExtremes(trainingHourly, trainingDaily, historicalTicker, start);
    if (prediction.status !== "ready") continue;
    const highBar = target.reduce((best, k) => k[2] > best[2] ? k : best, target[0]);
    const lowBar = target.reduce((best, k) => k[3] < best[3] ? k : best, target[0]);
    const actualHighAt = highBar[0] + HOUR_MS / 2, actualLowAt = lowBar[0] + HOUR_MS / 2;
    const predictedHighAt = Date.parse(prediction.forecast.high.time.expectedAt);
    const predictedLowAt = Date.parse(prediction.forecast.low.time.expectedAt);
    const highWindowStart = Date.parse(prediction.forecast.high.time.windowStart), highWindowEnd = Date.parse(prediction.forecast.high.time.windowEnd);
    const lowWindowStart = Date.parse(prediction.forecast.low.time.windowStart), lowWindowEnd = Date.parse(prediction.forecast.low.time.windowEnd);
    samples.push({
      evaluatedAt: new Date(start).toISOString(),
      predictedHighPrice: prediction.forecast.high.price, actualHighPrice: highBar[2],
      predictedLowPrice: prediction.forecast.low.price, actualLowPrice: lowBar[3],
      predictedHighAt: prediction.forecast.high.time.expectedAt, actualHighAt: new Date(actualHighAt).toISOString(),
      predictedLowAt: prediction.forecast.low.time.expectedAt, actualLowAt: new Date(actualLowAt).toISOString(),
      highHit: highBar[2] >= prediction.forecast.high.price,
      lowHit: lowBar[3] <= prediction.forecast.low.price,
      highTimeHit: actualHighAt >= highWindowStart && actualHighAt <= highWindowEnd,
      lowTimeHit: actualLowAt >= lowWindowStart && actualLowAt <= lowWindowEnd,
      highErrorPct: Math.abs(prediction.forecast.high.price - highBar[2]) / highBar[2] * 100,
      lowErrorPct: Math.abs(prediction.forecast.low.price - lowBar[3]) / lowBar[3] * 100,
      highTimeErrorMinutes: Math.abs(predictedHighAt - actualHighAt) / 60_000,
      lowTimeErrorMinutes: Math.abs(predictedLowAt - actualLowAt) / 60_000,
    });
  }
  if (samples.length < 3) return {
    status: "insufficient_history" as const, sampleCount: samples.length, requiredSamples: 3,
    reason: "At least three completed rolling 24-hour forecast windows are required for validation.",
    samples,
  };
  const pct = (key: "highHit" | "lowHit" | "highTimeHit" | "lowTimeHit") => round(samples.filter(s => s[key]).length / samples.length * 100, 1);
  return {
    status: "ready" as const, window: "rolling_24h" as const, sampleCount: samples.length,
    highPriceHitRatePct: pct("highHit"), lowPriceHitRatePct: pct("lowHit"),
    highTimeWindowHitRatePct: pct("highTimeHit"), lowTimeWindowHitRatePct: pct("lowTimeHit"),
    meanAbsoluteHighPriceErrorPct: round(average(samples.map(s => s.highErrorPct)), 3),
    meanAbsoluteLowPriceErrorPct: round(average(samples.map(s => s.lowErrorPct)), 3),
    meanAbsoluteHighTimeErrorMinutes: round(average(samples.map(s => s.highTimeErrorMinutes)), 1),
    meanAbsoluteLowTimeErrorMinutes: round(average(samples.map(s => s.lowTimeErrorMinutes)), 1),
    samples,
    note: "Historical out-of-sample hit rates describe past windows; they are not probabilities for the next window.",
  };
}

const jsonHeaders = { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" };
const reply = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: jsonHeaders });

/** Read-only API route with exchange-consistent provider failover. */
export async function handleExtremeForecast(request: Request, env: MarketEnv, fetchImpl: typeof fetch = fetch): Promise<Response> {
  const url = new URL(request.url);
  if (request.method !== "GET") return reply({ error: "method_not_allowed" }, 405);
  const symbol = (url.searchParams.get("symbol") || "BTCUSDT").trim().toUpperCase();
  if (!/^[A-Z0-9]{5,20}$/.test(symbol)) return reply({ error: "invalid_symbol" }, 400);
  const market = url.searchParams.get("market") || "spot";
  if (market !== "spot" && market !== "futures") return reply({ error: "invalid_market" }, 400);
  const portfolioBitget = market === "futures" && TRADING_SYMBOLS.includes(symbol as (typeof TRADING_SYMBOLS)[number]);
  const category = url.searchParams.get("category") || (portfolioBitget ? "USDT-FUTURES" : inferBybitCategory(symbol, market));
  if (portfolioBitget ? category !== "USDT-FUTURES" : (!(["spot", "linear", "inverse"] as string[]).includes(category) || (market === "spot" && category !== "spot") || (market === "futures" && category === "spot")))
    return reply({ error: "invalid_category" }, 400);

  // Portfolio forecasts use Bitget futures exclusively; research symbols retain same-venue failover.
  const providers: ProviderId[] = portfolioBitget ? ["bitget_mix"] : market === "spot"
    ? ["bybit", "binance", "okx", "bitget"]
    : ["bybit", "binance_usdm", "okx", "bitget_mix"];
  const marketFetch = createMarketFetcher(env, fetchImpl);
  const failures: Array<{ provider: ProviderId; endpoint: string; attempts: unknown[] }> = [];
  let selected: { provider: ProviderId; hourly: Kline[]; daily: Kline[]; ticker: Ticker; dailyUnavailable: boolean } | null = null;

  for (const provider of providers) {
    const params = {
      symbol, interval: "1h", limit: 1000, market: market as "spot" | "futures",
      ...(provider === "bybit" ? { category: category as "spot" | "linear" | "inverse" } : {}),
      ...(provider === "bitget_mix" ? { productType: bitgetProductFor(symbol) } : {}),
    };
    const [hourly, daily, tick] = await Promise.allSettled([
      getMarketData("klines", params, [provider], marketFetch),
      getMarketData("klines", { ...params, interval: "1d" }, [provider], marketFetch),
      getMarketData("ticker", params, [provider], marketFetch),
    ]);
    if (daily.status === "rejected") {
      const error = daily.reason;
      failures.push({
        provider, endpoint: "daily",
        attempts: error instanceof AllProvidersFailed
          ? error.attempts.map(({ provider: id, host, status, errorClass, latencyMs }) => ({ provider: id, host, status, errorClass, latencyMs }))
          : [{ error: error instanceof Error ? error.message : "unknown_error" }],
      });
    }
    if (hourly.status !== "fulfilled" || tick.status !== "fulfilled") {
      for (const [endpoint, result] of [["hourly", hourly], ["ticker", tick]] as const) {
        if (result.status === "rejected") {
          const error = result.reason;
          failures.push({
            provider, endpoint,
            attempts: error instanceof AllProvidersFailed
              ? error.attempts.map(({ provider: id, host, status, errorClass, latencyMs }) => ({ provider: id, host, status, errorClass, latencyMs }))
              : [{ error: error instanceof Error ? error.message : "unknown_error" }],
          });
        }
      }
      continue;
    }
    selected = {
      provider,
      hourly: Array.isArray(hourly.value.data) ? hourly.value.data as Kline[] : [],
      daily: daily.status === "fulfilled" && Array.isArray(daily.value.data) ? daily.value.data as Kline[] : [],
      ticker: tick.value.data as Ticker,
      dailyUnavailable: daily.status === "rejected",
    };
    break;
  }

  if (!selected) return reply({
    error: "market_data_unavailable",
    detail: "No single exchange returned both hourly candles and a valid 24-hour ticker; no cross-exchange data was combined.",
    symbol, market, failures,
  }, 502);

  const now = Date.now();
  const result = forecast24hExtremes(selected.hourly, selected.daily, selected.ticker, now);
  const sourceNames: Record<ProviderId, string> = {
    bybit: "Bybit V5", binance: "Binance Spot", binance_usdm: "Binance USDⓈ-M",
    okx: "OKX V5", bitget: "Bitget Spot", bitget_mix: "Bitget Mix Futures",
  };
  const source = sourceNames[selected.provider] + " public market data";
  const context = buildExtremeMarketContext(selected.hourly, selected.daily, selected.ticker, now);
  const backtest = backtest24hExtremes(selected.hourly, selected.daily, now);
  const historyWarning = selected.dailyUnavailable || (result.status === "ready" && result.history.priceSampleSource === "1h_fallback")
    ? "Long-range daily candles unavailable from the selected exchange; this estimate uses available completed hourly sessions."
    : null;
  return reply({
    ...result,
    source,
    provider: selected.provider,
    marketContext: context,
    backtest,
    historyWarning,
    failover: selected.provider !== providers[0],
    providerFailures: failures,
  });
}
