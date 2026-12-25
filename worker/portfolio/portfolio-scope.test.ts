import test from "node:test";
import assert from "node:assert/strict";
import { placeInternal } from "./engine.ts";
import { placeBitgetLiveOrder } from "../bitget/trading.ts";
import { placeOandaLiveOrder } from "../oanda.ts";

test("internal paper engine refuses symbols outside Gold, GBP and EUR before storage or pricing", async () => {
  const result = await placeInternal({} as any, {} as any, { symbol: "BTCUSDT", clientOrderId: "scope-test" } as any, 1);
  assert.equal(result.ok, false);
  assert.equal(result.status, 403);
  assert.equal(result.code, "portfolio_not_enabled");
});

test("Bitget live adapter refuses unsupported symbols before contacting the exchange", async () => {
  let calls = 0;
  const response = await placeBitgetLiveOrder({} as any, { symbol: "BTCUSDT" }, {
    fetchImpl: async () => { calls++; throw new Error("must not contact exchange"); },
    now: () => 1,
  });
  assert.equal(response.status, 403);
  assert.equal(calls, 0);
});

test("OANDA live adapter refuses unsupported symbols before contacting the broker", async () => {
  let calls = 0;
  const response = await placeOandaLiveOrder({} as any, { symbol: "BTCUSDT" }, {
    fetchImpl: async () => { calls++; throw new Error("must not contact broker"); },
    now: () => 1,
  } as any);
  assert.equal(response.status, 403);
  assert.equal(calls, 0);
});
