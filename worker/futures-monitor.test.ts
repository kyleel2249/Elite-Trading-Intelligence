import test from "node:test";
import assert from "node:assert/strict";
import { runFuturesMonitor } from "./futures-monitor.ts";

const NOW = Date.UTC(2026, 10, 9, 12, 0, 0);
const pos = (o: any = {}) => ({ symbol: "BTCUSDT", positionAmt: "1", entryPrice: "100", markPrice: "100", liquidationPrice: "50", leverage: "3", marginType: "isolated", unRealizedProfit: "0", ...o });
const entry = (o: any = {}) => ({ executedAt: "2026-11-09T10:00:00.000Z", mode: "futures_testnet", symbol: "BTCUSDT", side: "buy", type: "limit", reduceOnly: false, stopPrice: 98, clientOrderId: "fut-test-0001", ...o });

function harness(o: { positions?: any[]; openOrders?: any[] | null; audit?: any[]; enabled?: boolean; kill?: boolean } = {}) {
  const calls: { m: string; u: string; body: string }[] = [], kv = new Map<string, string>();
  (o.audit ?? []).forEach((r, i) => kv.set("order:" + r.executedAt + ":id" + i, JSON.stringify(r)));
  const json = (b: unknown, s = 200) => new Response(JSON.stringify(b), { status: s });
  const stub = (async (input: any, init?: any) => {
    const u = String(input); calls.push({ m: init?.method ?? "GET", u: u.split("?")[0], body: String(init?.body ?? "") });
    if (u.includes("/fapi/v2/positionRisk")) return json(o.positions ?? []);
    if (u.includes("/fapi/v1/openOrders")) return o.openOrders === null ? json({}, 500) : json(o.openOrders ?? []);
    if (u.includes("/fapi/v1/order")) return json({ orderId: 9, status: "NEW" });
    return json({}, 404);
  }) as any;
  const env: any = { ETI_FUTURES_ENABLED: o.enabled === false ? "false" : "true", ETI_KILL_SWITCH: o.kill ? "true" : "false", BINANCE_FUTURES_API_KEY: "k", BINANCE_FUTURES_SECRET_KEY: "s", ETI_EXECUTION_LOG: { put: async (k: string, v: string) => { kv.set(k, v); }, get: async (k: string) => kv.get(k) ?? null, list: async (p: any) => ({ keys: [...kv.keys()].filter((k) => k.startsWith(p?.prefix ?? "")).map((name) => ({ name })), list_complete: true }) } };
  const run = async () => { const real = globalThis.fetch; globalThis.fetch = stub; try { return await runFuturesMonitor(env, NOW); } finally { globalThis.fetch = real; } };
  return { calls, kv, run };
}
const orders = (h: ReturnType<typeof harness>) => h.calls.filter((c) => c.m === "POST" && c.u.endsWith("/fapi/v1/order"));

test("monitor places a reduce-only trailing TPSL that activates past breakeven and charges", async () => {
  for (const [amt, side, sign] of [["1", "SELL", 1], ["-1", "BUY", -1]] as const) {
    const h = harness({ positions: [pos({ positionAmt: amt })] }), r = await h.run(), o = orders(h);
    assert.equal(r.actions[0].action, "place_tpsl"); assert.equal(o.length, 1);
    for (const part of ["type=TRAILING_STOP_MARKET", "side=" + side, "reduceOnly=true", "callbackRate=0.5", "quantity=1"]) assert.ok(o[0].body.includes(part), part);
    const price = Number(new URLSearchParams(o[0].body).get("activationPrice"));
    assert.ok((price * (1 - sign * 0.005) - 100) * sign > 0.25, "one callback below activation is still past charges");
  }
});

test("monitor cancels stop-loss orders, keeps a good TPSL, and does nothing when orders are unknown or killed", async () => {
  const trail = { symbol: "BTCUSDT", type: "TRAILING_STOP_MARKET", side: "SELL", activatePrice: "101", orderId: 1 };
  let h = harness({ positions: [pos()], openOrders: [trail, { symbol: "BTCUSDT", type: "STOP_MARKET", side: "SELL", orderId: 7, stopPrice: "98" }] }), r = await h.run();
  assert.equal(orders(h).length, 0); assert.deepEqual(r.actions.map((a) => a.action), ["remove_stop_loss"]); assert.ok(h.calls.some((c) => c.m === "DELETE"));
  h = harness({ positions: [pos()], openOrders: null }); r = await h.run();
  assert.equal(orders(h).length, 0); assert.ok(r.alerts.some((a) => a.code === "open_orders_unavailable"));
  h = harness({ positions: [pos()], kill: true }); r = await h.run();
  assert.equal(orders(h).length, 0); assert.ok(r.alerts.some((a) => a.code === "tpsl_blocked_by_kill_switch"));
});

test("monitor raises liquidation-distance alerts and is a no-op when disabled", async () => {
  const h = harness({ positions: [pos({ liquidationPrice: "95" })], audit: [entry()], openOrders: [{ symbol: "BTCUSDT", type: "STOP_MARKET", side: "SELL", closePosition: true }] }), r = await h.run();
  assert.ok(r.alerts.some((a) => a.code === "liquidation_distance" && a.level === "critical"));
  const d = harness({ positions: [pos()], enabled: false }), rd = await d.run();
  assert.equal(rd.ran, false); assert.equal(rd.reason, "futures_disabled"); assert.equal(d.calls.length, 0);
});
