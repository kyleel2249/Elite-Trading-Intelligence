import test from "node:test";
import assert from "node:assert/strict";
import { PAIR_PROFILES, activeTradingSessions, closedCandles } from "./strategy/pair-engine.ts";

test("JP SIGMA profiles use 1m execution with 15m/1h context for scalping", () => {
  assert.equal(PAIR_PROFILES.scalping.executionTimeframe, "1m");
  assert.deepEqual(PAIR_PROFILES.scalping.contextTimeframes, ["15m", "1h"]);
  assert.equal(PAIR_PROFILES.scalping.minimumRewardRisk, 2);
  assert.equal(PAIR_PROFILES.scalping.minimumSetupScore, 75);
});

test("JP SIGMA profiles use 15m execution with 1h/4h context for day trading", () => {
  assert.equal(PAIR_PROFILES.day_trading.executionTimeframe, "15m");
  assert.deepEqual(PAIR_PROFILES.day_trading.contextTimeframes, ["1h", "4h"]);
  assert.equal(PAIR_PROFILES.day_trading.minimumRewardRisk, 2);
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
