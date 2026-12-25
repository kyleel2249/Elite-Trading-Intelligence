import test from "node:test";
import assert from "node:assert/strict";
import { evaluateSymbol, runPaperCycle } from "./paper-api.ts";

test("the retired generic paper scheduler is a no-op and performs no KV access", async () => {
  const result = await runPaperCycle({} as any, { now: () => 1_900_000_000_000 });
  assert.equal(result.ran, false);
  assert.equal(result.reason, "legacy_generic_paper_cycle_retired");
  assert.deepEqual(result.items, []);
});

test("generic paper strategy execution is refused before market data or paper state is read", async () => {
  const result = await evaluateSymbol({} as any, {} as any, "XAUUSDT", "intraday", true, 1_900_000_000_000, false);
  assert.equal(result.status, 403);
  assert.equal(result.body.error, "legacy_autonomous_trader_retired");
  assert.equal(result.body.submitsOrder, false);
});

test("off-scope generic paper strategy execution is also refused before market data", async () => {
  const result = await evaluateSymbol({} as any, {} as any, "BTCUSDT", "intraday", true, 1_900_000_000_000, false);
  assert.equal(result.status, 403);
  assert.equal(result.body.error, "legacy_autonomous_trader_retired");
});
