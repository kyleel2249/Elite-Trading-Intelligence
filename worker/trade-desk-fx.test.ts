import test from "node:test";
import assert from "node:assert/strict";
import entry from "./entry.ts";
import { getMarketData, isFxPerp } from "./market.ts";

test("forex perpetuals are recognised and priced from Bitget futures only", async () => {
  for (const s of ["EURUSDUSDT", "GBPUSDUSDT"]) assert.ok(isFxPerp(s), s);
  for (const s of ["BTCUSDT", "USDJPYUSDT", "EURUSDT", "USDUSDUSDT"]) assert.ok(!isFxPerp(s), s);
  const urls: string[] = [];
  const fake = (async (u: RequestInfo | URL) => {
    urls.push(String(u));
    return new Response(JSON.stringify({ code: "00000", data: [{ lastPrice: "1.1463", highPrice24h: "1.15", lowPrice24h: "1.14", volume24h: "1000", turnover24h: "1100", price24hPcnt: "0.001" }] }));
  }) as typeof fetch;
  const r = await getMarketData("ticker", { symbol: "EURUSDUSDT", interval: "1m", limit: 1, market: "spot", category: "spot" }, ["bybit"], fake);
  assert.equal(r.provider, "bitget_mix");
  assert.ok(urls.every((u) => u.includes("bitget.com") && u.includes("USDT-FUTURES")), urls.join());
});

test("a demo order for a forex perpetual fills from the Bitget price", async () => {
  const m = new Map<string, string>();
  const env = { ETI_EXECUTION_TOKEN: "t".repeat(40), ETI_EXECUTION_LOG: { get: async (k: string) => m.get(k) ?? null, put: async (k: string, v: string) => { m.set(k, v); }, delete: async (k: string) => { m.delete(k); }, list: async (o: { prefix?: string } = {}) => ({ keys: [...m.keys()].filter((k) => k.startsWith(o.prefix ?? "")).sort().map((name) => ({ name })), list_complete: true }) } };
  const real = globalThis.fetch;
  globalThis.fetch = (async (u: RequestInfo | URL) => {
    if (!String(u).includes("bitget.com")) return new Response("{}", { status: 404 });
    const start = Math.floor(Date.now() / 60_000) * 60_000;
    return new Response(JSON.stringify({ code: "00000", data: Array.from({ length: 30 }, (_, i) => [String(start - (29 - i) * 60_000), "1.1", "1.2", "1.0", "1.15", "10"]) }));
  }) as typeof fetch;
  try {
    const res = await entry.fetch(new Request("https://x.test/api/orders", {
      method: "POST", headers: { authorization: "Bearer " + env.ETI_EXECUTION_TOKEN, "content-type": "application/json" },
      body: JSON.stringify({ broker: "eti_paper", symbol: "EURUSDUSDT", side: "buy", type: "market", quantity: 10, clientOrderId: "eti0123456789abcdef", riskConfirmed: true, strategyId: "position", interval: "15m", executionSource: { actorType: "automation", actorId: "eur_day_long", sourceName: "EUR day trader", strategyId: "position" } }),
    }), env);
    const body: any = await res.json();
    assert.equal(res.status, 201, JSON.stringify(body));
    assert.ok(Math.abs(body.fill.price - 1.15) < 0.01);
  } finally { globalThis.fetch = real; }
});
