import test from "node:test";
import assert from "node:assert/strict";
import { handleMarketGatewayRequest } from "./market-gateway.ts";

const SECRET = "test-market-gateway-secret";
const env = { ETI_EXECUTION_TOKEN: SECRET };
const authHeaders = (values: Record<string, string> = {}) => ({ ...values, "x-eti-market-gateway-auth": SECRET });

test("private market gateway routes allowed Gold futures candles to Bitget API", async () => {
  let upstreamUrl = "";
  let upstreamHeaders: Headers | undefined;
  const response = await handleMarketGatewayRequest(new Request(
    "https://market-gateway.internal/proxy/api/v3/market/candles?category=USDT-FUTURES&symbol=XAUUSDT&interval=15m&limit=3",
    { headers: authHeaders({ "x-eti-market-upstream": "api", origin: "https://www.bitget.com", referer: "https://www.bitget.com/" }) },
  ), (async (input: any, init?: RequestInit) => {
    upstreamUrl = String(input);
    upstreamHeaders = new Headers(init?.headers);
    return new Response(JSON.stringify({ code: "00000", data: [] }), { status: 200, headers: { "content-type": "application/json" } });
  }) as typeof fetch, env);
  assert.equal(response.status, 200);
  assert.equal(new URL(upstreamUrl).host, "api.bitget.com");
  assert.equal(new URL(upstreamUrl).pathname, "/api/v3/market/candles");
  assert.equal(upstreamHeaders?.get("origin"), null);
  assert.equal(upstreamHeaders?.get("referer"), null);
  assert.equal(upstreamHeaders?.get("x-eti-market-gateway-auth"), null);
  assert.equal(response.headers.get("x-eti-upstream-host"), "api.bitget.com");
});

test("private market gateway routes documented V2 recovery through CAPI", async () => {
  let upstreamUrl = "";
  const response = await handleMarketGatewayRequest(new Request(
    "https://market-gateway.internal/proxy/api/v2/mix/market/candles?productType=USDT-FUTURES&symbol=GBPUSDUSDT&granularity=1m&limit=3",
    { headers: authHeaders({ "x-eti-market-upstream": "capi" }) },
  ), (async (input: any) => {
    upstreamUrl = String(input);
    return new Response(JSON.stringify({ code: "00000", data: [] }), { status: 200 });
  }) as typeof fetch, env);
  assert.equal(response.status, 200);
  assert.equal(new URL(upstreamUrl).host, "capi.bitget.com");
  assert.equal(new URL(upstreamUrl).pathname, "/api/v2/mix/market/candles");
});

test("private market gateway allows futures history-candle recovery", async () => {
  let upstreamUrl = "";
  const response = await handleMarketGatewayRequest(new Request(
    "https://market-gateway.internal/proxy/api/v2/mix/market/history-candles?productType=USDT-FUTURES&symbol=EURUSDUSDT&granularity=15m&limit=100",
    { headers: authHeaders({ "x-eti-market-upstream": "capi" }) },
  ), (async (input: any) => {
    upstreamUrl = String(input);
    return new Response(JSON.stringify({ code: "00000", data: [] }), { status: 200 });
  }) as typeof fetch, env);
  assert.equal(response.status, 200);
  assert.equal(new URL(upstreamUrl).pathname, "/api/v2/mix/market/history-candles");
});

test("gateway rejects unauthenticated and incorrectly authenticated requests before egress", async () => {
  let called = false;
  const fetcher = (async () => { called = true; return new Response("ok"); }) as typeof fetch;
  const url = "https://market-gateway.example.workers.dev/proxy/api/v3/market/candles?category=USDT-FUTURES&symbol=XAUUSDT&interval=15m";
  const missing = await handleMarketGatewayRequest(new Request(url, { headers: { "x-eti-market-upstream": "api" } }), fetcher, env);
  const wrong = await handleMarketGatewayRequest(new Request(url, { headers: { ...authHeaders({ "x-eti-market-upstream": "api" }), "x-eti-market-gateway-auth": "wrong" } }), fetcher, env);
  const noConfiguredSecret = await handleMarketGatewayRequest(new Request(url, { headers: authHeaders({ "x-eti-market-upstream": "api" }) }), fetcher, {});
  assert.equal(missing.status, 401);
  assert.equal(wrong.status, 401);
  assert.equal(noConfiguredSecret.status, 401);
  assert.equal(called, false);
});

test("private market gateway refuses retired symbols and arbitrary proxy paths", async () => {
  let called = false;
  const fetcher = (async () => { called = true; return new Response("ok"); }) as typeof fetch;
  const retired = await handleMarketGatewayRequest(new Request(
    "https://market-gateway.internal/proxy/api/v3/market/candles?category=USDT-FUTURES&symbol=BTCUSDT&interval=15m",
    { headers: authHeaders({ "x-eti-market-upstream": "api" }) },
  ), fetcher, env);
  const arbitrary = await handleMarketGatewayRequest(new Request(
    "https://market-gateway.internal/proxy/https://evil.example/data?symbol=XAUUSDT",
    { headers: authHeaders({ "x-eti-market-upstream": "api" }) },
  ), fetcher, env);
  assert.equal(retired.status, 403);
  assert.equal(arbitrary.status, 404);
  assert.equal(called, false);
});

test("private market gateway refuses non-USDT futures categories", async () => {
  const response = await handleMarketGatewayRequest(new Request(
    "https://market-gateway.internal/proxy/api/v3/market/candles?category=SPOT&symbol=EURUSDUSDT&interval=15m",
    { headers: authHeaders({ "x-eti-market-upstream": "api" }) },
  ), fetch, env);
  assert.equal(response.status, 403);
  assert.equal((await response.json() as any).error, "market_category_not_allowed");
});

test("private market gateway permits read-only spot fallbacks only for portfolio symbols", async () => {
  let upstreamUrl = "";
  const response = await handleMarketGatewayRequest(new Request(
    "https://market-gateway.internal/proxy/api/v2/spot/market/candles?symbol=XAUUSDT&granularity=15min&limit=3",
    { headers: authHeaders({ "x-eti-market-upstream": "api" }) },
  ), (async (input: any) => {
    upstreamUrl = String(input);
    return new Response(JSON.stringify({ code: "00000", data: [] }), { status: 200 });
  }) as typeof fetch, env);
  assert.equal(response.status, 200);
  assert.equal(new URL(upstreamUrl).pathname, "/api/v2/spot/market/candles");
});

test("the standalone relay allows exactly the signed paths the Worker's gateway allows", async () => {
  const relay = await import("../market-gateway/server.mjs" as string);
  const own = await import("./market-gateway.ts");
  assert.deepEqual([...relay.PRIVATE_GET], [...own.PRIVATE_GET]);
  assert.deepEqual([...relay.PRIVATE_POST], [...own.PRIVATE_POST]);
});
