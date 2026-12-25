import test from "node:test";
import assert from "node:assert/strict";
import { createMarketFetcher, getMarketData } from "./market.ts";

test("algorithm market requests use Bitget V2 fallback and retain derivatives fields", async () => {
  const urls: string[] = [];
  const fetcher = (async (input: any) => {
    const u = new URL(typeof input === "string" ? input : input.url);
    urls.push(u.hostname + u.pathname + u.search);
    if (u.hostname === "api.bitget.com" && u.pathname === "/api/v3/market/tickers") return new Response("blocked", { status: 403 });
    if (u.hostname === "capi.bitget.com" && u.pathname === "/api/v2/mix/market/ticker") return new Response(JSON.stringify({ code: "00000", data: [{
      symbol: "BTCUSDT", lastPr: "60000", open: "59000", high24h: "61000", low24h: "58000",
      baseVolume: "10", quoteVolume: "590000", fundingRate: "0.0007", holdingAmount: "12500",
      markPrice: "60010", indexPrice: "59990", bidPr: "59999", askPr: "60001", ts: "1794940561000"
    }] }));
    return new Response("not found", { status: 404 });
  }) as any;
  const r = await getMarketData("ticker", { symbol: "BTCUSDT", interval: "1m", limit: 1, market: "futures", category: "USDT-FUTURES" }, ["bitget_mix"], fetcher);
  assert.equal(r.provider, "bitget_mix");
  assert.equal((r.data as any).fundingRate, 0.0007);
  assert.equal((r.data as any).openInterest, 12500);
  assert.ok(urls.some(u => u.startsWith("capi.bitget.com/api/v2/mix/market/ticker?")));
});

test("Gold GBP and EUR portfolio market data always use Bitget USDT perpetual futures", async () => {
  const requested: string[] = [];
  const fetcher = (async (input: any) => {
    const u = new URL(typeof input === "string" ? input : input.url);
    requested.push(u.pathname + u.search);
    if (u.hostname === "api.bitget.com" && u.pathname === "/api/v3/market/candles") {
      return new Response(JSON.stringify({ code: "00000", data: [["1794940561000", "100", "103", "99", "102", "5", "500"]] }));
    }
    return new Response("not found", { status: 404 });
  }) as any;
  for (const symbol of ["XAUUSDT", "GBPUSDUSDT", "EURUSDUSDT"]) {
    const result = await getMarketData("klines", { symbol, interval: "15m", limit: 1, market: "futures", category: "USDT-FUTURES" }, ["bitget"], fetcher);
    assert.equal(result.provider, "bitget_mix", symbol + " must never fall back to Bitget spot or another exchange");
    assert.equal((result.data as any[]).length, 1);
  }
  assert.equal(requested.length, 3);
  assert.ok(requested.every(path => path.includes("category=USDT-FUTURES")));
});

test("Bitget market fetches use the private service binding instead of blocked Worker egress", async () => {
  let gatewayCalls = 0;
  let directCalls = 0;
  const env = {
    MARKET_DATA_GATEWAY: {
      fetch: async (request: Request) => {
        gatewayCalls += 1;
        assert.equal(new URL(request.url).host, "market-gateway.internal");
        assert.equal(request.headers.get("x-eti-market-upstream"), "api");
        return new Response(JSON.stringify({ code: "00000", data: [] }), { status: 200 });
      },
    },
  };
  const marketFetch = createMarketFetcher(env as any, (async () => {
    directCalls += 1;
    return new Response("direct egress must not be used", { status: 403 });
  }) as typeof fetch);
  const response = await marketFetch("https://api.bitget.com/api/v3/market/candles?category=USDT-FUTURES&symbol=XAUUSDT&interval=15m");
  assert.equal(response.status, 200);
  assert.equal(gatewayCalls, 1);
  assert.equal(directCalls, 0);
});
