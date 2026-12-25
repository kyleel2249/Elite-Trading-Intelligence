import { ACCOUNT_REGION, PROHIBITED_COUNTRIES } from "./bitget/jurisdiction.ts";
import { fromPhoneFeed } from "./phone/feed.ts";
/**
 * ETI public market-data layer. Bybit REST runs from Cloudflare Workers; Bitget public REST
 * uses a private smart-placed service-binding gateway with CAPI/V2 recovery; live WebSocket streams remain browser-native.
 * No paid relay or public-market API keys are required. Venue selection is explicit and never cross-substituted.
 */

export interface MarketEnv {
  MARKET_PROVIDER_ORDER?: string;
  /** Shared secret used only to authenticate calls to the private market-data service Worker. */
  ETI_EXECUTION_TOKEN?: string;
  /** Optional non-Cloudflare egress relay for Bitget public market data. */
  ETI_MARKET_GATEWAY_URL?: string;
  ETI_MARKET_GATEWAY_TOKEN?: string;
  /** Isolated D1 binding for the persisted Bitget catalogue. */
  ETI_MARKET_DB?: unknown;
  /** Private smart-placed Worker used for Bitget public market-data egress. */
  MARKET_DATA_GATEWAY?: { fetch(input: RequestInfo | URL, init?: RequestInit): Promise<Response> };
}

import { snapshotRows, type CatalogueCategory, type CatalogueDb } from "./bitget/catalogue-store.ts";
export type ProviderId = "binance" | "bybit" | "okx" | "binance_usdm" | "bitget" | "bitget_mix";
export type MarketKind = "spot" | "futures";
/** Where a pair is listed. Binance is the default; Bitget is selected explicitly per request (venue=bitget) and is never silently substituted for Binance data. */
export type Venue = "binance" | "bybit" | "bitget" | "okx";
export type BitgetProductType = "USDT-FUTURES" | "USDC-FUTURES" | "COIN-FUTURES";
export const BITGET_PRODUCT_TYPES: BitgetProductType[] = ["USDT-FUTURES", "USDC-FUTURES", "COIN-FUTURES"];
export type Endpoint = "klines" | "depth" | "trades" | "ticker";
/** [openTime, open, high, low, close, volume, takerBuyBaseVolume?]. The optional 7th field is the exchange-reported aggressive-buy volume (Binance klines only). */
export type Kline = [number, number, number, number, number, number, number?];

export interface Attempt {
  provider: ProviderId;
  host: string;
  status: number | null;
  ok: boolean;
  errorClass: string | null;
  latencyMs: number;
  detail?: string;
}

interface Params {
  symbol: string;
  interval: string;
  limit: number;
  /** "futures" = Binance USDⓈ-M perpetuals only. Never mixed with spot and never failed over to another exchange. */
  market?: MarketKind;
  /** "bitget" routes the request to Bitget (spot, or its perpetual futures when market=futures). Default Binance. */
  venue?: Venue;
  /** Bybit spot/linear/inverse or Bitget SPOT/MARGIN/futures product category. */
  category?: "spot" | "linear" | "inverse" | "option" | "swap" | "SPOT" | "MARGIN" | BitgetProductType;
  productType?: BitgetProductType;
}

interface UpstreamRequest {
  path: string;
  query: Record<string, string>;
}

class Unsupported extends Error {}
class InvalidPayload extends Error {}

export const ALL_PROVIDERS: ProviderId[] = ["binance", "binance_usdm", "bybit", "okx", "bitget", "bitget_mix"];
export const INTERVALS = ["1m", "3m", "5m", "15m", "30m", "1h", "2h", "4h", "6h", "8h", "12h", "1d", "3d", "1w", "1M"];

export const INTERVAL_SECONDS: Record<string, number> = {
  "1m": 60, "3m": 180, "5m": 300, "15m": 900, "30m": 1800, "1h": 3600, "2h": 7200, "4h": 14400,
  "6h": 21600, "8h": 28800, "12h": 43200, "1d": 86400, "3d": 259200, "1w": 604800, "1M": 2592000,
};

const BYBIT_INTERVAL: Record<string, string> = {
  "1m": "1", "3m": "3", "5m": "5", "15m": "15", "30m": "30", "1h": "60", "2h": "120", "4h": "240",
  "6h": "360", "12h": "720", "1d": "D", "1w": "W", "1M": "M",
};
// "utc" variants align day/week/month candles with Binance's UTC boundaries.
const OKX_INTERVAL: Record<string, string> = {
  "1m": "1m", "3m": "3m", "5m": "5m", "15m": "15m", "30m": "30m", "1h": "1H", "2h": "2H", "4h": "4H",
  "6h": "6H", "12h": "12H", "1d": "1Dutc", "3d": "3Dutc", "1w": "1Wutc", "1M": "1Mutc",
};

const QUOTES = ["USDT", "USDC", "FDUSD", "BUSD", "BTC", "ETH"];
function okxSymbol(symbol: string, market: MarketKind = "spot"): string {
  for (const q of QUOTES) {
    if (symbol.endsWith(q) && symbol.length - q.length >= 2) return symbol.slice(0, -q.length) + "-" + q + (market === "futures" ? "-SWAP" : "");
  }
  throw new Unsupported("symbol_format");
}

const REQUEST_TIMEOUT_MS = 12000;
import { classify } from "./markets.ts";
import { bitgetOnly, isFxPerp } from "./trade-desk/instruments.ts";
const UA = "Mozilla/5.0 (compatible; ETI-Market-Data/1.0)";

// ---------------------------------------------------------------- helpers

function num(v: unknown): number {
  const n = typeof v === "number" ? v : typeof v === "string" && v.trim() !== "" ? Number(v) : NaN;
  if (!Number.isFinite(n)) throw new InvalidPayload("non_numeric_value");
  return n;
}

export function classifyStatus(status: number): string {
  if (status === 403) return "http_403_blocked";
  if (status === 451) return "http_451_geo_restricted";
  if (status === 429 || status === 418) return "http_429_rate_limited";
  if (status === 401) return "http_401_unauthorized";
  if (status >= 500) return "http_5xx_upstream_error";
  if (status >= 400) return "http_4xx_rejected";
  return "http_unexpected";
}

// ------------------------------------------------------------- validation

export function validateKlines(rows: Kline[], limit: number): Kline[] {
  if (!Array.isArray(rows) || rows.length === 0) throw new InvalidPayload("empty_klines");
  const byTime = new Map<number, Kline>();
  for (const r of rows) {
    const [t, o, h, l, c, v] = r;
    if (![t, o, h, l, c, v].every(Number.isFinite)) throw new InvalidPayload("non_finite_candle");
    if (t <= 0 || o <= 0 || h <= 0 || l <= 0 || c <= 0 || v < 0) throw new InvalidPayload("non_positive_candle");
    if (l > h) throw new InvalidPayload("low_above_high");
    const eps = 1e-9;
    if (o < l * (1 - eps) || o > h * (1 + eps) || c < l * (1 - eps) || c > h * (1 + eps)) {
      throw new InvalidPayload("open_close_outside_range");
    }
    byTime.set(t, r);
  }
  const out = [...byTime.values()].sort((a, b) => a[0] - b[0]);
  return out.slice(-limit);
}

export interface Depth { bids: [number, number][]; asks: [number, number][] }
export function validateDepth(d: Depth): Depth {
  const fix = (side: [number, number][]) => side.map(([p, q]) => {
    if (!(Number.isFinite(p) && p > 0 && Number.isFinite(q) && q >= 0)) throw new InvalidPayload("bad_book_level");
    return [p, q] as [number, number];
  }).filter(([, q]) => q > 0);
  const bids = fix(d.bids).sort((a, b) => b[0] - a[0]);
  const asks = fix(d.asks).sort((a, b) => a[0] - b[0]);
  if (!bids.length || !asks.length) throw new InvalidPayload("empty_order_book");
  if (bids[0][0] >= asks[0][0]) throw new InvalidPayload("crossed_order_book");
  return { bids, asks };
}

export interface Trade { time: number; price: number; qty: number; isBuyerMaker: boolean }
export function validateTrades(trades: Trade[]): Trade[] {
  if (!Array.isArray(trades) || !trades.length) throw new InvalidPayload("empty_trades");
  for (const t of trades) {
    if (!(Number.isFinite(t.time) && t.time > 0 && Number.isFinite(t.price) && t.price > 0 && Number.isFinite(t.qty) && t.qty > 0)) {
      throw new InvalidPayload("bad_trade");
    }
  }
  return [...trades].sort((a, b) => b.time - a.time);
}

export interface Ticker {
  symbol: string; lastPrice: number; priceChangePercent: number;
  highPrice: number; lowPrice: number; volume: number; quoteVolume: number;
  markPrice?: number; indexPrice?: number; fundingRate?: number; openInterest?: number;
  bidPrice?: number; askPrice?: number; timestamp?: number;
}
function validateTicker(t: Ticker): Ticker {
  if (!(t.lastPrice > 0 && t.highPrice > 0 && t.lowPrice > 0 && t.volume >= 0)) throw new InvalidPayload("bad_ticker");
  return t;
}

// --------------------------------------------------------------- providers

interface ProviderSpec {
  hosts: string[];
  request(endpoint: Endpoint, p: Params): UpstreamRequest;
  parse(endpoint: Endpoint, json: any, p: Params): unknown;
}

const asArray = (v: unknown, what: string): any[] => {
  if (!Array.isArray(v)) throw new InvalidPayload(what);
  return v;
};

// Bitget granularity names. Day/week/month and 6h/12h use the UTC-aligned variants so candles line up with the other venues.
// Exact Bitget V3 granularities. Wider intervals are safely aggregated from
// documented 1H/1D candles instead of sending unsupported interval strings.
const BITGET_SPOT_GRAN: Record<string, string> = {
  "1m": "1m", "3m": "3m", "5m": "5m", "15m": "15m", "30m": "30m",
  "1h": "1H", "2h": "1H", "4h": "4H", "6h": "6H", "8h": "1H", "12h": "12H",
  "1d": "1D", "3d": "1D", "1w": "1D", "1M": "1D",
};
const BITGET_MIX_GRAN: Record<string, string> = { ...BITGET_SPOT_GRAN };
/** Bitget futures product type from the contract symbol when the caller did not say: ...USDT, ...USDC / ...PERP, ...USD (coin-margined). */
export function bitgetProductFor(symbol: string): BitgetProductType {
  if (/USDC$|PERP$/.test(symbol)) return "USDC-FUTURES";
  if (/USDT$/.test(symbol)) return "USDT-FUTURES";
  if (/USD$/.test(symbol)) return "COIN-FUTURES";
  return "USDT-FUTURES";
}
/** Spot and futures share one envelope ({code:"00000", data}) and the same row shapes, so one parser serves both. Anything unexpected is a provider failure, never a guess. */
function aggregateBitgetKlines(rows: Kline[], interval: string, limit: number): Kline[] {
  const start = (time: number): number => {
    const d = new Date(time);
    if (interval === "1M") return Date.UTC(d.getUTCFullYear(), d.getUTCMonth(), 1);
    if (interval === "1w") return Date.UTC(d.getUTCFullYear(), d.getUTCMonth(), d.getUTCDate() - ((d.getUTCDay() + 6) % 7));
    const seconds = interval === "2h" ? 7200 : interval === "8h" ? 28800 : interval === "3d" ? 259200 : 0;
    return seconds ? Math.floor(time / (seconds * 1000)) * seconds * 1000 : time;
  };
  const grouped = new Map<number, Kline>();
  for (const row of rows) {
    const key = start(row[0]), current = grouped.get(key);
    if (!current) grouped.set(key, [key, row[1], row[2], row[3], row[4], row[5]]);
    else { current[2] = Math.max(current[2], row[2]); current[3] = Math.min(current[3], row[3]); current[4] = row[4]; current[5] += row[5]; }
  }
  return [...grouped.values()].sort((a, b) => a[0] - b[0]).slice(-limit);
}
function bitgetCandleRequest(p: Params, granularity: Record<string, string>) {
  const aggregateFactor = p.interval === "2h" ? 2 : p.interval === "8h" ? 8 : p.interval === "3d" ? 3 : p.interval === "1w" ? 7 : p.interval === "1M" ? 31 : 1;
  const limit = Math.min(1000, Math.max(p.limit, p.limit * aggregateFactor));
  return { interval: granularity[p.interval], limit: String(limit), aggregate: aggregateFactor > 1 };
}
function parseBitget(endpoint: Endpoint, j: any, p: Params): unknown {
  if (!j || j.code !== "00000" || j.data === undefined || j.data === null) throw new InvalidPayload("bitget_rejected_" + (j && j.code));
  const d = j.data;
  if (endpoint === "klines") {
    const requestFactor = p.interval === "2h" ? 2 : p.interval === "8h" ? 8 : p.interval === "3d" ? 3 : p.interval === "1w" ? 7 : p.interval === "1M" ? 31 : 1;
    const rows = validateKlines(asArray(d, "klines_not_array").map((a) => { const r = asArray(a, "kline_row"); return [num(r[0]), num(r[1]), num(r[2]), num(r[3]), num(r[4]), num(r[5])] as Kline; }), Math.min(1000, p.limit * requestFactor));
    return requestFactor > 1 ? aggregateBitgetKlines(rows, p.interval, p.limit) : rows.slice(-p.limit);
  }
  if (endpoint === "depth") {
    const lv = (x: unknown) => asArray(x, "book_side").map((a) => [num(a[0]), num(a[1])] as [number, number]);
    return validateDepth({ bids: lv(d.bids ?? d.b), asks: lv(d.asks ?? d.a) });
  }
  if (endpoint === "trades") return validateTrades(asArray(d, "trades_not_array").map((t) => ({ time: num(t.ts), price: num(t.price), qty: num(t.size), isBuyerMaker: String(t.side).toLowerCase() === "sell" })));
  const t = asArray(d, "ticker_list")[0];
  if (!t) throw new InvalidPayload("empty_ticker");
  const last = num(t.lastPrice ?? t.lastPr), open = Number(t.openPrice24h ?? t.open ?? t.open24h), ratio = Number(t.price24hPcnt), ch = Number(t.change24h);
  const pct = Number.isFinite(ratio) ? ratio * 100 : Number.isFinite(ch) ? ch * 100 : Number.isFinite(open) && open > 0 ? ((last - open) / open) * 100 : NaN;
  return validateTicker({
    symbol: p.symbol, lastPrice: last, priceChangePercent: num(pct),
    highPrice: num(t.highPrice24h ?? t.high24h), lowPrice: num(t.lowPrice24h ?? t.low24h),
    volume: num(t.volume24h ?? t.baseVolume), quoteVolume: num(t.turnover24h ?? t.quoteVolume ?? t.usdtVolume),
    ...(Number.isFinite(Number(t.markPrice)) ? { markPrice: num(t.markPrice) } : {}),
    ...(Number.isFinite(Number(t.indexPrice)) ? { indexPrice: num(t.indexPrice) } : {}),
    ...(Number.isFinite(Number(t.fundingRate)) ? { fundingRate: num(t.fundingRate) } : {}),
    ...(Number.isFinite(Number(t.openInterest ?? t.holdingAmount)) ? { openInterest: num(t.openInterest ?? t.holdingAmount) } : {}),
    ...(Number.isFinite(Number(t.bid1Price ?? t.bidPr)) ? { bidPrice: num(t.bid1Price ?? t.bidPr) } : {}),
    ...(Number.isFinite(Number(t.ask1Price ?? t.askPr)) ? { askPrice: num(t.ask1Price ?? t.askPr) } : {}),
    ...(Number.isFinite(Number(t.ts)) ? { timestamp: num(t.ts) } : {}),
  });
}

const PROVIDERS: Record<ProviderId, ProviderSpec> = {
  binance: {
    // data-api.binance.vision is Binance's official market-data-only mirror.
    hosts: ["https://data-api.binance.vision", "https://api-gcp.binance.com", "https://api.binance.com"],
    request(endpoint, p): UpstreamRequest {
      if (endpoint === "klines") return { path: "/api/v3/klines", query: { symbol: p.symbol, interval: p.interval, limit: String(p.limit) } };
      if (endpoint === "depth") return { path: "/api/v3/depth", query: { symbol: p.symbol, limit: String(p.limit) } };
      if (endpoint === "trades") return { path: "/api/v3/trades", query: { symbol: p.symbol, limit: String(p.limit) } };
      return { path: "/api/v3/ticker/24hr", query: { symbol: p.symbol } };
    },
    parse(endpoint, j, p) {
      if (endpoint === "klines") {
        return validateKlines(asArray(j, "klines_not_array").map((r) => {
          const a = asArray(r, "kline_row");
          const k: Kline = [num(a[0]), num(a[1]), num(a[2]), num(a[3]), num(a[4]), num(a[5])], tb = Number(a[9]);
          if (a[9] !== undefined && Number.isFinite(tb) && tb >= 0 && tb <= k[5] * 1.0001) k.push(tb); // only a plausible exchange-reported value is kept
          return k;
        }), p.limit);
      }
      if (endpoint === "depth") {
        const lv = (x: unknown) => asArray(x, "book_side").map((r) => [num(r[0]), num(r[1])] as [number, number]);
        return validateDepth({ bids: lv(j.bids), asks: lv(j.asks) });
      }
      if (endpoint === "trades") {
        return validateTrades(asArray(j, "trades_not_array").map((t) => ({
          time: num(t.time), price: num(t.price), qty: num(t.qty), isBuyerMaker: Boolean(t.isBuyerMaker),
        })));
      }
      return validateTicker({
        symbol: p.symbol, lastPrice: num(j.lastPrice), priceChangePercent: num(j.priceChangePercent),
        highPrice: num(j.highPrice), lowPrice: num(j.lowPrice), volume: num(j.volume), quoteVolume: num(j.quoteVolume),
      });
    },
  },

  // Binance USDⓈ-M futures (perpetual contracts, including equity/commodity/index perpetuals where listed). Same payload shapes as spot.
  binance_usdm: {
    hosts: ["https://fapi.binance.com"],
    request(endpoint, p): UpstreamRequest {
      if (endpoint === "klines") return { path: "/fapi/v1/klines", query: { symbol: p.symbol, interval: p.interval, limit: String(p.limit) } };
      if (endpoint === "depth") return { path: "/fapi/v1/depth", query: { symbol: p.symbol, limit: String(p.limit) } };
      if (endpoint === "trades") return { path: "/fapi/v1/trades", query: { symbol: p.symbol, limit: String(p.limit) } };
      return { path: "/fapi/v1/ticker/24hr", query: { symbol: p.symbol } };
    },
    parse(endpoint, j, p) { return PROVIDERS.binance.parse(endpoint, j, p); },
  },

  bybit: {
    hosts: ["https://api.bybit.com", "https://api.bytick.com"],
    request(endpoint, p): UpstreamRequest {
      if (endpoint === "klines") {
        const iv = BYBIT_INTERVAL[p.interval];
        if (!iv) throw new Unsupported("interval");
        return { path: "/v5/market/kline", query: { category: p.category ?? (p.market === "futures" ? "linear" : "spot"), symbol: p.symbol, interval: iv, limit: String(Math.min(p.limit, 1000)) } };
      }
      if (endpoint === "depth") return { path: "/v5/market/orderbook", query: { category: p.category ?? (p.market === "futures" ? "linear" : "spot"), symbol: p.symbol, limit: String(Math.min(p.limit, 200)) } };
      if (endpoint === "trades") return { path: "/v5/market/recent-trade", query: { category: p.category ?? (p.market === "futures" ? "linear" : "spot"), symbol: p.symbol, limit: String(Math.min(p.limit, 60)) } };
      return { path: "/v5/market/tickers", query: { category: p.category ?? (p.market === "futures" ? "linear" : "spot"), symbol: p.symbol } };
    },
    parse(endpoint, j, p) {
      if (!j || j.retCode !== 0 || !j.result) throw new InvalidPayload("bybit_rejected_" + (j && j.retCode));
      const r = j.result;
      if (endpoint === "klines") {
        return validateKlines(asArray(r.list, "klines_not_array").map((a) => [num(a[0]), num(a[1]), num(a[2]), num(a[3]), num(a[4]), num(a[5])] as Kline), p.limit);
      }
      if (endpoint === "depth") {
        const lv = (x: unknown) => asArray(x, "book_side").map((a) => [num(a[0]), num(a[1])] as [number, number]);
        return validateDepth({ bids: lv(r.b), asks: lv(r.a) });
      }
      if (endpoint === "trades") {
        return validateTrades(asArray(r.list, "trades_not_array").map((t) => ({
          time: num(t.time), price: num(t.price), qty: num(t.size), isBuyerMaker: String(t.side).toLowerCase() === "sell",
        })));
      }
      const t = asArray(r.list, "ticker_list")[0];
      if (!t) throw new InvalidPayload("empty_ticker");
      return validateTicker({
        symbol: p.symbol, lastPrice: num(t.lastPrice), priceChangePercent: num(t.price24hPcnt) * 100,
        highPrice: num(t.highPrice24h), lowPrice: num(t.lowPrice24h), volume: num(t.volume24h), quoteVolume: num(t.turnover24h),
        ...(Number.isFinite(Number(t.markPrice)) ? { markPrice: num(t.markPrice) } : {}),
        ...(Number.isFinite(Number(t.indexPrice)) ? { indexPrice: num(t.indexPrice) } : {}),
        ...(Number.isFinite(Number(t.fundingRate)) ? { fundingRate: num(t.fundingRate) } : {}),
        ...(Number.isFinite(Number(t.openInterest)) ? { openInterest: num(t.openInterest) } : {}),
        ...(Number.isFinite(Number(t.bid1Price)) ? { bidPrice: num(t.bid1Price) } : {}),
        ...(Number.isFinite(Number(t.ask1Price)) ? { askPrice: num(t.ask1Price) } : {}),
        ...(Number.isFinite(Number(t.ts)) ? { timestamp: num(t.ts) } : {}),
      });
    },
  },

  okx: {
    hosts: ["https://www.okx.com", "https://aws.okx.com"],
    request(endpoint, p): UpstreamRequest {
      const inst = okxSymbol(p.symbol, p.market);
      if (endpoint === "klines") {
        const bar = OKX_INTERVAL[p.interval];
        if (!bar) throw new Unsupported("interval");
        return { path: "/api/v5/market/candles", query: { instId: inst, bar, limit: String(Math.min(p.limit, 300)) } };
      }
      if (endpoint === "depth") return { path: "/api/v5/market/books", query: { instId: inst, sz: String(Math.min(p.limit, 400)) } };
      if (endpoint === "trades") return { path: "/api/v5/market/trades", query: { instId: inst, limit: String(Math.min(p.limit, 500)) } };
      return { path: "/api/v5/market/ticker", query: { instId: inst } };
    },
    parse(endpoint, j, p) {
      if (!j || j.code !== "0" || !Array.isArray(j.data)) throw new InvalidPayload("okx_rejected_" + (j && j.code));
      if (endpoint === "klines") {
        return validateKlines(j.data.map((a: any[]) => [num(a[0]), num(a[1]), num(a[2]), num(a[3]), num(a[4]), num(a[5])] as Kline), p.limit);
      }
      if (endpoint === "depth") {
        const b = j.data[0];
        if (!b) throw new InvalidPayload("empty_order_book");
        const lv = (x: unknown) => asArray(x, "book_side").map((a) => [num(a[0]), num(a[1])] as [number, number]);
        return validateDepth({ bids: lv(b.bids), asks: lv(b.asks) });
      }
      if (endpoint === "trades") {
        return validateTrades(j.data.map((t: any) => ({
          time: num(t.ts), price: num(t.px), qty: num(t.sz), isBuyerMaker: String(t.side).toLowerCase() === "sell",
        })));
      }
      const t = j.data[0];
      if (!t) throw new InvalidPayload("empty_ticker");
      const open = num(t.open24h), last = num(t.last);
      return validateTicker({
        symbol: p.symbol, lastPrice: last, priceChangePercent: open > 0 ? ((last - open) / open) * 100 : 0,
        highPrice: num(t.high24h), lowPrice: num(t.low24h), volume: num(t.vol24h), quoteVolume: num(t.volCcy24h),
      });
    },
  },

  // Bitget public market data (no credentials). Spot and USDT/USDC/coin-margined perpetuals are separate providers because their paths and
  // granularity names differ. Used only when a request explicitly asks for venue=bitget.
  bitget: {
    hosts: ["https://api.bitget.com"],
    request(endpoint, p): UpstreamRequest {
      // Bitget's margin instrument list is distinct, but its documented candles,
      // order book and ticker use the underlying SPOT category. Margin fills accept MARGIN.
      const category = p.category === "MARGIN" && endpoint === "trades" ? "MARGIN" : "SPOT";
      const candle = bitgetCandleRequest(p, BITGET_SPOT_GRAN);
      if (endpoint === "klines") {
        if (!candle.interval) throw new Unsupported("bitget_spot_interval");
        return { path: "/api/v3/market/candles", query: { category, symbol: p.symbol, interval: candle.interval, type: "market", limit: candle.limit } };
      }
      if (endpoint === "depth") return { path: "/api/v3/market/orderbook", query: { category, symbol: p.symbol, limit: String(Math.min(p.limit, 100)) } };
      if (endpoint === "trades") return { path: "/api/v3/market/fills", query: { category, symbol: p.symbol, limit: String(Math.min(p.limit, 100)) } };
      return { path: "/api/v3/market/tickers", query: { category, symbol: p.symbol } };
    },
    parse: parseBitget,
  },
  bitget_mix: {
    hosts: ["https://api.bitget.com"],
    request(endpoint, p): UpstreamRequest {
      const category = p.productType ?? (p.category && BITGET_PRODUCT_TYPES.includes(p.category as BitgetProductType) ? p.category as BitgetProductType : bitgetProductFor(p.symbol));
      const candle = bitgetCandleRequest(p, BITGET_MIX_GRAN);
      if (endpoint === "klines") {
        if (!candle.interval) throw new Unsupported("bitget_futures_interval");
        return { path: "/api/v3/market/candles", query: { category, symbol: p.symbol, interval: candle.interval, type: "market", limit: candle.limit } };
      }
      if (endpoint === "depth") return { path: "/api/v3/market/orderbook", query: { category, symbol: p.symbol, limit: String(Math.min(p.limit, 100)) } };
      if (endpoint === "trades") return { path: "/api/v3/market/fills", query: { category, symbol: p.symbol, limit: String(Math.min(p.limit, 100)) } };
      return { path: "/api/v3/market/tickers", query: { category, symbol: p.symbol } };
    },
    parse: parseBitget,
  },
};

// ------------------------------------------------------ runtime / telemetry

interface ProviderState { lastSuccessAt?: number; lastStatus?: number | null; lastErrorClass?: string | null; lastLatencyMs?: number; lastHost?: string }
// Per-isolate memory: resets when the isolate is recycled. Diagnostics say so.
const state: Record<ProviderId, ProviderState> = { binance: {}, bybit: {}, okx: {}, binance_usdm: {}, bitget: {}, bitget_mix: {} };

function record(a: Attempt) {
  const s = state[a.provider];
  s.lastStatus = a.status; s.lastLatencyMs = a.latencyMs; s.lastHost = a.host; s.lastErrorClass = a.errorClass;
  if (a.ok) s.lastSuccessAt = Date.now();
}

export function providerOrder(_env: MarketEnv, preferred?: string | null): ProviderId[] {
  if (["bitget","bitget_mix","binance","binance_usdm","okx","bybit"].includes(String(preferred))) return [preferred as ProviderId];
  return ["bybit"];
}

interface RawResult { status: number | null; text: string; latencyMs: number; errorClass: string | null; headers?: Headers }

async function fetchHost(host: string, req: UpstreamRequest, fetchImpl: typeof fetch = fetch): Promise<RawResult> {
  const url = host + req.path + "?" + new URLSearchParams(req.query).toString();
  const t0 = Date.now();
  try {
    // Public exchange APIs are server-to-server endpoints; omit browser Origin/Referer
    // headers so upstream anti-bot/WAF rules do not misclassify Worker egress.
    const headers: Record<string, string> = { accept: "application/json", "user-agent": UA };
    const res = await fetchImpl(url, {
      headers,
      signal: AbortSignal.timeout(REQUEST_TIMEOUT_MS),
      // Cache successes briefly; never cache upstream errors.
      cf: { cacheEverything: true, cacheTtlByStatus: { "200-299": 2, "400-599": 0 } },
    } as RequestInit);
    const text = await res.text();
    return { status: res.status, text, latencyMs: Date.now() - t0, errorClass: res.ok ? null : classifyStatus(res.status), headers: res.headers };
  } catch (e) {
    const name = e instanceof Error ? e.name : "";
    return { status: null, text: "", latencyMs: Date.now() - t0, errorClass: name === "TimeoutError" || name === "AbortError" ? "timeout" : "network_error" };
  }
}

const snippet = (t: string) => t.replace(/\s+/g, " ").slice(0, 160);

export interface MarketResult { data: unknown; provider: ProviderId; attempts: Attempt[]; failover: boolean }
export class AllProvidersFailed extends Error {
  attempts: Attempt[];
  constructor(attempts: Attempt[]) { super("all_providers_failed"); this.attempts = attempts; }
}

export { isFxPerp };

export async function getMarketData(endpoint: Endpoint, pIn: Params, orderIn: ProviderId[], fetchImpl: typeof fetch = fetch): Promise<MarketResult> {
  const attempts: Attempt[] = [];
  // Forex and commodity perpetuals are priced from Bitget USDT futures; other providers would 404 or quote a different product.
  const tradfi = bitgetOnly(pIn.symbol, pIn.market);
  const p: Params = tradfi ? { ...pIn, market: "futures", category: "USDT-FUTURES", productType: "USDT-FUTURES" } : pIn;
  const order: ProviderId[] = tradfi ? ["bitget_mix"] : orderIn.length ? orderIn : ["bybit"];
  for (const id of order) {
    const spec = PROVIDERS[id];
    let req: UpstreamRequest;
    try {
      req = spec.request(endpoint, p);
    } catch (e) {
      attempts.push({ provider: id, host: "-", status: null, ok: false, errorClass: "unsupported_by_provider", latencyMs: 0, detail: e instanceof Error ? e.message : undefined });
      continue; // not compatible -> skip, never substitute data
    }
    for (const host of spec.hosts) {
      const transport = host.includes("bitget.com") ? ((input: RequestInfo | URL, init?: RequestInit) => bitgetAwareFetch(input, init, fetchImpl)) : fetchImpl;
      const raw = await fetchHost(host, req, transport);
      const base = { provider: id, host: raw.headers?.get("x-eti-upstream-host") || host.replace("https://", ""), status: raw.status, latencyMs: raw.latencyMs };
      if (raw.errorClass) {
        const a: Attempt = { ...base, ok: false, errorClass: raw.errorClass, detail: [snippet(raw.text), raw.headers?.get("x-eti-fallback-attempts") ? "fallback attempts: " + raw.headers.get("x-eti-fallback-attempts") : ""].filter(Boolean).join(" | ") || undefined };
        attempts.push(a); record(a);
        if (raw.status === 400 || raw.status === 404) break; // same request will fail on mirrors
        continue;
      }
      try {
        const data = spec.parse(endpoint, JSON.parse(raw.text), p);
        const a: Attempt = { ...base, ok: true, errorClass: null };
        attempts.push(a); record(a);
        return { data, provider: id, attempts, failover: id !== order[0] };
      } catch (e) {
        const a: Attempt = { ...base, ok: false, errorClass: e instanceof InvalidPayload ? "invalid_payload" : "invalid_json", detail: e instanceof Error ? e.message : undefined };
        attempts.push(a); record(a);
      }
    }
  }
  throw new AllProvidersFailed(attempts);
}

// -------------------------------------------------------------- HTTP layer

const baseHeaders = {
  "content-type": "application/json; charset=utf-8",
  "cache-control": "no-store",
  "access-control-allow-origin": "*",
  "access-control-expose-headers": "x-eti-provider,x-eti-failover,x-eti-attempts,x-eti-upstream-host",
};
const jsonResp = (data: unknown, status = 200, extra: Record<string, string> = {}) =>
  new Response(JSON.stringify(data), { status, headers: { ...baseHeaders, ...extra } });

const summary = (attempts: Attempt[]) => attempts.map((a) => a.provider + ":" + (a.ok ? "ok" : a.errorClass) + (a.detail ? ":" + a.detail.slice(0, 240) : "")).join(",");

let diagCache: { key: string; at: number; body: unknown } | null = null;

async function runDiagnostics(env: MarketEnv, symbol: string, interval: string, fetchImpl: typeof fetch = fetch): Promise<unknown> {
  const cacheKey = String(symbol).trim().toUpperCase() + ":" + interval;
  if (diagCache?.key === cacheKey && Date.now() - diagCache.at < 10_000) return diagCache.body;
  const order: ProviderId[] = ["bybit", "binance", "okx", "bitget", "bitget_mix"];
  const intervalSec = INTERVAL_SECONDS[interval] || 60;
  // The caller passes the already-configured market fetcher so diagnostics use the same service binding as live analysis.
  const providers = await Promise.all((["binance", "binance_usdm", "bybit", "okx", "bitget", "bitget_mix"] as ProviderId[]).map(async (id) => {
    const params: Params = id === "bybit" ? { symbol, interval, limit: 5, market: "spot", category: "spot" }
      : id === "bitget_mix" || id === "binance_usdm" ? { symbol, interval, limit: 5, market: "futures", category: id === "bitget_mix" ? "USDT-FUTURES" : "linear" }
      : id === "okx" ? { symbol, interval, limit: 5, market: "spot", category: "spot" }
      : id === "binance" ? { symbol, interval, limit: 5, market: "spot", category: "spot" }
      : { symbol, interval, limit: 5, market: "spot", category: "SPOT" };
    const spec = PROVIDERS[id];
    let req: UpstreamRequest;
    try { req = spec.request("klines", params); } catch (e) {
      return { provider: id, connectionStatus: "unsupported_for_request", hosts: [], detail: e instanceof Error ? e.message : "unsupported" };
    }
    const hosts = await Promise.all(spec.hosts.map(async (host) => {
      const transport = host.includes("bitget.com") ? ((input: RequestInfo | URL, init?: RequestInit) => bitgetAwareFetch(input, init, fetchImpl)) : fetchImpl;
      const raw = await fetchHost(host, req, transport);
      let candles = 0, lastOpen: number | null = null, errorClass = raw.errorClass;
      if (!errorClass) {
        try {
          const rows = spec.parse("klines", JSON.parse(raw.text), params) as Kline[];
          candles = rows.length; lastOpen = rows[rows.length - 1][0];
        } catch (e) { errorClass = e instanceof InvalidPayload ? "invalid_payload" : "invalid_json"; }
      }
      const ageSeconds = lastOpen ? Math.round((Date.now() - lastOpen) / 1000) : null;
      const a: Attempt = { provider: id, host: host.replace("https://", ""), status: raw.status, ok: !errorClass, errorClass, latencyMs: raw.latencyMs };
      record(a);
      return {
        host: raw.headers?.get("x-eti-upstream-host") || a.host, upstreamStatus: raw.status, ok: a.ok, errorClass, latencyMs: raw.latencyMs,
        marketGateway: raw.headers?.get("x-eti-market-gateway") ?? null,
        fallbackAttempts: raw.headers?.get("x-eti-fallback-attempts") ?? null,
        bodySnippet: errorClass ? snippet(raw.text) || null : null,
        cfRay: raw.headers?.get("cf-ray") ?? null, server: raw.headers?.get("server") ?? null,
        candles, lastCandleOpen: lastOpen ? new Date(lastOpen).toISOString() : null, dataAgeSeconds: ageSeconds,
        freshness: ageSeconds === null ? null : ageSeconds <= intervalSec * 2 ? "fresh" : "stale",
      };
    }));
    const okHosts = hosts.filter((h) => h.ok);
    const s = state[id];
    return {
      provider: id,
      connectionStatus: okHosts.length === hosts.length ? "connected" : okHosts.length ? "degraded" : hosts.every((h) => h.upstreamStatus === 403 || h.upstreamStatus === 451) ? "blocked" : "unreachable",
      hosts,
      lastSuccessAt: s.lastSuccessAt ? new Date(s.lastSuccessAt).toISOString() : null,
    };
  }));
  const firstOk = order.find((id) => providers.find((p) => p.provider === id)?.connectionStatus !== "blocked" && providers.find((p) => p.provider === id)?.hosts.some((h: any) => h.ok));
  const body = {
    generatedAt: new Date().toISOString(), symbol, interval, configuredOrder: order,
    failover: { primary: order[0], selected: firstOk ?? null, active: !!firstOk && firstOk !== order[0], allProvidersDown: !firstOk },
    providers,
    notes: [
      "lastSuccessAt is kept in Worker isolate memory and may reset when the isolate is recycled.",
      "Alpaca and Liquid are not used for market data: Alpaca crypto is USD-quoted (not USDT) and Liquid has no verified base URL.",
      "No credentials are sent or reported by this endpoint.",
      "Bitget REST uses the same-origin Worker proxy with CAPI and documented V2 recovery; public WebSocket streams remain browser-native.",
    ],
  };
  diagCache = { key: cacheKey, at: Date.now(), body };
  return body;
}

export interface SymbolRow {
  s: string; b: string; q: string; m: MarketKind; c: string;
  /** Listing venue */ v?: Venue;
  /** Bitget futures product type */ pt?: BitgetProductType;
  /** Bybit spot margin eligibility */ marginTrading?: string;
  /** Bitget cross/isolated margin eligibility and max leverage */ marginCrossed?: boolean; marginIsolated?: boolean;
  maxCrossedLeverage?: number; maxIsolatedLeverage?: number;
  marginBaseBorrowable?: boolean; marginQuoteBorrowable?: boolean; marginCrossBorrowable?: boolean;
  /** Bitget derivative contract type */ contractType?: "perpetual" | "delivery";
}
interface SymbolCacheEntry { at: number; rows: SymbolRow[]; host: string; /** Bitget categories that failed on the refresh that produced this entry; such an entry is never served as a fresh cache hit. */ failed?: string[] }
const symbolCache: Partial<Record<MarketKind, SymbolCacheEntry>> = {};
/** The Binance pair list is re-read at most every 10 minutes per isolate; Bitget spot and futures lists use their own 60-second cache. */
export const SYMBOL_TTL_MS = 10 * 60 * 1000;
export const BITGET_SYMBOL_TTL_MS = 60 * 1000;
const SYMBOL_SOURCES: Record<MarketKind, { hosts: string[]; path: string }> = {
  spot: { hosts: PROVIDERS.binance.hosts, path: "/api/v3/exchangeInfo?showPermissionSets=false&symbolStatus=TRADING" },
  futures: { hosts: PROVIDERS.binance_usdm.hosts, path: "/fapi/v1/exchangeInfo" },
};
const CATEGORY: Record<string, string> = { COIN: "crypto", EQUITY: "stocks", STOCK: "stocks", COMMODITY: "commodities", INDEX: "indices", ETF: "etf", FX: "fx", CURRENCY: "fx" };
const categoryOf = (x: any) => { const u = String(x?.underlyingType || "COIN").toUpperCase(); return CATEGORY[u] ?? u.toLowerCase().replace(/[^a-z0-9]+/g, "_"); };
/** Gold, silver, platinum, palladium, copper and gold-backed tokens get their own "metals" category (overrides Binance's COMMODITY/COIN underlyingType), decided by the ETI classifier so chart, dropdown and risk review agree. */
const METAL_BASES = new Set(["XAU", "XAG", "XPT", "XPD", "XCU", "COPPER", "GOLD", "SILVER", "PLATINUM", "PALLADIUM", "PAXG", "XAUT"]);
export function isMetalPair(base: string, quote: string): boolean {
  if (!METAL_BASES.has(base)) return false;
  const i = classify(base + quote);
  return i.asset_class === "metal" || i.tier === "gold_token";
}
type SymbolAttempt = { host: string; status: number | null; errorClass: string | null };
/** Every pair Binance currently lists as TRADING for one market: spot pairs, or USDⓈ-M perpetual contracts. Hosts are tried in order; a stale list is served if all fail; nothing is invented. */
export async function listBinanceSymbols(market: MarketKind = "spot", fetchImpl: typeof fetch = fetch, now: () => number = Date.now): Promise<{ rows: SymbolRow[]; host: string; cached: boolean; stale: boolean; fetchedAt: number; attempts: SymbolAttempt[] }> {
  const hit = symbolCache[market];
  if (hit && now() - hit.at < SYMBOL_TTL_MS) return { rows: hit.rows, host: hit.host, cached: true, stale: false, fetchedAt: hit.at, attempts: [] };
  const attempts: SymbolAttempt[] = [], src = SYMBOL_SOURCES[market];
  for (const host of src.hosts) {
    try {
      const res = await fetchImpl(host + src.path, { headers: { accept: "application/json", "user-agent": UA }, signal: AbortSignal.timeout(15000), cf: { cacheEverything: true, cacheTtl: 540 } } as RequestInit);
      if (!res.ok) { attempts.push({ host, status: res.status, errorClass: classifyStatus(res.status) }); continue; }
      const j: any = await res.json(), list = Array.isArray(j?.symbols) ? j.symbols : null;
      if (!list) { attempts.push({ host, status: res.status, errorClass: "invalid_payload" }); continue; }
      const rows: SymbolRow[] = list.filter((x: any) => x && x.status === "TRADING" && /^[A-Z0-9]{5,20}$/.test(String(x.symbol)) && (market === "futures" ? /PERPETUAL/.test(String(x.contractType || "")) : x.isSpotTradingAllowed !== false))
        .map((x: any) => ({ s: String(x.symbol), b: String(x.baseAsset), q: String(x.quoteAsset), m: market, c: isMetalPair(String(x.baseAsset), String(x.quoteAsset)) ? "metals" : market === "futures" ? categoryOf(x) : "crypto" }))
        .sort((a: SymbolRow, b: SymbolRow) => a.s < b.s ? -1 : a.s > b.s ? 1 : 0);
      if (rows.length === 0) { attempts.push({ host, status: res.status, errorClass: "empty_symbols" }); continue; }
      symbolCache[market] = { at: now(), rows, host }; return { rows, host, cached: false, stale: false, fetchedAt: now(), attempts };
    } catch (e) { attempts.push({ host, status: null, errorClass: e instanceof Error && (e.name === "TimeoutError" || e.name === "AbortError") ? "timeout" : "network_error" }); }
  }
  if (hit) return { rows: hit.rows, host: hit.host, cached: true, stale: true, fetchedAt: hit.at, attempts }; // an old list beats no list, and is labelled as old
  throw new AllProvidersFailed(attempts.map((a) => ({ provider: (market === "futures" ? "binance_usdm" : "binance") as ProviderId, host: a.host, status: a.status, ok: false, errorClass: a.errorClass, latencyMs: 0 })));
}
// ------------------------------------------------------------ Bitget pair list
const bitgetCache: Partial<Record<MarketKind, SymbolCacheEntry>> = {};
let bitgetMarginCache: SymbolCacheEntry | null = null;
const BITGET_BASE = "https://api.bitget.com";
const BITGET_V2_HOSTS = ["https://capi.bitget.com", "https://api.bitget.com"];
const BITGET_OK_STATUS = new Set(["online", "normal", "listed", "limit_open", "restrictedapi"]);
const BITGET_V2_SPOT_GRAN: Record<string, string> = {
  "1m": "1min", "3m": "3min", "5m": "5min", "15m": "15min", "30m": "30min",
  "1H": "1h", "4H": "4h", "6H": "6Hutc", "12H": "12Hutc", "1D": "1Dutc",
};
const BITGET_V2_MIX_GRAN: Record<string, string> = {
  "1m": "1m", "3m": "3m", "5m": "5m", "15m": "15m", "30m": "30m",
  "1H": "1H", "4H": "4H", "6H": "6H", "12H": "12H", "1D": "1Dutc",
};
function bitgetV2FallbackUrl(source: string): string | null {
  const u = new URL(source), category = u.searchParams.get("category") || "SPOT";
  const symbol = u.searchParams.get("symbol") || "";
  const limit = u.searchParams.get("limit") || "100";
  const q = new URLSearchParams();
  if (symbol) q.set("symbol", symbol);
  if (u.pathname === "/api/v3/market/instruments") {
    if (category === "SPOT") return "/api/v2/spot/public/symbols";
    if (category === "MARGIN") return "/api/v2/margin/currencies";
    if (BITGET_PRODUCT_TYPES.includes(category as BitgetProductType)) return "/api/v2/mix/market/contracts?productType=" + encodeURIComponent(category);
    return null;
  }
  q.set("limit", limit);
  const futures = BITGET_PRODUCT_TYPES.includes(category as BitgetProductType);
  if (u.pathname === "/api/v3/market/candles") {
    const v3Interval = u.searchParams.get("interval") || "";
    const granularity = (futures ? BITGET_V2_MIX_GRAN : BITGET_V2_SPOT_GRAN)[v3Interval];
    if (!granularity || !symbol) return null;
    q.set("granularity", granularity);
    if (futures) {
      q.set("productType", category);
      q.set("limit", String(Math.min(Number(limit) || 100, 200)));
      const liveGranularity = ["1m", "3m", "5m"].includes(granularity);
      return (liveGranularity ? "/api/v2/mix/market/candles?" : "/api/v2/mix/market/history-candles?") + q.toString();
    }
    q.set("limit", String(Math.min(Number(limit) || 100, 1000)));
    return "/api/v2/spot/market/candles?" + q.toString();
  }
  if (u.pathname === "/api/v3/market/orderbook") {
    if (!symbol) return null;
    if (futures) { q.set("productType", category); return "/api/v2/mix/market/merge-depth?" + q.toString(); }
    q.set("type", "step0");
    return "/api/v2/spot/market/orderbook?" + q.toString();
  }
  if (u.pathname === "/api/v3/market/fills") {
    if (!symbol) return null;
    if (futures) { q.set("productType", category); return "/api/v2/mix/market/fills?" + q.toString(); }
    return "/api/v2/spot/market/fills?" + q.toString();
  }
  if (u.pathname === "/api/v3/market/tickers") {
    q.delete("limit");
    if (futures) { q.set("productType", category); return "/api/v2/mix/market/ticker?" + q.toString(); }
    return "/api/v2/spot/market/tickers?" + q.toString();
  }
  return null;
}
export async function bitgetAwareFetch(input: RequestInfo | URL, init?: RequestInit, fetchImpl: typeof fetch = fetch): Promise<Response> {
  const source = typeof input === "string" ? input : input instanceof URL ? input.toString() : input.url;
  const supplied = fromPhoneFeed(source);
  if (supplied) return supplied;
  // Browser requests are routed through this Worker, so an upstream network error
  // must trigger the same mirror/V2 recovery as an explicit 403. Previously only
  // HTTP 403 activated recovery; DNS/TLS/egress failures escaped immediately.
  let primary: Response | null = null;
  let primaryError: unknown = null;
  try { primary = await fetchImpl(input, init); } catch (e) { primaryError = e; }
  if (!source.startsWith(BITGET_BASE + "/api/v3/")) {
    if (primary) return primary;
    throw primaryError instanceof Error ? primaryError : new Error("upstream_fetch_failed");
  }
  if (primary && ![400, 403, 404, 429].includes(primary.status) && primary.status < 500) return primary;
  const u = new URL(source), fallbackPath = bitgetV2FallbackUrl(source);
  const attempts: string[] = [];
  let last: Response | null = null;
  if (primary) attempts.push(BITGET_BASE + u.pathname + u.search + ":" + primary.status);
  else attempts.push(BITGET_BASE + u.pathname + u.search + ":" + (primaryError instanceof Error ? primaryError.name : "network_error"));
  for (const host of BITGET_V2_HOSTS) {
    const sameOrigin = new URL(host).origin === u.origin;
    const paths = [...(!sameOrigin ? [u.pathname + u.search] : []), ...(fallbackPath ? [fallbackPath] : [])];
    for (const path of paths) {
      try {
        const response = await fetchImpl(host + path, init);
        attempts.push(host + path + ":" + response.status);
        if (response.ok) {
          const body: any = await response.clone().json().catch(() => null);
          if (!body || body.code !== "00000") { last = response; continue; }
          const headers = new Headers(response.headers);
          headers.set("x-eti-upstream-host", new URL(host).host);
          headers.set("x-eti-api-version", path === fallbackPath ? "v2-fallback" : "v3-mirror");
          headers.set("x-eti-fallback-attempts", attempts.join(" | "));
          return new Response(response.body, { status: response.status, statusText: response.statusText, headers });
        }
        last = response;
      } catch (e) {
        attempts.push(host + path + ":" + (e instanceof Error ? e.name : "network_error"));
      }
    }
  }
  const failed = last && last.status !== 403 ? last : primary;
  if (failed) {
    const headers = new Headers(failed.headers);
    headers.set("x-eti-fallback-attempts", attempts.join(" | "));
    return new Response(failed.body, { status: failed.status, statusText: failed.statusText, headers });
  }
  return new Response(JSON.stringify({ code: "eti_upstream_unavailable", message: "Bitget public market-data upstreams were unreachable", attempts }), {
    status: 502, headers: { "content-type": "application/json; charset=utf-8", "x-eti-fallback-attempts": attempts.join(" | ") },
  });
}
const RELAY_TIMEOUT_MS = 8_000;
/** Route Bitget requests through the private smart-placed Worker when the binding is configured. */
export function createMarketFetcher(env: MarketEnv, fetchImpl: typeof fetch = fetch): typeof fetch {
  return (input, init) => {
    const source = typeof input === "string" ? input : input instanceof URL ? input.toString() : input.url;
    let url: URL;
    try { url = new URL(source); } catch { return fetchImpl(input, init); }
    if (!["api.bitget.com", "capi.bitget.com"].includes(url.hostname)) return fetchImpl(input, init);

    const base = new Headers(init?.headers ?? (input instanceof Request ? input.headers : undefined));
    base.set("x-eti-market-upstream", url.hostname === "capi.bitget.com" ? "capi" : "api");
    base.delete("x-eti-market-gateway-auth");
    const withAuth = (token: string | undefined) => {
      const headers = new Headers(base);
      if (token) headers.set("x-eti-market-gateway-auth", token);
      return headers;
    };
    const proxyPath = "/proxy" + url.pathname + url.search;
    const binding = env.MARKET_DATA_GATEWAY;
    // The private service binding authenticates with the execution token. That token never leaves Cloudflare.
    const viaBinding = () => binding!.fetch(new Request(new URL(proxyPath, "https://market-gateway.internal"), { ...init, headers: withAuth(env.ETI_EXECUTION_TOKEN) }));

    // Prefer a non-Cloudflare relay when configured: Bitget's edge blocks Cloudflare Worker egress.
    if (env.ETI_MARKET_GATEWAY_URL) {
      // The external relay only ever receives its own token.
      const viaRelay = async () => {
        // A shorter relay deadline leaves the caller's time budget for the fallback.
        const signal = binding && init?.signal ? AbortSignal.any([init.signal, AbortSignal.timeout(RELAY_TIMEOUT_MS)]) : init?.signal;
        return fetchImpl(new Request(new URL(proxyPath, env.ETI_MARKET_GATEWAY_URL), { ...init, signal, headers: withAuth(env.ETI_MARKET_GATEWAY_TOKEN) }));
      };
      if (!binding) return viaRelay();
      return viaRelay().then(
        (response) => ([401, 403, 404, 429].includes(response.status) || response.status >= 500 ? viaBinding() : response),
        (error) => { if (init?.signal?.aborted) throw error; return viaBinding(); },
      );
    }
    if (binding) return viaBinding();
    return fetchImpl(input, init);
  };
}

/** Where the private Bitget gateway sends from; null when there is no gateway or it cannot say. */
export async function gatewayEgress(env: MarketEnv, fetchImpl: typeof fetch = fetch): Promise<unknown> {
  const relay = env.ETI_MARKET_GATEWAY_URL, binding = env.MARKET_DATA_GATEWAY;
  if (!relay && !(binding && env.ETI_EXECUTION_TOKEN)) return null;
  try {
    const token = (relay ? env.ETI_MARKET_GATEWAY_TOKEN : env.ETI_EXECUTION_TOKEN) ?? "";
    const request = new Request(new URL("/egress", relay || "https://market-gateway.internal"), {
      headers: { "x-eti-market-gateway-auth": token }, signal: AbortSignal.timeout(6_000),
    });
    const res = relay ? await fetchImpl(request) : await binding!.fetch(request);
    if (!res.ok) return null;
    const { colo, country } = (await res.json()) as { colo: string | null; country: string | null };
    return { via: relay ? "external-relay" : "cloudflare", colo, country, permitted: country ? !PROHIBITED_COUNTRIES.has(country) : null };
  } catch { return null; }
}

/** Category for a Bitget pair, decided by the ETI classifier so the chart, the dropdown and the risk review agree. Catalog-confirmed matches only: an unrecognised ticker stays "crypto" rather than being guessed into a stock. */
export function bitgetCategory(base: string, quote: string): string {
  if (isMetalPair(base, quote)) return "metals";
  const asCrypto = classify(base + "USDT");
  if (asCrypto.asset_class === "crypto" && asCrypto.classification_confidence === "catalog") return "crypto";
  const kinds: Record<string, string> = { stock: "stocks", commodity: "commodities", index: "indices", forex: "fx" };
  const direct = classify(base);
  if (kinds[direct.asset_class] && direct.classification_confidence === "catalog") return kinds[direct.asset_class];
  // Tokenised equities are listed as TICKER + "ON" (Ondo) or TICKER + "X" (xStocks).
  for (const suf of ["ON", "X"]) {
    if (base.length > suf.length + 1 && base.endsWith(suf)) {
      const t = classify(base.slice(0, -suf.length));
      if (t.asset_class === "stock" && t.classification_confidence === "catalog") return "stocks";
    }
  }
  return "crypto";
}
async function bitgetGet(path: string, fetchImpl: typeof fetch, fresh = false): Promise<{ list: any[] | null; status: number | null; errorClass: string | null; host: string }> {
  try {
    const res = await bitgetAwareFetch(BITGET_BASE + path, { headers: { accept: "application/json", "user-agent": UA }, signal: AbortSignal.timeout(15000), cf: fresh ? { cacheTtl: 0 } : { cacheEverything: true, cacheTtl: 45 } } as RequestInit, fetchImpl);
    const trace = res.headers.get("x-eti-fallback-attempts");
    const host = res.headers.get("x-eti-upstream-host") || (trace ? "api.bitget.com; fallback attempts: " + trace : "api.bitget.com");
    if (!res.ok) return { list: null, status: res.status, errorClass: classifyStatus(res.status), host };
    const j: any = await res.json();
    if (!j || j.code !== "00000" || !Array.isArray(j.data)) return { list: null, status: res.status, errorClass: "invalid_payload", host };
    const list = j.data.map((item: any) => {
      const rawStatus = String(item?.status ?? item?.symbolStatus ?? "");
      const status = rawStatus === "1" || rawStatus.toLowerCase() === "normal" ? "online" : rawStatus === "2" ? "maintenance" : rawStatus;
      return { ...item, status, type: item?.type ?? item?.symbolType };
    });
    return { list, status: res.status, errorClass: null, host };
  } catch (e) { return { list: null, status: null, errorClass: e instanceof Error && (e.name === "TimeoutError" || e.name === "AbortError") ? "timeout" : "network_error", host: "api.bitget.com" }; }
}
/** Bitget category a listed row belongs to: its futures product type, or SPOT. */
export const bitgetRowCategory = (r: SymbolRow): string => r.pt ?? "SPOT";
/**
 * Every pair Bitget lists as tradable: spot, or perpetual futures from all three product types (USDT-, USDC- and coin-margined).
 * Uses an independent 60-second cache and the same stale-list safety policy.
 * Each category is fetched on its own. If one fails while others succeed, the failed category's previously known pairs are carried
 * forward (never dropped) and the category is named in `failed`, so a single timeout cannot make a whole product type disappear.
 * An entry produced by a partial refresh is never served as a fresh cache hit, so the next call retries immediately.
 * `fresh: true` skips the in-memory cache and Cloudflare's edge cache (used by the every-minute sync).
 */
export async function listBitgetSymbols(market: MarketKind = "spot", fetchImpl: typeof fetch = fetch, now: () => number = Date.now, opts: { fresh?: boolean } = {}): Promise<{ rows: SymbolRow[]; host: string; cached: boolean; stale: boolean; fetchedAt: number; attempts: SymbolAttempt[]; failed: string[] }> {
  const hit = bitgetCache[market];
  if (!opts.fresh && hit && !hit.failed?.length && now() - hit.at < BITGET_SYMBOL_TTL_MS) return { rows: hit.rows, host: hit.host, cached: true, stale: false, fetchedAt: hit.at, attempts: [], failed: [] };
  const attempts: SymbolAttempt[] = [], rows: SymbolRow[] = [], failed: string[] = [];
  const add = (x: any, pt?: BitgetProductType) => {
    const sym = String(x?.symbol ?? ""), b = String(x?.baseCoin ?? "").toUpperCase(), q = String(x?.quoteCoin ?? "").toUpperCase();
    if (!/^[A-Z0-9]{5,20}$/.test(sym) || !b || !q) return;
    rows.push({ s: sym, b, q, m: market, c: bitgetCategory(b, q), v: "bitget", ...(pt ? { pt } : {}) });
  };
  const categories = market === "spot" ? ["SPOT"] : BITGET_PRODUCT_TYPES;
  const parts = await Promise.all(categories.map(async (category) => ({ category, r: await bitgetGet("/api/v3/market/instruments?category=" + category, fetchImpl, opts.fresh) })));
  for (const { category, r } of parts) {
    if (r.list) r.list.filter((x) => x && BITGET_OK_STATUS.has(String(x.status ?? "").toLowerCase()) && (category === "SPOT" || !x.type || ["perpetual", "delivery"].includes(String(x.type).toLowerCase()))).forEach((x) => {
      const before = rows.length;
      add(x, category === "SPOT" ? undefined : category as BitgetProductType);
      if (category !== "SPOT" && rows.length > before) rows[rows.length - 1].contractType = String(x.type ?? "perpetual").toLowerCase() === "delivery" ? "delivery" : "perpetual";
    });
    else { failed.push(category); attempts.push({ host: r.host + " (" + category + ")", status: r.status, errorClass: r.errorClass }); }
  }
  if (failed.length && hit) rows.push(...hit.rows.filter((x) => failed.includes(bitgetRowCategory(x)))); // carry forward, never drop
  rows.sort((a, b) => (a.s < b.s ? -1 : a.s > b.s ? 1 : (a.pt ?? "") < (b.pt ?? "") ? -1 : 1));
  const actualHost = parts.find(part => part.r.list)?.r.host || BITGET_BASE;
  if (rows.length) { bitgetCache[market] = { at: now(), rows, host: actualHost, ...(failed.length ? { failed } : {}) }; return { rows, host: actualHost, cached: false, stale: failed.length > 0, fetchedAt: now(), attempts, failed }; }
  if (!attempts.length) attempts.push({ host: BITGET_BASE, status: 200, errorClass: "empty_symbols" });
  if (hit) return { rows: hit.rows, host: hit.host, cached: true, stale: true, fetchedAt: hit.at, attempts, failed: failed.length ? failed : categories };
  throw new AllProvidersFailed(attempts.map((a) => ({ provider: (market === "futures" ? "bitget_mix" : "bitget") as ProviderId, host: a.host, status: a.status, ok: false, errorClass: a.errorClass, latencyMs: 0 })));
}
export async function listBitgetMarginSymbols(fetchImpl: typeof fetch = fetch, now: () => number = Date.now, opts: { fresh?: boolean } = {}) {
  const hit = bitgetMarginCache;
  if (!opts.fresh && hit && now() - hit.at < BITGET_SYMBOL_TTL_MS) return { rows: hit.rows, host: hit.host, cached: true, stale: false, fetchedAt: hit.at };
  const r = await bitgetGet("/api/v3/market/instruments?category=MARGIN", fetchImpl, opts.fresh);
  if (r.list) {
    const flag = (v: unknown) => v === true || ["true", "yes", "1"].includes(String(v ?? "").toLowerCase());
    const rows = r.list.filter(x => x && String(x.status ?? "").toLowerCase() === "online" && /^[A-Z0-9]{5,20}$/.test(String(x.symbol ?? "")))
      .map(x => ({
        s: String(x.symbol), b: String(x.baseCoin ?? "").toUpperCase(), q: String(x.quoteCoin ?? "").toUpperCase(),
        m: "spot" as MarketKind, c: bitgetCategory(String(x.baseCoin ?? "").toUpperCase(), String(x.quoteCoin ?? "").toUpperCase()),
        v: "bitget" as const,
        marginCrossed: x.isCrossBorrowable === undefined ? Number(x.maxCrossedLeverage) > 0 : flag(x.isCrossBorrowable),
        marginIsolated: x.isIsolatedBaseBorrowable === undefined && x.isIsolatedQuoteBorrowable === undefined
          ? Number(x.maxIsolatedLeverage) > 0 : flag(x.isIsolatedBaseBorrowable) || flag(x.isIsolatedQuoteBorrowable),
        marginBaseBorrowable: flag(x.isIsolatedBaseBorrowable), marginQuoteBorrowable: flag(x.isIsolatedQuoteBorrowable),
        marginCrossBorrowable: x.isCrossBorrowable === undefined ? Number(x.maxCrossedLeverage) > 0 : flag(x.isCrossBorrowable),
        maxCrossedLeverage: Number(x.maxCrossedLeverage) || 0, maxIsolatedLeverage: Number(x.maxIsolatedLeverage) || 0,
      }));
    if (rows.length) { const entry = { at: now(), rows, host: r.host }; bitgetMarginCache = entry; return { rows, host: entry.host, cached: false, stale: false, fetchedAt: entry.at }; }
  }
  if (hit) return { rows: hit.rows, host: hit.host, cached: true, stale: true, fetchedAt: hit.at };
  throw new AllProvidersFailed([{ provider: "bitget", host: BITGET_BASE + "/api/v3/market/instruments?category=MARGIN", status: r.status, ok: false, errorClass: r.errorClass ?? "empty_symbols", latencyMs: 0 }]);
}
export const _resetSymbolCache = () => { delete symbolCache.spot; delete symbolCache.futures; delete bitgetCache.spot; delete bitgetCache.futures; bitgetMarginCache = null; for (const k of Object.keys(bybitSymbolCache)) delete bybitSymbolCache[k]; };

// Bybit V5 instrument discovery. Linear and inverse contracts are cursor-paginated.
const bybitSymbolCache: Record<string, SymbolCacheEntry> = {};
export async function listBybitSymbols(market: MarketKind = "spot", fetchImpl: typeof fetch = fetch, now: () => number = Date.now, category?: "spot" | "linear" | "inverse") {
  const cat = category ?? (market === "futures" ? "linear" : "spot");
  if ((market === "spot") !== (cat === "spot")) throw new Error("market_category_mismatch");
  const hit = bybitSymbolCache[cat];
  if (hit && now() - hit.at < 60_000) return { rows: hit.rows, host: hit.host, cached: true, stale: false, fetchedAt: hit.at, attempts: [] as SymbolAttempt[] };
  const attempts: SymbolAttempt[] = [], rows: SymbolRow[] = [], hosts = PROVIDERS.bybit.hosts;
  let cursor = "", selectedHost = "";
  for (let page = 0; page < (cat === "spot" ? 1 : 20); page++) {
    const qs = new URLSearchParams({ category: cat, limit: "1000", ...(cursor ? { cursor } : {}) });
    let result: any = null, pageHost = "";
    for (const host of hosts) {
      try {
        const res = await fetchImpl(host + "/v5/market/instruments-info?" + qs.toString(), { headers: { accept: "application/json", "user-agent": UA, origin: "https://www.bybit.com", referer: "https://www.bybit.com/" }, signal: AbortSignal.timeout(15000), cf: { cacheEverything: true, cacheTtl: 45 } } as RequestInit);
        if (!res.ok) {
          attempts.push({ host: host.replace("https://", ""), status: res.status, errorClass: classifyStatus(res.status) });
          if (res.status === 400 || res.status === 404) break;
          continue;
        }
        const j: any = await res.json().catch(() => null);
        if (!j || j.retCode !== 0 || !Array.isArray(j.result?.list)) {
          attempts.push({ host: host.replace("https://", ""), status: res.status, errorClass: "invalid_payload" });
          continue;
        }
        result = j.result; pageHost = host; break;
      } catch (e) {
        attempts.push({ host: host.replace("https://", ""), status: null, errorClass: e instanceof Error && (e.name === "TimeoutError" || e.name === "AbortError") ? "timeout" : "network_error" });
      }
    }
    if (!result) break;
    selectedHost = pageHost || selectedHost;
    for (const x of result.list) {
      const sym = String(x?.symbol ?? ""), b = String(x?.baseCoin ?? "").toUpperCase(), q = String(x?.quoteCoin ?? "").toUpperCase();
      if (x?.status !== "Trading" || !/^[A-Z0-9]{5,24}$/.test(sym) || !b || !q) continue;
      if (cat !== "spot" && !/Perpetual/i.test(String(x.contractType ?? ""))) continue;
      rows.push({ s: sym, b, q, m: market, c: isMetalPair(b, q) ? "metals" : cat === "spot" ? bitgetCategory(b, q) : "crypto", ...(cat === "spot" ? { marginTrading: String(x.marginTrading ?? "none").toLowerCase() } : {}) });
    }
    cursor = String(result.nextPageCursor ?? "");
    if (!cursor || cat === "spot") break;
  }
  rows.sort((a, b) => a.s.localeCompare(b.s));
  if (rows.length) {
    const host = selectedHost || hosts[0];
    bybitSymbolCache[cat] = { at: now(), rows, host };
    return { rows, host, cached: false, stale: false, fetchedAt: now(), attempts };
  }
  if (hit) return { rows: hit.rows, host: hit.host, cached: true, stale: true, fetchedAt: hit.at, attempts };
  throw new AllProvidersFailed(attempts.map(a => ({ provider: "bybit", host: a.host, status: a.status, ok: false, errorClass: a.errorClass ?? "empty_symbols", latencyMs: 0 })));
}

/** Stored Bitget pairs for the given categories, or nothing when D1 is unbound or unreadable. Always labelled stale by the caller. */
async function bitgetSnapshot(env: MarketEnv, categories: CatalogueCategory[]): Promise<{ rows: SymbolRow[]; fetchedAt: number | null }> {
  const db = env?.ETI_MARKET_DB as CatalogueDb | undefined;
  if (!db) return { rows: [], fetchedAt: null };
  try { return await snapshotRows(db, categories); } catch { return { rows: [], fetchedAt: null }; }
}
export async function handleMarket(request: Request, env: MarketEnv): Promise<Response> {
  const url = new URL(request.url);
  if (request.method === "OPTIONS") return new Response(null, { status: 204, headers: { ...baseHeaders, "access-control-allow-methods": "GET,OPTIONS" } });
  if (request.method !== "GET") return jsonResp({ error: "method_not_allowed" }, 405);
  const endpoint = url.pathname.slice("/api/market/".length);
  const marketFetch = createMarketFetcher(env, fetch);
  if (endpoint === "region") return jsonResp({
    service: "eti-public-market-data", transport: "unified-cloudflare-worker-rest-gateway", placementHint: "cloudflare:global",
    providers: { binance: PROVIDERS.binance.hosts, binance_usdm: PROVIDERS.binance_usdm.hosts, bybit: PROVIDERS.bybit.hosts, okx: PROVIDERS.okx.hosts, bitget: PROVIDERS.bitget.hosts },
    fixedEgressIp: false, accountResidencyIsNotChanged: true,
    accountRegion: ACCOUNT_REGION, gatewayEgress: await gatewayEgress(env),
    note: "Binance Spot/USD-M, Bybit V5, OKX V5 and Bitget V3 public reads are routed through a private smart-placed service-binding gateway. Bitget REST uses CAPI and documented V2 recovery. Public market data requires no exchange credentials. Each venue is isolated: an outage never silently substitutes another venue. WebSocket streaming is an optional acceleration; REST polling and recovery remain available. Worker placement does not change exchange account-country eligibility."
  });
  if (endpoint === "symbols") {
    const want = url.searchParams.get("market") || "all";
    if (!["spot", "futures", "all", "margin"].includes(want)) return jsonResp({ error: "invalid_market", allowed: ["spot", "futures", "all", "margin"] }, 400);
    const venueQ = url.searchParams.get("venue") || "bybit";
    if (!(["binance", "bybit", "bitget", "okx"] as string[]).includes(venueQ)) return jsonResp({ error: "unsupported_venue", allowed: ["binance", "bybit", "bitget", "okx"] }, 400);
    const categoryQ = url.searchParams.get("category") || "";
    if (want === "margin" && (venueQ === "binance" || venueQ === "okx")) return jsonResp({ error: "unsupported_market", detail: venueQ + " margin eligibility is not exposed by this public catalogue." }, 400);
    const rows: SymbolRow[] = [], sources: Record<string, unknown> = {}, warnings: unknown[] = [];
    if (venueQ === "binance") {
      const jobs = want === "all" ? (["spot", "futures"] as MarketKind[]) : [want === "margin" ? "spot" : want as MarketKind];
      const settled = await Promise.allSettled(jobs.map(m => listBinanceSymbols(m)));
      settled.forEach((r, i) => { const market = jobs[i]; if (r.status === "fulfilled") { const eligible = want === "margin" ? [] : r.value.rows; rows.push(...eligible.map(x => ({ ...x, v: "binance" as const }))); sources[market] = { host: r.value.host.replace("https://", ""), count: eligible.length, fetchedAt: new Date(r.value.fetchedAt).toISOString(), cached: r.value.cached, stale: r.value.stale }; } else warnings.push({ market, venue: "binance", error: "unavailable" }); });
    } else if (venueQ === "okx") {
      const jobs = want === "all" ? [{ type: "SPOT", market: "spot" as MarketKind }, { type: "SWAP", market: "futures" as MarketKind }] : [{ type: want === "futures" ? "SWAP" : "SPOT", market: (want === "futures" ? "futures" : "spot") as MarketKind }];
      const settled = await Promise.allSettled(jobs.map(async job => { const response = await fetch("https://www.okx.com/api/v5/public/instruments?instType=" + job.type, { headers: { accept: "application/json", "user-agent": UA }, signal: AbortSignal.timeout(12000) }); if (!response.ok) throw new Error("okx_http_" + response.status); const payload: any = await response.json(); if (payload.code !== "0" || !Array.isArray(payload.data)) throw new Error("okx_invalid_catalogue"); const mapped: SymbolRow[] = payload.data.filter((x: any) => x.state === "live" && x.baseCcy && x.quoteCcy && (job.type === "SPOT" || String(x.instId).endsWith("-SWAP"))).map((x: any) => ({ s: String(x.instId).replace(/-/g, "").replace(/SWAP$/, ""), b: String(x.baseCcy), q: String(x.quoteCcy), m: job.market, c: "crypto", v: "okx" as Venue })); return { job, mapped }; }));
      settled.forEach((result, index) => { if (result.status === "fulfilled") { rows.push(...result.value.mapped); sources[result.value.job.type] = { host: "www.okx.com", count: result.value.mapped.length, cached: false, stale: false }; } else warnings.push({ market: jobs[index].market, venue: "okx", error: "unavailable" }); });
    } else if (venueQ === "bybit") {
      const jobs = want === "all" ? [{ m: "spot" as MarketKind, c: "spot" as const }, { m: "futures" as MarketKind, c: "linear" as const }, { m: "futures" as MarketKind, c: "inverse" as const }]
        : want === "margin" ? [{ m: "spot" as MarketKind, c: "spot" as const }]
        : [{ m: want as MarketKind, c: (categoryQ || (want === "futures" ? "linear" : "spot")) as "spot" | "linear" | "inverse" }];
      if (jobs.some(j => (j.m === "spot") !== (j.c === "spot"))) return jsonResp({ error: "invalid_category" }, 400);
      const settled = await Promise.allSettled(jobs.map(({ m, c }) => listBybitSymbols(m, marketFetch, Date.now, c)));
      settled.forEach((r, i) => {
        const key = jobs[i].c;
        if (r.status === "fulfilled") { const eligible = want === "margin" ? r.value.rows.filter(x => x.marginTrading && x.marginTrading !== "none") : r.value.rows; rows.push(...eligible.map(x => ({ ...x, v: "bybit" as const }))); sources[key] = { host: r.value.host.replace("https://", ""), count: eligible.length, fetchedAt: new Date(r.value.fetchedAt).toISOString(), cached: r.value.cached, stale: r.value.stale }; }
        else warnings.push({ market: key, venue: "bybit", error: "unavailable" });
      });
    } else if (want === "margin") {
      try {
        const r = await listBitgetMarginSymbols(marketFetch); rows.push(...r.rows);
        sources.MARGIN = { host: r.host, count: r.rows.length, cached: r.cached, stale: r.stale };
      } catch (e) {
        const snap = await bitgetSnapshot(env, ["MARGIN"]);
        if (snap.rows.length) {
          rows.push(...snap.rows);
          sources.MARGIN = { host: "eti-d1-snapshot", count: snap.rows.length, cached: true, stale: true, fetchedAt: snap.fetchedAt ? new Date(snap.fetchedAt).toISOString() : null };
          warnings.push({ market: "margin", venue: "bitget", error: "served_from_snapshot" });
        } else warnings.push({ market: "margin", venue: "bitget", error: e instanceof AllProvidersFailed ? "upstream_unavailable" : "catalogue_processing_error" });
      }
    } else {
      const jobs = want === "all" ? (["spot", "futures"] as MarketKind[]) : [want as MarketKind];
      const settled = await Promise.allSettled(jobs.map(market => listBitgetSymbols(market, marketFetch)));
      for (let i = 0; i < settled.length; i++) {
        const r = settled[i], market = jobs[i], cats = (market === "spot" ? ["SPOT"] : BITGET_PRODUCT_TYPES) as CatalogueCategory[];
        let list: SymbolRow[], meta: Record<string, unknown>;
        if (r.status === "fulfilled") {
          list = r.value.rows;
          meta = { host: r.value.host.replace("https://", ""), fetchedAt: new Date(r.value.fetchedAt).toISOString(), cached: r.value.cached, stale: categoryQ ? r.value.failed.includes(categoryQ) : r.value.stale, ...(categoryQ ? { partial: r.value.failed.includes(categoryQ) ? [categoryQ] : [] } : (r.value.failed.length ? { partial: r.value.failed } : {})) };
          // When the caller scoped the request to one product type, only that type's refresh outcome is relevant:
          // a COIN-M outage must not mark a fresh USDT-M answer partial or stale.
          const relevantFailed = categoryQ ? r.value.failed.filter(c => c === categoryQ) : r.value.failed;
          if (relevantFailed.length) {
            meta.partial = relevantFailed;
            warnings.push({ market, venue: "bitget", error: "partial_refresh", categories: relevantFailed });
            const missing = relevantFailed.filter(c => !list.some(x => bitgetRowCategory(x) === c)) as CatalogueCategory[];
            const snap = missing.length ? await bitgetSnapshot(env, missing) : { rows: [] as SymbolRow[], fetchedAt: null };
            if (snap.rows.length) { list = [...list, ...snap.rows]; warnings.push({ market, venue: "bitget", error: "served_from_snapshot", categories: missing }); }
          }
        } else {
          const snap = await bitgetSnapshot(env, cats);
          if (!snap.rows.length) { warnings.push({ market, venue: "bitget", error: "unavailable" }); continue; }
          list = snap.rows;
          meta = { host: "eti-d1-snapshot", fetchedAt: snap.fetchedAt ? new Date(snap.fetchedAt).toISOString() : null, cached: true, stale: true };
          warnings.push({ market, venue: "bitget", error: "served_from_snapshot" });
        }
        list = [...list].sort((a, b) => (a.s < b.s ? -1 : a.s > b.s ? 1 : (a.pt ?? "") < (b.pt ?? "") ? -1 : 1));
        const filtered = categoryQ && market === "futures" ? list.filter(x => x.pt === categoryQ) : list;
        rows.push(...filtered); sources[market] = { ...meta, count: filtered.length };
      }
    }
    if (!rows.length) return jsonResp({ error: "symbols_unavailable", detail: venueQ + " did not return the requested instrument list.", warnings }, 502);
    const categories = venueQ === "binance" ? (want === "all" ? ["spot", "futures"] : [want]) : venueQ === "okx" ? (want === "all" ? ["spot", "swap"] : [want === "futures" ? "swap" : want]) : venueQ === "bybit" ? (want === "margin" ? ["spot-margin"] : want === "all" ? ["spot", "linear", "inverse"] : [categoryQ || (want === "futures" ? "linear" : "spot")])
      : want === "margin" ? ["MARGIN"] : want === "all" ? ["SPOT", ...BITGET_PRODUCT_TYPES] : want === "spot" ? ["SPOT"] : categoryQ ? [categoryQ] : BITGET_PRODUCT_TYPES;
    return jsonResp({ provider: venueQ, venues: [venueQ], markets: want === "all" ? ["spot", "futures"] : [want], categories,
      refreshEverySeconds: 60, refreshIntervalsSeconds: { [venueQ]: 60 }, count: rows.length, generatedAt: new Date().toISOString(), sources, warnings,
      symbols: rows.map(x => [x.s, x.b, x.q, want === "margin" ? "margin" : x.m, x.c, venueQ, ...(x.pt ? [x.pt] : []), ...(x.marginTrading ? [x.marginTrading] : []),
        ...(x.marginCrossed !== undefined ? [x.marginCrossed, x.marginIsolated, x.maxCrossedLeverage, x.maxIsolatedLeverage, x.marginBaseBorrowable, x.marginQuoteBorrowable, x.marginCrossBorrowable] : []), ...(x.contractType ? [x.contractType] : [])]) }, 200, { "cache-control": "public, max-age=45" });
  }
  const symbol = (url.searchParams.get("symbol") || "XAUUSDT").toUpperCase();
  const interval = url.searchParams.get("interval") || "1m";
  if (!/^[A-Z0-9]{5,20}$/.test(symbol)) return jsonResp({ error: "invalid_symbol" }, 400);
  if (!INTERVALS.includes(interval)) return jsonResp({ error: "invalid_interval" }, 400);
  const marketInput = url.searchParams.get("market") || "spot";
  if (!["spot", "futures", "margin"].includes(marketInput)) return jsonResp({ error: "invalid_market", allowed: ["spot", "futures", "margin"] }, 400);
  const venueParam = url.searchParams.get("venue") || "bybit";
  if (!(["binance", "bybit", "bitget", "okx"] as string[]).includes(venueParam)) return jsonResp({ error: "unsupported_venue", allowed: ["binance", "bybit", "bitget", "okx"] }, 400);
  if (marketInput === "margin" && (venueParam === "binance" || venueParam === "okx")) return jsonResp({ error: "unsupported_market", detail: venueParam + " does not expose a supported margin market through this gateway." }, 400);
  const marketParam: MarketKind = marketInput === "futures" ? "futures" : "spot";
  const categoryParam = url.searchParams.get("category") || (venueParam === "bitget" ? (marketInput === "margin" ? "MARGIN" : marketInput === "futures" ? bitgetProductFor(symbol) : "SPOT") : venueParam === "bybit" ? (marketInput === "futures" ? "linear" : "spot") : marketInput === "futures" ? "swap" : "spot");
  if (venueParam === "bybit" && (!(["spot", "linear", "inverse"] as string[]).includes(categoryParam) || (marketParam === "spot" && categoryParam !== "spot") || (marketParam === "futures" && categoryParam === "spot")))
    return jsonResp({ error: "invalid_category", allowed: marketParam === "spot" ? ["spot"] : ["linear", "inverse"] }, 400);
  if (venueParam === "bitget" && !(["SPOT", "MARGIN", ...BITGET_PRODUCT_TYPES] as string[]).includes(categoryParam))
    return jsonResp({ error: "invalid_category", allowed: ["SPOT", "MARGIN", ...BITGET_PRODUCT_TYPES] }, 400);
  if (venueParam === "bitget" && marketInput === "futures" && !BITGET_PRODUCT_TYPES.includes(categoryParam as BitgetProductType))
    return jsonResp({ error: "invalid_category", allowed: BITGET_PRODUCT_TYPES }, 400);
  if (venueParam === "bitget" && marketInput !== "futures" && !["SPOT", "MARGIN"].includes(categoryParam))
    return jsonResp({ error: "invalid_category", allowed: ["SPOT", "MARGIN"] }, 400);
  const ptParam = url.searchParams.get("pt");
  if (ptParam && !BITGET_PRODUCT_TYPES.includes(ptParam as BitgetProductType)) return jsonResp({ error: "invalid_product_type", allowed: BITGET_PRODUCT_TYPES }, 400);
  if (endpoint === "diag") return jsonResp(await runDiagnostics(env, symbol, interval, marketFetch));
  if (endpoint === "providers") {
    return jsonResp({
      order: providerOrder(env),
      providers: ALL_PROVIDERS.map((id) => ({
        id, hosts: PROVIDERS[id].hosts.map((h) => h.replace("https://", "")), market_data: true, authentication_required: false,
        lastSuccessAt: state[id].lastSuccessAt ? new Date(state[id].lastSuccessAt!).toISOString() : null,
        lastStatus: state[id].lastStatus ?? null, lastErrorClass: state[id].lastErrorClass ?? null,
      })),
    });
  }
  const selectedProvider: ProviderId = venueParam === "bitget" ? (marketParam === "futures" ? "bitget_mix" : "bitget") : venueParam === "binance" ? (marketParam === "futures" ? "binance_usdm" : "binance") : venueParam === "okx" ? "okx" : "bybit";
  if (endpoint === "derivatives") {
    if (marketParam !== "futures") return jsonResp({ error: "unsupported_market", detail: "Derivatives snapshots require a futures or perpetual market." }, 400);
    try {
      if (venueParam === "bybit" || venueParam === "bitget") {
        const provider = selectedProvider;
        const result = await getMarketData("ticker", { symbol, interval, limit: 1, market: marketParam, category: categoryParam as Params["category"] }, providerOrder(env, provider), marketFetch);
        const ticker = result.data as Record<string, unknown>;
        return jsonResp({ provider: result.provider, fundingRate: ticker.fundingRate ?? null, openInterest: ticker.openInterest ?? null, markPrice: ticker.markPrice ?? null, indexPrice: ticker.indexPrice ?? null, nextFundingTime: ticker.nextFundingTime ?? null, timestamp: Date.now() }, 200, { "x-eti-provider": result.provider });
      }
      const readJson = async (url: string) => {
        const response = await marketFetch(url, { headers: { accept: "application/json", "user-agent": UA }, signal: AbortSignal.timeout(12000), cf: { cacheEverything: true, cacheTtl: 2 } } as RequestInit);
        if (!response.ok) throw new Error("upstream_http_" + response.status);
        const payload: any = await response.json();
        return payload;
      };
      if (venueParam === "binance") {
        const [premium, oi] = await Promise.all([
          readJson("https://fapi.binance.com/fapi/v1/premiumIndex?symbol=" + encodeURIComponent(symbol)),
          readJson("https://fapi.binance.com/fapi/v1/openInterest?symbol=" + encodeURIComponent(symbol))
        ]);
        if (!premium || premium.lastFundingRate == null || !oi || oi.openInterest == null) throw new Error("binance_derivatives_payload_invalid");
        return jsonResp({ provider: selectedProvider, fundingRate: num(premium.lastFundingRate), openInterest: num(oi.openInterest), markPrice: num(premium.markPrice), indexPrice: num(premium.indexPrice), nextFundingTime: num(premium.nextFundingTime), timestamp: num(oi.time) || Date.now() }, 200, { "x-eti-provider": selectedProvider });
      }
      const instId = okxSymbol(symbol, marketParam);
      const [funding, oi] = await Promise.all([
        readJson("https://www.okx.com/api/v5/public/funding-rate?instId=" + encodeURIComponent(instId)),
        readJson("https://www.okx.com/api/v5/public/open-interest?instType=SWAP&instId=" + encodeURIComponent(instId))
      ]);
      const f = funding?.code === "0" ? funding.data?.[0] : null, o = oi?.code === "0" ? oi.data?.[0] : null;
      if (!f || !o) throw new Error("okx_derivatives_payload_invalid");
      return jsonResp({ provider: selectedProvider, fundingRate: num(f.fundingRate), nextFundingTime: num(f.nextFundingTime), openInterest: num(o.oi), openInterestCurrency: o.oiCcy ?? null, markPrice: null, indexPrice: null, timestamp: num(o.ts) || Date.now() }, 200, { "x-eti-provider": selectedProvider });
    } catch (e) {
      return jsonResp({ error: "derivatives_data_unavailable", detail: e instanceof Error ? e.message : "upstream_unreachable", provider: selectedProvider }, 502);
    }
  }
  if (!["klines", "depth", "trades", "ticker"].includes(endpoint)) return jsonResp({ error: "not_found" }, 404);

  const defLimit = endpoint === "klines" ? "120" : endpoint === "depth" ? "20" : "50";
  const limitRaw = url.searchParams.get("limit") || defLimit;
  const max = endpoint === "depth" ? 100 : 1000;
  if (!/^\d+$/.test(limitRaw) || Number(limitRaw) < 1 || Number(limitRaw) > max) return jsonResp({ error: "invalid_limit" }, 400);

  const order = providerOrder(env, selectedProvider);
  try {
    const r = await getMarketData(endpoint as Endpoint, { symbol, interval, limit: Number(limitRaw), market: marketParam, category: categoryParam as Params["category"], productType: ptParam ? ptParam as BitgetProductType : undefined }, order, marketFetch);
    const data = endpoint === "klines" && Array.isArray(r.data) ? (r.data as Kline[]).map(k => k.slice(0, 6)) : r.data; // public contract stays 6 columns; taker volume is internal
    const successfulAttempt = r.attempts.find(a => a.ok);
    return jsonResp(data, 200, { "x-eti-provider": r.provider, "x-eti-failover": String(r.failover), "x-eti-attempts": summary(r.attempts), ...(successfulAttempt?.host ? { "x-eti-upstream-host": successfulAttempt.host } : {}) });
  } catch (e) {
    if (e instanceof AllProvidersFailed) {
      const last = [...e.attempts].reverse().find((a) => a.status !== null);
      // Never disguise upstream failures as success: always a 502 with the real classification.
      return jsonResp({
        error: "market_data_unavailable",
        detail: last ? "upstream_http_" + last.status : "upstream_unreachable",
        classification: e.attempts.map((a) => a.errorClass).filter(Boolean)[0] ?? "unknown",
        attempts: e.attempts.map(({ provider, host, status, errorClass, latencyMs, detail }) => ({ provider, host, status, errorClass, latencyMs, detail })),
      }, 502, { "x-eti-attempts": summary(e.attempts) });
    }
    return jsonResp({ error: "internal_error" }, 500);
  }
}
