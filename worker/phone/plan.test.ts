import test from "node:test";
import assert from "node:assert/strict";
import entry from "../entry.ts";
import { fromPhoneFeed, phoneFeed } from "./feed.ts";

const BASE = "https://api.bitget.com/api/v3/market/candles?symbol=XAUUSDT";
const call = (body: unknown, env: any = {}) => entry.fetch(new Request("https://x.test/api/agents/phone-plan", { method: "POST", body: JSON.stringify(body) }), env);

test("phone data is visible only inside its own request scope", async () => {
  assert.equal(fromPhoneFeed(BASE), null);
  const feed = { responses: {} as Record<string, string>, missing: new Set<string>() };
  phoneFeed.run(feed, () => {
    assert.equal(fromPhoneFeed(BASE)!.status, 404);
    assert.equal(fromPhoneFeed("https://api.bitget.com/api/v2/mix/account/accounts?productType=USDT-FUTURES"), null);
  });
  assert.deepEqual([...feed.missing], ["/api/v3/market/candles?symbol=XAUUSDT"]);
});

test("refuses bad input and honours the kill switch", async () => {
  assert.equal((await call({ style: "x" })).status, 400);
  assert.equal((await call({ style: "day_trading" })).status, 400);
  assert.equal((await call({ style: "day_trading", assets: [], positions: [], orders: [], responses: { "/api/v2/mix/order/place-order?a=1": "{}" } })).status, 400);
  assert.equal((await call({}, { ETI_KILL_SWITCH: "true" })).status, 423);
});

test("asks the phone for market data, then completes without contacting Bitget", async () => {
  const real = globalThis.fetch;
  const contacted: string[] = [];
  globalThis.fetch = (async (input: any) => { const u = String(input?.url ?? input); if (u.includes("bitget")) contacted.push(u); return new Response("{}", { status: 500 }); }) as typeof fetch;
  try {
    const state = { style: "day_trading", assets: [{ marginCoin: "USDT", accountEquity: "1000", available: "1000" }], positions: [], orders: [] };
    const first: any = await (await call({ ...state, responses: {} })).json();
    assert.equal(first.complete, false, JSON.stringify(first));
    assert.ok(first.needs.some((n: string) => n.includes("XAUUSDT")));
    const responses: Record<string, string> = {};
    let reply: any = first;
    for (let round = 0; round < 8 && !reply.complete; round++) {
      for (const need of reply.needs) responses[need] = JSON.stringify({ code: "00000", data: [] });
      reply = await (await call({ ...state, responses })).json();
    }
    assert.equal(reply.complete, true, JSON.stringify(reply));
    assert.deepEqual(reply.intents, []);
    assert.equal(contacted.filter((u) => /market\/(candles|orderbook|fills)/.test(u)).length, 0, contacted.join());
  } finally { globalThis.fetch = real; }
});
