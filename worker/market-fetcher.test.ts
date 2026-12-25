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

const URL_15M = "https://api.bitget.com/api/v3/market/candles?category=USDT-FUTURES&symbol=XAUUSDT&interval=15m";
const env = (seen: { route: string; auth: string | null }[], bindingStatus = 200) => ({
  ETI_MARKET_GATEWAY_URL: "https://relay.example",
  ETI_EXECUTION_TOKEN: "execution-secret",
  MARKET_DATA_GATEWAY: { fetch: async (input: any) => {
    seen.push({ route: "binding", auth: (input as Request).headers.get("x-eti-market-gateway-auth") });
    return new Response("binding", { status: bindingStatus });
  } },
});

test("the execution token is never sent to the external relay", async () => {
  const seen: { route: string; auth: string | null }[] = [];
  const fetcher = createMarketFetcher(env(seen), (async (input: any) => {
    seen.push({ route: "relay", auth: (input as Request).headers.get("x-eti-market-gateway-auth") });
    return new Response("relay", { status: 200 });
  }) as typeof fetch);
  assert.equal(await (await fetcher(URL_15M)).text(), "relay");
  assert.deepEqual(seen, [{ route: "relay", auth: null }]);
});

test("the service binding gets the execution token even when a relay token is set", async () => {
  const seen: { route: string; auth: string | null }[] = [];
  const { ETI_MARKET_GATEWAY_URL: _unused, ...rest } = env(seen);
  await createMarketFetcher({ ...rest, ETI_MARKET_GATEWAY_TOKEN: "relay-secret" })(URL_15M);
  assert.deepEqual(seen, [{ route: "binding", auth: "execution-secret" }]);
});

for (const [name, relay] of [
  ["is unreachable", async () => { throw new TypeError("fetch failed"); }],
  ["returns 502", async () => new Response("down", { status: 502 })],
  ["rejects the token", async () => new Response("no", { status: 401 })],
] as const) {
  test("falls back to the service binding when the relay " + name, async () => {
    const seen: { route: string; auth: string | null }[] = [];
    const response = await createMarketFetcher(env(seen), relay as unknown as typeof fetch)(URL_15M, { signal: AbortSignal.timeout(15_000) });
    assert.equal(await response.text(), "binding");
  });
}
