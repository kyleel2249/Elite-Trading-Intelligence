import test from "node:test";
import assert from "node:assert/strict";
import { advanceTrail, tpslActivation, tpslConfig, tpslFloor } from "./trade-desk/tpsl.ts";
import { enforceLiveTpsl } from "./trade-desk/tpsl-live.ts";

const C = tpslConfig();

test("TPSL floor is past breakeven and charges, and arming can never put the stop below it", () => {
  for (const [side, d] of [["long", 1], ["short", -1]] as const) {
    assert.ok((tpslFloor(100, side, C) - 100) * d >= 0.35 - 1e-9);
    const at = tpslActivation(100, side, C);
    assert.equal(advanceTrail(null, 100, side, at - d * 0.01, C).stop, null);
    const armed = advanceTrail(null, 100, side, at + d * 0.01, C);
    assert.ok((armed.stop! - tpslFloor(100, side, C)) * d >= 0);
    const back = advanceTrail(armed, 100, side, 100 - d * 5, C);
    assert.equal(back.stop, armed.stop, "a fall never loosens it");
    assert.equal(advanceTrail(armed, 120, side, 120, C).stop, null, "a new average entry starts again");
  }
  assert.equal(tpslConfig({ ETI_TPSL_CALLBACK_PCT: "99" }).callbackPct, 0.5, "out-of-range settings fall back");
});

function harness(position: any, plans: any[], over: Record<string, string> = {}) {
  const posts: { path: string; body: any }[] = [], kv = new Map<string, string>();
  const env: any = { ETI_BITGET_LIVE_ENABLED: "true", ETI_BITGET_EGRESS_VERIFIED: "true", BITGET_API_KEY: "k", BITGET_API_SECRET: "s", BITGET_API_PASSPHRASE: "p",
    ETI_EXECUTION_LOG: { put: async (k: string, v: string) => { kv.set(k, v); } }, ...over };
  const ok = (data: unknown) => Response.json({ code: "00000", data });
  const fetchImpl = (async (input: any, init?: any) => {
    const u = String(input);
    if (init?.method === "POST") { posts.push({ path: new URL(u).pathname, body: JSON.parse(init.body) }); return ok({ orderId: "1" }); }
    if (u.includes("/position/all-position")) return ok(u.includes("USDT-FUTURES") ? [position] : []);
    if (u.includes("orders-plan-pending")) return ok({ entrustedList: plans });
    if (u.includes("/contracts")) return ok([{ pricePlace: "1", priceEndStep: "1" }]);
    return ok([]);
  }) as typeof fetch;
  return { posts, kv, run: () => enforceLiveTpsl(env, { fetchImpl, now: () => 1_700_000_000_000 }) };
}
const position = { symbol: "BTCUSDT", holdSide: "long", total: "0.5", openPriceAvg: "60000", markPrice: "59000", marginCoin: "USDT", posMode: "one_way_mode" };
const stopLoss = { symbol: "BTCUSDT", planType: "loss_plan", triggerPrice: "58000", orderId: "77" };

test("live pass places a trailing order past breakeven and charges, then removes the stop loss and audits it", async () => {
  const h = harness(position, [stopLoss]), out = await h.run();
  assert.deepEqual(out.map((a) => a.action), ["trailing_placed", "stop_loss_removed"]);
  const [place, cancel] = h.posts;
  assert.match(place.path, /place-tpsl-order$/); assert.equal(place.body.planType, "moving_plan"); assert.equal(place.body.holdSide, "buy"); assert.equal(place.body.size, "0.5"); assert.equal(place.body.rangeRate, "0.50");
  assert.ok(Number(place.body.triggerPrice) * 0.995 >= 60000 * 1.0035);
  assert.match(cancel.path, /cancel-plan-order$/); assert.deepEqual(cancel.body.orderIdList, [{ orderId: "77" }]);
  assert.match([...h.kv.values()][0], /58000/);
});

test("live pass is idempotent, respects the kill switch, and does nothing when live trading is off", async () => {
  const good = { symbol: "BTCUSDT", planType: "moving_plan", triggerPrice: "60600", callbackRatio: "0.5", size: "0.5", orderId: "5" };
  let h = harness(position, [good]); assert.deepEqual(await h.run(), []); assert.equal(h.posts.length, 0); assert.equal(h.kv.size, 0);
  h = harness(position, [stopLoss], { ETI_KILL_SWITCH: "true" }); await h.run();
  assert.deepEqual(h.posts.map((p) => p.body.planType), ["moving_plan"], "protection is added but nothing is cancelled");
  h = harness(position, [stopLoss], { ETI_BITGET_LIVE_ENABLED: "false" }); await h.run(); assert.equal(h.posts.length, 0);
});
