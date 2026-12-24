import test from "node:test";
import assert from "node:assert/strict";
import { PAIR_PROFILES, activeTradingSessions, closedCandles } from "./profiles.ts";
import { detectBreakoutRetest } from "./breakout-retest.ts";

test("JP SIGMA profiles use 1m execution with 15m/1h context for scalping", () => {
  assert.equal(PAIR_PROFILES.scalping.executionTimeframe, "1m");
  assert.deepEqual(PAIR_PROFILES.scalping.contextTimeframes, ["15m", "1h"]);
  assert.equal(PAIR_PROFILES.scalping.minimumRewardRisk, 2);
  assert.equal(PAIR_PROFILES.scalping.minimumSetupScore, 75);
  assert.equal(PAIR_PROFILES.scalping.minTapeTrades, 20);
  assert.equal(PAIR_PROFILES.scalping.maxTradeAgeMs, 15_000);
  assert.equal(PAIR_PROFILES.scalping.maxSpreadBps, 12);
});

test("JP SIGMA profiles use 15m execution with 1h/4h context for day trading", () => {
  assert.equal(PAIR_PROFILES.day_trading.executionTimeframe, "15m");
  assert.deepEqual(PAIR_PROFILES.day_trading.contextTimeframes, ["1h", "4h"]);
  assert.equal(PAIR_PROFILES.day_trading.minimumRewardRisk, 2);
  assert.equal(PAIR_PROFILES.day_trading.maxTradeAgeMs, 60_000);
  assert.equal(PAIR_PROFILES.day_trading.maxSpreadBps, 20);
});

test("London and New York session checks respect daylight-saving local clocks", () => {
  assert.deepEqual(activeTradingSessions(Date.parse("2026-12-24T10:00:00Z")), ["London"]);
  assert.deepEqual(activeTradingSessions(Date.parse("2026-07-06T12:30:00Z")), ["London", "New York"]);
  assert.deepEqual(activeTradingSessions(Date.parse("2026-12-26T12:00:00Z")), []);
});

test("only fully closed candles are admitted to pair-strategy analysis", () => {
  const rows: any[] = [
    [1_000, 10, 12, 9, 11, 100],
    [61_000, 11, 13, 10, 12, 100],
    [121_000, 12, 14, 11, 13, 100],
  ];
  assert.deepEqual(closedCandles(rows, "1m", 181_000).map(x => x[0]), [1_000, 61_000, 121_000]);
  assert.deepEqual(closedCandles(rows, "1m", 180_999).map(x => x[0]), [1_000, 61_000]);
});

test("breakout-retest requires displacement, volume, a held retest and at least 2R", () => {
  const rows: any[] = Array.from({ length: 40 }, (_, i) => [1_000 + i * 60_000, 100, 100.5, 99.5, 100, 100]);
  rows[18] = [1_000 + 18 * 60_000, 100, 105, 100, 101, 100];
  rows[19] = [1_000 + 19 * 60_000, 99, 100, 95, 99, 100];
  rows[38] = [1_000 + 38 * 60_000, 100, 107, 99, 106, 200];
  rows[39] = [1_000 + 39 * 60_000, 105.2, 107, 104.8, 106.2, 130];
  const plan = detectBreakoutRetest(rows, 2);
  assert.ok(plan);
  assert.equal(plan.direction, "BUY");
  assert.equal(plan.breakoutLevel, 105);
  assert.ok(plan.rewardRisk >= 2);
  assert.equal(plan.retestAt, rows[39][0]);
});

test("breakout without a completed retest does not produce a setup", () => {
  const rows: any[] = Array.from({ length: 40 }, (_, i) => [1_000 + i * 60_000, 100, 100.5, 99.5, 100, 100]);
  rows[18] = [1_000 + 18 * 60_000, 100, 105, 100, 101, 100];
  rows[19] = [1_000 + 19 * 60_000, 99, 100, 95, 99, 100];
  rows[38] = [1_000 + 38 * 60_000, 100, 107, 99, 106, 200];
  rows[39] = [1_000 + 39 * 60_000, 106, 108, 105.8, 107.5, 130];
  assert.equal(detectBreakoutRetest(rows, 2), null);
});
