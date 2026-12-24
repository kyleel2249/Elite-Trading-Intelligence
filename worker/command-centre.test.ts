import test from "node:test";
import assert from "node:assert/strict";
import entry from "./entry.ts";
import { COMMAND_JS } from "./trade-desk/command-ui.ts";
import { blockedSymbols, marketStatus } from "./trade-desk/market-status.ts";
import { MemoryKV } from "./algo/kv.ts";

const env = () => ({ ETI_EXECUTION_LOG: new MemoryKV(), ETI_OPEN_TRADING: "true" }) as any;

test("native Android deployment disables the browser command centre", async () => {
  assert.doesNotThrow(() => new Function(COMMAND_JS));
  const page = await entry.fetch(new Request("https://x.test/terminal"), env());
  assert.equal(page.status, 404);
  assert.equal((await page.json() as any).error, "MOBILE_APP_ONLY");
});

test("anonymous callers cannot read or change the live account", async () => {
  const state: any = await (await entry.fetch(new Request("https://x.test/api/command?mode=live"), env())).json();
  assert.equal(state.book.locked, true);
  assert.equal(state.book.positions, undefined);
  const close = await entry.fetch(new Request("https://x.test/api/command", { method: "POST", body: JSON.stringify({ action: "close", symbol: "BTCUSDT" }) }), env());
  assert.equal(close.status, 401);
});

test("the account summary shows every metric", () => {
  for (const label of ["Account balance", "Equity", "Available balance", "Used margin", "Unrealised P&L", "Realised P&L", "Today (", "Open positions", "Active orders", "Win rate"]) assert.ok(COMMAND_JS.includes('["' + label), label);
});

test("market status reports tradability from the exchange list, not the symbol's look", async () => {
  const fake = (async (u: string) => new Response(JSON.stringify({ code: "00000", data: String(u).includes("contracts")
    ? [{ symbol: "BTCUSDT", symbolStatus: "normal" }, { symbol: "XAUUSDT", symbolStatus: "maintain" }]
    : [{ symbol: "BTCUSDT", bidPr: "99", askPr: "101", lastPr: "100", change24h: "0.02", ts: String(Date.now()) }] }))) as typeof fetch;
  const r = await marketStatus(new URL("https://x/?symbols=BTCUSDT,XAUUSD,FAKEUSDT&list=1"), fake);
  assert.deepEqual(r.quotes.map((q) => q.state), ["tradable", "paused", "unavailable"]);
  assert.equal(r.quotes[0].spreadPct, 2);
  assert.equal(r.quotes[1].last, null);
  assert.equal(r.instruments?.[1].class, "Commodities");
});

const exchange = (down: () => boolean) => (async (u: string | URL | Request) => {
  if (down()) throw new Error("offline");
  return new Response(JSON.stringify({ code: "00000", data: String(u).includes("contracts")
    ? [{ symbol: "BTCUSDT", symbolStatus: "normal" }, { symbol: "ETHUSDT", symbolStatus: "off" }]
    : [{ symbol: "BTCUSDT", lastPr: "100", ts: String(Date.now()) }] }));
}) as typeof fetch;

test("a cached contract list does not report an unreachable exchange as connected", async () => {
  let down = false;
  const url = new URL("https://x/?symbols=BTCUSDT"), fake = exchange(() => down);
  assert.equal((await marketStatus(url, fake)).exchange, true);
  down = true;
  await new Promise((r) => setTimeout(r, 2100)); // past the ticker cache
  const r = await marketStatus(url, fake);
  assert.deepEqual([r.exchange, r.marketData], [false, false]);
});

test("auto-trade refuses pairs the exchange does not offer", async () => {
  const real = globalThis.fetch;
  globalThis.fetch = exchange(() => false);
  try {
    assert.deepEqual(await blockedSymbols(["BTCUSDT", "ETHUSDT", "FAKEUSDT"]), ["ETHUSDT", "FAKEUSDT"]);
    const e = env();
    const send = (symbols: string[]) => entry.fetch(new Request("https://x/api/autotrade", { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ action: "start", mode: "demo", symbols, styles: ["day_trading"] }) }), e);
    const bad = await send(["BTCUSDT", "FAKEUSDT"]);
    assert.equal(bad.status, 409);
    assert.deepEqual(((await bad.json()) as any).symbols, ["FAKEUSDT"]);
    assert.equal((await send(["BTCUSDT"])).status, 200);
  } finally { globalThis.fetch = real; }
});
