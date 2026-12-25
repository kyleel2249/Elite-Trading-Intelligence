/** Market and instrument status for the Trade page, read from Bitget's public USDT-M contract and ticker lists. */
import { isCommodityPerp, isFxPerp, normalizePair } from "./instruments.ts";

const BASE = "https://api.bitget.com/api/v2/mix/market/";
const INDEX = /^(SPY|QQQ|DIA|IWM|SP500|SPX|SPX500|NAS100|NDX|US30|US100|US500|GER40|UK100|JP225|HK50)USDT$/;
const cache = new WeakMap<typeof fetch, Map<string, { at: number; value: any[] }>>();

async function list(path: string, ttl: number, fetchImpl: typeof fetch): Promise<any[] | null> {
  let byPath = cache.get(fetchImpl); if (!byPath) { byPath = new Map(); cache.set(fetchImpl, byPath); }
  const hit = byPath.get(path);
  if (hit && Date.now() - hit.at < ttl) return hit.value;
  try {
    const res = await fetchImpl(BASE + path + "?productType=usdt-futures", { signal: AbortSignal.timeout(8000) });
    const json: any = await res.json();
    if (json?.code !== "00000" || !Array.isArray(json.data) || !json.data.length) return null;
    byPath.set(path, { at: Date.now(), value: json.data });
    return json.data;
  } catch { return null; }
}

export const assetClass = (s: string) => (isFxPerp(s) ? "Forex" : isCommodityPerp(s) ? "Commodities" : INDEX.test(s) ? "Indices" : "Crypto and other");
const num = (v: unknown) => (v !== "" && v !== null && v !== undefined && Number.isFinite(Number(v)) ? Number(v) : null);

/** Only "normal" contracts take orders. Other listed states are temporary; "off" and missing symbols are not tradable at all. */
const stateOf = (contract: any) => (contract?.symbolStatus === "normal" ? "tradable" : contract && contract.symbolStatus !== "off" ? "paused" : "unavailable");

/** Symbols the exchange will not take orders for now, or null when its contract list cannot be read. */
export async function blockedSymbols(symbols: string[], fetchImpl: typeof fetch = fetch): Promise<string[] | null> {
  const contracts = await list("contracts", 300_000, fetchImpl);
  if (!contracts) return null;
  const listed = new Map(contracts.map((c) => [c.symbol, c]));
  return symbols.filter((s) => stateOf(listed.get(s)) !== "tradable");
}

export async function marketStatus(url: URL, fetchImpl: typeof fetch = fetch) {
  const wanted = [...new Set(String(url.searchParams.get("symbols") ?? "").split(",").map((s) => normalizePair(s)).filter((s): s is string => !!s))].slice(0, 60);
  const [contracts, tickers] = await Promise.all([list("contracts", 300_000, fetchImpl), list("tickers", 2_000, fetchImpl)]);
  const at = Date.now(), listed = new Map((contracts ?? []).map((c) => [c.symbol, c])), quoted = new Map((tickers ?? []).map((t) => [t.symbol, t]));
  const state = (s: string) => (!contracts ? "unknown" : stateOf(listed.get(s)));
  // The contract list is cached, so it cannot prove the exchange still answers. Without live tickers, ask again.
  const exchange = tickers !== null || (await list("contracts", 0, fetchImpl)) !== null;
  const quotes = wanted.map((symbol) => {
    const t: any = quoted.get(symbol), bid = num(t?.bidPr), ask = num(t?.askPr), ts = num(t?.ts), change = num(t?.change24h);
    return { symbol, state: state(symbol), exchangeStatus: listed.get(symbol)?.symbolStatus ?? (contracts ? "not listed" : "unknown"), last: num(t?.lastPr), bid, ask,
      spreadPct: bid && ask ? ((ask - bid) / ((ask + bid) / 2)) * 100 : null, changePct: change === null ? null : change * 100, ageMs: ts ? Math.max(0, at - ts) : null };
  });
  return { at, exchange, marketData: tickers !== null, quotes,
    instruments: url.searchParams.get("list") === "1" ? (contracts ?? []).map((c) => ({ symbol: c.symbol, class: assetClass(c.symbol), state: state(c.symbol) })) : undefined };
}
