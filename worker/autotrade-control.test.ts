import test from "node:test";
import assert from "node:assert/strict";
import { withAutoTradeControl } from "./trade-desk/autotrade.ts";
import { CONTROL_KEY, parseControl, readControl } from "./trade-desk/control.ts";

function memoryKv() {
  const values = new Map<string, string>();
  return {
    values,
    async get(key: string) { return values.get(key) ?? null; },
    async put(key: string, value: string) { values.set(key, value); },
  };
}

test("Trade page control persists exact selected setups and strategies", async () => {
  const kv = memoryKv();
  const app = withAutoTradeControl({ fetch: async () => Response.json({ ok: true }) });
  const env: any = { ETI_EXECUTION_LOG: kv, ETI_AGENT_AUTOPILOT_ENABLED: "true", ETI_AGENT_AUTOPILOT_EXECUTION_MODE: "internal_paper" };
  const response = await app.fetch(new Request("https://eti.test/api/autotrade", {
    method: "POST", headers: { "content-type": "application/json" },
    body: JSON.stringify({
      action: "start", mode: "demo", symbols: ["BTCUSDT"], styles: ["scalping"],
      setupFamilies: ["breakout_retest"], strategies: ["swing", "position"],
      leverage: 2, marginMode: "isolated",
    }),
  }), env);
  assert.equal(response.status, 200);
  const control = await readControl(kv, true);
  assert.deepEqual(control?.setupFamilies, ["breakout_retest"]);
  assert.deepEqual(control?.strategies, ["swing", "position"]);
  assert.deepEqual(control?.styles, ["scalping"]);
  const status = await (await app.fetch(new Request("https://eti.test/api/autotrade"), env)).json() as any;
  assert.equal(status.enabled, true);
  assert.deepEqual(status.control.setupFamilies, ["breakout_retest"]);
});

test("explicitly empty setup, strategy or style selections remain a no-entry policy", async () => {
  const parsed = parseControl({
    enabled: true, mode: "demo", symbols: ["BTCUSDT"], styles: [],
    setupFamilies: [], strategies: [], leverage: 1, marginMode: "isolated",
  });
  assert.ok(parsed);
  assert.deepEqual(parsed.styles, []);
  assert.deepEqual(parsed.setupFamilies, []);
  assert.deepEqual(parsed.strategies, []);
});

test("Trade page sync can update an enabled policy without changing its mode", async () => {
  const kv = memoryKv();
  await kv.put(CONTROL_KEY, JSON.stringify({
    enabled: true, mode: "live", symbols: ["BTCUSDT"], styles: ["day_trading"],
    setupFamilies: ["liquidity_sweep_fvg"], strategies: ["intraday"],
    leverage: 1, marginMode: "isolated", updatedAt: "old",
  }));
  const app = withAutoTradeControl({ fetch: async () => Response.json({}) });
  const response = await app.fetch(new Request("https://eti.test/api/autotrade", {
    method: "POST", headers: { "content-type": "application/json" },
    body: JSON.stringify({ action: "sync", symbols: ["ETHUSDT"], styles: ["scalping"], setupFamilies: ["breakout_retest"], strategies: ["swing"] }),
  }), { ETI_EXECUTION_LOG: kv } as any);
  assert.equal(response.status, 200);
  const control = await readControl(kv, true);
  assert.equal(control?.mode, "live");
  assert.equal(control?.enabled, true);
  assert.deepEqual(control?.symbols, ["ETHUSDT"]);
  assert.deepEqual(control?.setupFamilies, ["breakout_retest"]);
  assert.deepEqual(control?.strategies, ["swing"]);
});

test("live start fails closed without explicit confirmation and live prerequisites", async () => {
  const kv = memoryKv();
  const app = withAutoTradeControl({ fetch: async () => Response.json({}) });
  const env: any = { ETI_EXECUTION_LOG: kv };
  const response = await app.fetch(new Request("https://eti.test/api/autotrade", {
    method: "POST", headers: { "content-type": "application/json" },
    body: JSON.stringify({ action: "start", mode: "live", confirm: "LIVE", symbols: ["BTCUSDT"], styles: ["scalping"], setupFamilies: ["breakout_retest"], strategies: ["scalp"] }),
  }), env);
  assert.equal(response.status, 409);
  assert.equal(await kv.get(CONTROL_KEY), null);
});
