import test from "node:test";
import assert from "node:assert/strict";
import { createGatewayHandler } from "./server.mjs";

const make = (url, headers = {}) => new Request("http://gateway.test" + url, { headers });

test("health reports only the three fixed portfolios", async () => {
  const handle = createGatewayHandler();
  const response = await handle(make("/health"));
  const body = await response.json();
  assert.equal(response.status, 200);
  assert.deepEqual(body.portfolios, ["XAUUSDT", "GBPUSDUSDT", "EURUSDUSDT"]);
});

test("proxies only approved Gold futures market requests", async () => {
  let upstreamUrl = "";
  const handle = createGatewayHandler({ fetchImpl: async (url) => {
    upstreamUrl = String(url);
    return new Response(JSON.stringify({ code: "00000", data: [] }), { status: 200 });
  } });
  const response = await handle(make("/proxy/api/v3/market/candles?category=USDT-FUTURES&symbol=XAUUSDT&interval=15m&limit=3"));
  assert.equal(response.status, 200);
  assert.equal(response.headers.get("x-eti-market-gateway"), "railway");
  assert.equal(new URL(upstreamUrl).host, "api.bitget.com");
});

test("prefers the requested CAPI upstream and fails over when it is blocked", async () => {
  const hosts = [];
  const handle = createGatewayHandler({ fetchImpl: async (url) => {
    hosts.push(new URL(String(url)).host);
    if (hosts.length === 1) return new Response(JSON.stringify({ cloudflare: "block" }), { status: 403 });
    return new Response(JSON.stringify({ code: "00000", data: [] }), { status: 200 });
  } });
  const response = await handle(make("/proxy/api/v2/mix/market/candles?productType=USDT-FUTURES&symbol=GBPUSDUSDT&granularity=1m", { "x-eti-market-upstream": "capi" }));
  assert.equal(response.status, 200);
  assert.deepEqual(hosts, ["capi.bitget.com", "api.bitget.com"]);
});

test("rejects symbols outside the three portfolios and arbitrary proxy paths", async () => {
  let calls = 0;
  const handle = createGatewayHandler({ fetchImpl: async () => { calls++; return new Response("ok"); } });
  const retired = await handle(make("/proxy/api/v3/market/candles?category=USDT-FUTURES&symbol=BTCUSDT"));
  const arbitrary = await handle(make("/proxy/api/v3/account/accounts?category=USDT-FUTURES&symbol=XAUUSDT"));
  assert.equal(retired.status, 403);
  assert.equal(arbitrary.status, 404);
  assert.equal(calls, 0);
});

test("rejects wrong market categories, methods and invalid auth", async () => {
  const handle = createGatewayHandler({ token: "secret", fetchImpl: async () => new Response("ok") });
  const wrongAuth = await handle(make("/proxy/api/v3/market/candles?category=USDT-FUTURES&symbol=XAUUSDT"));
  const wrongCategory = await handle(make("/proxy/api/v3/market/candles?category=SPOT&symbol=XAUUSDT", { "x-eti-market-gateway-auth": "secret" }));
  const post = await handle(new Request("http://gateway.test/proxy/api/v3/market/candles?category=USDT-FUTURES&symbol=XAUUSDT", { method: "POST", headers: { "x-eti-market-gateway-auth": "secret" } }));
  assert.equal(wrongAuth.status, 401);
  assert.equal(wrongCategory.status, 403);
  assert.equal(post.status, 405);
});

test("rate limits repeated requests from a single client", async () => {
  let now = 60_000;
  const handle = createGatewayHandler({ now: () => now, maxPerMinute: 1, fetchImpl: async () => new Response(JSON.stringify({ code: "00000", data: [] }), { status: 200 }) });
  const url = "/proxy/api/v3/market/tickers?category=USDT-FUTURES&symbol=EURUSDUSDT";
  assert.equal((await handle(make(url, { "cf-connecting-ip": "10.0.0.1" }))).status, 200);
  assert.equal((await handle(make(url, { "cf-connecting-ip": "10.0.0.1" }))).status, 429);
  now += 60_000;
  assert.equal((await handle(make(url, { "cf-connecting-ip": "10.0.0.1" }))).status, 200);
});

const TOKEN = "t".repeat(32);
const ORDER = "http://gateway.test/private/api/v2/mix/order/place-order";
const order = (extra = {}) => new Request(ORDER, { method: "POST", body: '{"symbol":"XAUUSDT"}', headers: { "x-eti-market-gateway-auth": TOKEN, "x-eti-market-upstream": "api", "access-sign": "s", ...extra } });

test("a signed order is forwarded once with its body, and the gateway token is not passed on", async () => {
  const calls = [];
  const handle = createGatewayHandler({ token: TOKEN, fetchImpl: async (url, init) => { calls.push({ url, init }); return new Response('{"code":"00000"}', { status: 200 }); } });
  const response = await handle(order());
  assert.equal(response.headers.get("x-eti-market-gateway"), "relay");
  assert.equal(calls.length, 1);
  assert.equal(calls[0].url, "https://api.bitget.com/api/v2/mix/order/place-order");
  assert.equal(calls[0].init.body, '{"symbol":"XAUUSDT"}');
  assert.equal(calls[0].init.headers["access-sign"], "s");
  assert.equal(calls[0].init.headers["x-eti-market-gateway-auth"], undefined);
});

test("private calls are refused unmarked without a token, with a wrong one, or off the allowlist", async () => {
  const none = async () => assert.fail("must not reach Bitget");
  const open = createGatewayHandler({ token: "", fetchImpl: none });
  const handle = createGatewayHandler({ token: TOKEN, fetchImpl: none });
  const refused = [
    await open(order()),
    await handle(order({ "x-eti-market-gateway-auth": "x".repeat(32) })),
    await handle(new Request("http://gateway.test/private/api/v2/spot/wallet/withdrawal", { method: "POST", body: "{}", headers: { "x-eti-market-gateway-auth": TOKEN, "x-eti-market-upstream": "api" } })),
  ];
  assert.deepEqual(refused.map((r) => r.status), [401, 401, 404]);
  assert.ok(refused.every((r) => r.headers.get("x-eti-market-gateway") === null));
});

test("egress reports the relay's country to an authenticated caller", async () => {
  const handle = createGatewayHandler({ token: TOKEN, fetchImpl: async () => new Response("colo=JNB\nloc=ZA\n") });
  assert.equal((await handle(make("/egress"))).status, 401);
  assert.deepEqual(await (await handle(make("/egress", { "x-eti-market-gateway-auth": TOKEN }))).json(), { colo: "JNB", country: "ZA" });
});
