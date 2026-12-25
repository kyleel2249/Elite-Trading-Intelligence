import test from "node:test";
import assert from "node:assert/strict";
import entry from "./entry.ts";
import { COMMAND_JS } from "./trade-desk/command-ui.ts";
import { blockedSymbols, marketStatus } from "./trade-desk/market-status.ts";
import { MemoryKV } from "./algo/kv.ts";
import { CONTROL_KEY, readControl, scheduledAutopilotEnv } from "./trade-desk/control.ts";

const env = () => ({ ETI_EXECUTION_LOG: new MemoryKV(), ETI_OPEN_TRADING: "true" }) as any;

test("terminal loads the command centre and its script parses", async () => {
  assert.doesNotThrow(() => new Function(COMMAND_JS));
  const page = await entry.fetch(new Request("https://x.test/terminal"), env());
  assert.match(await page.text(), /\/command\.js/);
});

test("anonymous callers cannot read or change the live account", async () => {
  const state: any = await (await entry.fetch(new Request("https://x.test/api/command?mode=live"), env())).json();
  assert.equal(state.book.locked, true);
  assert.equal(state.book.positions, undefined);
  const close = await entry.fetch(new Request("https://x.test/api/command", { method: "POST", body: JSON.stringify({ action: "close", symbol: "XAUUSDT" }) }), env());
  assert.equal(close.status, 401);
});

test("the account summary shows every metric", () => {
  for (const label of ["Account balance", "Equity", "Available balance", "Used margin", "Unrealised P&L", "Realised P&L", "Today (", "Open positions", "Active orders", "Win rate"]) assert.ok(COMMAND_JS.includes('["' + label), label);
});

test("market status reports tradability from the exchange list, not the symbol's look", async () => {
  const fake = (async (u: string) => new Response(JSON.stringify({ code: "00000", data: String(u).includes("contracts")
    ? [{ symbol: "XAUUSDT", symbolStatus: "normal" }, { symbol: "GBPUSDUSDT", symbolStatus: "maintain" }]
    : [{ symbol: "XAUUSDT", bidPr: "99", askPr: "101", lastPr: "100", change24h: "0.02", ts: String(Date.now()) }] }))) as typeof fetch;
  const r = await marketStatus(new URL("https://x/?symbols=XAUUSDT,GBPUSDUSDT,FAKEUSDT&list=1"), fake);
  assert.deepEqual(r.quotes.map((q) => q.state), ["tradable", "paused"]);
  assert.equal(r.quotes[0].spreadPct, 2);
  assert.equal(r.quotes[1].last, null);
  assert.equal(r.instruments?.[1].class, "Forex");
});

const exchange = (down: () => boolean) => (async (u: string | URL | Request) => {
  if (down()) throw new Error("offline");
  return new Response(JSON.stringify({ code: "00000", data: String(u).includes("contracts")
    ? [{ symbol: "XAUUSDT", symbolStatus: "normal" }, { symbol: "GBPUSDUSDT", symbolStatus: "normal" }, { symbol: "EURUSDUSDT", symbolStatus: "normal" }]
    : [{ symbol: "XAUUSDT", lastPr: "100", ts: String(Date.now()) }, { symbol: "GBPUSDUSDT", lastPr: "1.25", ts: String(Date.now()) }, { symbol: "EURUSDUSDT", lastPr: "1.08", ts: String(Date.now()) }] }));
}) as typeof fetch;

test("a cached contract list does not report an unreachable exchange as connected", async () => {
  let down = false;
  const url = new URL("https://x/?symbols=XAUUSDT"), fake = exchange(() => down);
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
    assert.deepEqual(await blockedSymbols(["XAUUSDT", "GBPUSDUSDT", "EURUSDUSDT", "FAKEUSDT"]), ["FAKEUSDT"]);
    const e = env();
    const send = (symbols: string[]) => entry.fetch(new Request("https://x/api/autotrade", { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ action: "start", mode: "demo", symbols, styles: ["scalping", "day_trading"] }) }), e);
    const custom = await send(["XAUUSDT", "FAKEUSDT"]);
    assert.equal(custom.status, 200, "the API ignores user-supplied pair lists and starts only the fixed portfolios");
    const customBody: any = await custom.json();
    assert.deepEqual(customBody.control.symbols, ["XAUUSDT", "GBPUSDUSDT", "EURUSDUSDT"]);
    assert.equal(customBody.control.symbols.includes("FAKEUSDT"), false);
    const fixed = await send(["XAUUSDT", "GBPUSDUSDT", "EURUSDUSDT"]);
    assert.equal(fixed.status, 200);
  } finally { globalThis.fetch = real; }
});

test("scheduled trading is off until the app saves an explicit control and stop is respected", async () => {
  const kv = new MemoryKV();
  const env: any = { ETI_EXECUTION_LOG: kv, ETI_AGENT_AUTOPILOT_ENABLED: "true", ETI_AGENT_AUTOPILOT_EXECUTION_MODE: "bitget_live" };
  const initial = await scheduledAutopilotEnv(env);
  assert.equal(initial.ETI_AGENT_AUTOPILOT_ENABLED, "false");
  assert.equal(initial.ETI_AGENT_AUTOPILOT_EXECUTION_MODE, "internal_paper");
  await kv.put(CONTROL_KEY, JSON.stringify({ enabled: true, mode: "live", symbols: ["BTCUSDT"], styles: ["other"], leverage: 2, marginMode: "crossed" }));
  const live = await scheduledAutopilotEnv(env);
  assert.equal(live.ETI_AGENT_AUTOPILOT_ENABLED, "true");
  assert.equal(live.ETI_AGENT_AUTOPILOT_EXECUTION_MODE, "bitget_live");
  assert.equal("ETI_AGENT_AUTOPILOT_SYMBOLS" in live, false, "the fixed portfolio universe is compiled into the Worker, not passed as a dynamic override");
  assert.deepEqual((await readControl(kv, true))?.symbols, ["XAUUSDT", "GBPUSDUSDT", "EURUSDUSDT"]);
  await kv.put(CONTROL_KEY, JSON.stringify({ enabled: false, mode: "live", symbols: ["BTCUSDT"], styles: [], leverage: 1, marginMode: "isolated" }));
  const stopped = await scheduledAutopilotEnv(env);
  assert.equal(stopped.ETI_AGENT_AUTOPILOT_ENABLED, "false");
});
