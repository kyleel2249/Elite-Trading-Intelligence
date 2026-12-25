import test from "node:test";
import assert from "node:assert/strict";
import { getMarketData } from "./market.ts";
import { buildCsp } from "./security/headers.ts";
import { parseControl } from "./trade-desk/control.ts";
import { COMMODITY_FUTURES, FOREX_FUTURES, bitgetOnly, normalizePair } from "./trade-desk/instruments.ts";

test("only Gold, GBP/USD and EUR/USD names resolve to trading contracts", () => {
  const cases: Record<string, string> = { XAUUSD: "XAUUSDT", gold: "XAUUSDT", "EUR/USD": "EURUSDUSDT", EURUSD: "EURUSDUSDT", "GBP/USD": "GBPUSDUSDT", GBPUSD: "GBPUSDUSDT" };
  for (const [input, symbol] of Object.entries(cases)) assert.equal(normalizePair(input), symbol, input);
  for (const input of ["", "A", "CL", "brent", "ng", "usd/brl", "btc-usdt", "constructor!".repeat(3)]) assert.equal(normalizePair(input), null, input);
  for (const i of [...FOREX_FUTURES, ...COMMODITY_FUTURES]) assert.equal(normalizePair(i.symbol), i.symbol);
});

test("every forex and commodity future is priced from Bitget futures on a default request", async () => {
  for (const { symbol } of [...FOREX_FUTURES, ...COMMODITY_FUTURES]) {
    const urls: string[] = [];
    const fake = (async (u: RequestInfo | URL) => {
      urls.push(String(u));
      return new Response(JSON.stringify({ code: "00000", data: [{ lastPrice: "2", highPrice24h: "3", lowPrice24h: "1", volume24h: "1", turnover24h: "2", price24hPcnt: "0" }] }));
    }) as typeof fetch;
    const r = await getMarketData("ticker", { symbol, interval: "1m", limit: 1, market: "spot", category: "spot" }, ["bybit"], fake);
    assert.equal(r.provider, "bitget_mix", symbol);
    assert.ok(urls.every((u) => u.includes("bitget.com") && u.includes("USDT-FUTURES")), urls.join());
  }
});

test("Gold and both forex portfolios always use the Bitget USDT-futures data adapter", () => {
  assert.equal(bitgetOnly("XAUUSDT", "futures"), true);
  assert.equal(bitgetOnly("XAUUSDT", "spot"), true);
  assert.equal(bitgetOnly("CLUSDT", "futures"), false);
  assert.equal(bitgetOnly("GBPUSDUSDT", "futures"), true);
  assert.equal(bitgetOnly("EURUSDUSDT", "futures"), true);
});

test("auto-trade keeps both styles and normalises pairs", () => {
  const c = parseControl({ mode: "demo", symbols: ["BTCUSDT", "CL"], styles: ["day_trading"] })!;
  assert.deepEqual(c.symbols, ["XAUUSDT", "GBPUSDUSDT", "EURUSDUSDT"]);
  assert.deepEqual(c.styles, ["scalping", "day_trading"]);
});

test("the terminal may open Bitget's live price stream", () => {
  assert.match(buildCsp("n"), /connect-src[^;]*wss:\/\/ws\.bitget\.com/);
});
