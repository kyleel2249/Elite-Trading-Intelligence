import test from "node:test";
import assert from "node:assert/strict";
import { createMarketFetcher } from "./market.ts";

test("external market relay receives only the Bitget path with portfolio auth", async () => {
  let target = "";
  let headers: Headers | null = null;
  const fetcher = createMarketFetcher({
    ETI_MARKET_GATEWAY_URL: "https://sigmael-market-gateway.up.railway.app",
    ETI_MARKET_GATEWAY_TOKEN: "relay-secret",
  }, (async (input: any, init?: RequestInit) => {
    const request = input instanceof Request ? input : new Request(String(input), init);
    target = request.url;
    headers = new Headers(request.headers);
    return new Response("{}", { status: 200 });
  }) as typeof fetch);
  await fetcher("https://api.bitget.com/api/v3/market/candles?category=USDT-FUTURES&symbol=XAUUSDT&interval=15m");
  assert.equal(new URL(target).host, "sigmael-market-gateway.up.railway.app");
  assert.equal(new URL(target).pathname, "/proxy/api/v3/market/candles");
  assert.equal(new URL(target).searchParams.get("symbol"), "XAUUSDT");
  assert.equal(headers?.get("x-eti-market-upstream"), "api");
  assert.equal(headers?.get("x-eti-market-gateway-auth"), "relay-secret");
});

test("external market relay preserves CAPI preference and never intercepts other providers", async () => {
  const calls: string[] = [];
  const fetcher = createMarketFetcher({
    ETI_MARKET_GATEWAY_URL: "https://sigmael-market-gateway.up.railway.app",
  }, (async (input: any, init?: RequestInit) => {
    calls.push(input instanceof Request ? input.url : String(input));
    return new Response("{}", { status: 200 });
  }) as typeof fetch);
  await fetcher("https://capi.bitget.com/api/v3/market/tickers?category=USDT-FUTURES&symbol=GBPUSDUSDT");
  await fetcher("https://api.bybit.com/v5/market/tickers?category=linear&symbol=BTCUSDT");
  assert.equal(new URL(calls[0]).host, "sigmael-market-gateway.up.railway.app");
  assert.equal(new URL(calls[0]).searchParams.get("symbol"), "GBPUSDUSDT");
  assert.equal(new URL(calls[1]).host, "api.bybit.com");
});
