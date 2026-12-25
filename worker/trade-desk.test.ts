import test from "node:test";
import assert from "node:assert/strict";
import entry from "./entry.ts";
import { liveBlockers, overrides, parseControl } from "./trade-desk/control.ts";
import { TRADE_DESK_JS } from "./trade-desk/ui.ts";

const token = "t".repeat(40);
const kv = () => { const m = new Map<string, string>(); return { m, get: async (k: string) => m.get(k) ?? null, put: async (k: string, v: string) => { m.set(k, v); }, delete: async (k: string) => { m.delete(k); }, list: async () => ({ keys: [], list_complete: true }) }; };
const post = (body: unknown, auth = token) => new Request("https://x.test/api/autotrade", { method: "POST", headers: { authorization: "Bearer " + auth, "content-type": "application/json" }, body: JSON.stringify(body) });
const start = { action: "start", mode: "demo", symbols: ["BTCUSDT"], styles: ["scalping"] };

test("browser trade desk is retired and its notice script is valid", async () => {
  const page = await entry.fetch(new Request("https://x.test/terminal"), {});
  assert.match(await page.text(), /\/trade-desk\.js/);
  assert.doesNotThrow(() => new Function(TRADE_DESK_JS));
  assert.match(TRADE_DESK_JS, /Browser order entry and browser-based agent controls have been retired/);
  assert.match(TRADE_DESK_JS, /XAUUSDT/);
  assert.match(TRADE_DESK_JS, /GBPUSDUSDT/);
  assert.match(TRADE_DESK_JS, /EURUSDUSDT/);
  assert.doesNotMatch(TRADE_DESK_JS, /td-buy|td-sell|api\/orders\/live/);
});

test("auto-trade controls are token protected and always resolve to all three fixed portfolios", async () => {
  const store = kv(), env = { ETI_EXECUTION_TOKEN: token, ETI_EXECUTION_LOG: store, ETI_OPEN_TRADING: "false" };
  assert.equal((await entry.fetch(post(start, "bad"), env)).status, 401);
  assert.equal((await entry.fetch(post(start), env)).status, 200);
  const state: any = await (await entry.fetch(new Request("https://x.test/api/autotrade"), env)).json();
  assert.deepEqual([state.enabled, state.mode, state.control.symbols, state.control.styles], [true, "demo", ["XAUUSDT", "GBPUSDUSDT", "EURUSDUSDT"], ["scalping", "day_trading"]]);
  assert.equal(overrides(parseControl(start)!).ETI_AGENT_AUTOPILOT_EXECUTION_MODE, "internal_paper");
  await entry.fetch(post({ action: "stop" }), env);
  assert.equal(JSON.parse(store.m.get("autotrade:control")!).enabled, false);
});

test("live is refused until every Bitget gate is ready", async () => {
  const env = { ETI_EXECUTION_TOKEN: token, ETI_EXECUTION_LOG: kv() };
  assert.equal((await entry.fetch(post({ ...start, mode: "live", confirm: "LIVE" }), env)).status, 409);
  assert.ok(liveBlockers(env).length >= 3);
});

test("symbols and styles cannot be expanded or reduced by browser control input", () => {
  const c = parseControl({ mode: "demo", symbols: ["BTCUSDT"], styles: ["scalping"] })!;
  assert.deepEqual(c.symbols, ["XAUUSDT", "GBPUSDUSDT", "EURUSDUSDT"]);
  assert.deepEqual(c.styles, ["scalping", "day_trading"]);
  assert.equal(parseControl({ ...start, mode: "other" }), null);
});
