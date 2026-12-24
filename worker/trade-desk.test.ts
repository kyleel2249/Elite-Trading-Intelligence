import test from "node:test";
import assert from "node:assert/strict";
import entry from "./entry.ts";
import { liveBlockers, overrides, parseControl } from "./trade-desk/control.ts";
import { TRADE_DESK_JS } from "./trade-desk/ui.ts";

const token = "t".repeat(40);
const kv = () => { const m = new Map<string, string>(); return { m, get: async (k: string) => m.get(k) ?? null, put: async (k: string, v: string) => { m.set(k, v); }, delete: async (k: string) => { m.delete(k); }, list: async () => ({ keys: [], list_complete: true }) }; };
const post = (body: unknown, auth = token) => new Request("https://x.test/api/autotrade", { method: "POST", headers: { authorization: "Bearer " + auth, "content-type": "application/json" }, body: JSON.stringify(body) });
const start = { action: "start", mode: "demo", symbols: ["btcusdt"], styles: ["scalping"] };

test("native Android deployment disables the browser trade desk while preserving its API logic", async () => {
  const page = await entry.fetch(new Request("https://x.test/terminal"), {});
  assert.equal(page.status, 404);
  assert.equal((await page.json() as any).error, "MOBILE_APP_ONLY");
  assert.doesNotThrow(() => new Function(TRADE_DESK_JS));
  assert.match(TRADE_DESK_JS, /id="td-buy" class="buy" disabled/);
  assert.match(TRADE_DESK_JS, /if\(busy\|\|!armed\)return/);
});
test("auto-trade needs the token; demo can never resolve to live", async () => {
  const store = kv(), env = { ETI_EXECUTION_TOKEN: token, ETI_EXECUTION_LOG: store, ETI_OPEN_TRADING: "false" };
  assert.equal((await entry.fetch(post(start, "bad"), env)).status, 401);
  assert.equal((await entry.fetch(post(start), env)).status, 200);
  const state: any = await (await entry.fetch(new Request("https://x.test/api/autotrade"), env)).json();
  assert.deepEqual([state.enabled, state.mode, state.control.symbols], [true, "demo", ["BTCUSDT"]]);
  assert.equal(overrides(parseControl(start)!).ETI_AGENT_AUTOPILOT_EXECUTION_MODE, "internal_paper");
  await entry.fetch(post({ action: "stop" }), env);
  assert.equal(JSON.parse(store.m.get("autotrade:control")!).enabled, false);
});
test("live is refused until every gate is ready", async () => {
  const env = { ETI_EXECUTION_TOKEN: token, ETI_EXECUTION_LOG: kv() };
  assert.equal((await entry.fetch(post({ ...start, mode: "live", confirm: "LIVE" }), env)).status, 409);
  assert.ok(liveBlockers(env).length >= 3);
});
test("invalid settings are rejected", () => {
  assert.equal(parseControl({ mode: "demo", symbols: [], styles: ["scalping"] }), null);
  assert.equal(parseControl({ ...start, mode: "other" }), null);
});
