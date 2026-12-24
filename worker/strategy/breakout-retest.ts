import type { Kline } from "../market.ts";
import { lastAtr } from "../analysis/atr.ts";

export interface BreakoutRetestPlan {
  direction: "BUY" | "SELL";
  entry: number;
  stopLoss: number;
  target: number;
  rewardRisk: number;
  breakoutLevel: number;
  breakoutAt: number;
  retestAt: number;
  source: "20_bar_range_breakout_retest";
  evidence: string[];
}

/**
 * Detect a completed-candle range breakout followed by a successful retest.
 * Requires displacement, relative volume, a reclaim/hold of the broken level,
 * and a measured-move target of at least 2R. No forming candles are accepted.
 */
export function detectBreakoutRetest(rows: Kline[], minimumRewardRisk = 2): BreakoutRetestPlan | null {
  if (rows.length < 40) return null;
  const n = rows.length, retest = rows[n - 1], priorRetest = rows[n - 2];
  const atr = lastAtr(rows);
  if (!(atr > 0)) return null;
  const averageVolume = rows.slice(-21, -1).reduce((sum, r) => sum + Math.max(0, r[5]), 0) / 20;
  const relativeVolume = averageVolume > 0 ? retest[5] / averageVolume : 0;
  const tolerance = atr * 0.2;
  for (let i = n - 2; i >= Math.max(20, n - 7); i--) {
    const breakout = rows[i], range = rows.slice(i - 20, i);
    const rangeHigh = Math.max(...range.map(r => r[2]));
    const rangeLow = Math.min(...range.map(r => r[3]));
    const rangeHeight = rangeHigh - rangeLow;
    if (!(rangeHeight > 0)) continue;
    const breakoutAtr = lastAtr(rows.slice(0, i + 1));
    if (!(breakoutAtr > 0)) continue;
    const body = Math.abs(breakout[4] - breakout[1]);
    const priorAverageVolume = range.reduce((sum, r) => sum + Math.max(0, r[5]), 0) / range.length;
    const breakoutVolume = priorAverageVolume > 0 ? breakout[5] / priorAverageVolume : 0;
    const bullishBreak = breakout[4] > rangeHigh && breakout[4] > breakout[1] && body >= breakoutAtr * 0.8 && breakoutVolume >= 1.2;
    const bearishBreak = breakout[4] < rangeLow && breakout[4] < breakout[1] && body >= breakoutAtr * 0.8 && breakoutVolume >= 1.2;
    if (bullishBreak && retest[3] <= rangeHigh + tolerance && retest[4] > rangeHigh && retest[4] > retest[1] && priorRetest[4] >= rangeHigh) {
      const entry = retest[4], stopLoss = retest[3] - atr * 0.15, target = rangeHigh + rangeHeight;
      const risk = entry - stopLoss, rewardRisk = risk > 0 ? (target - entry) / risk : 0;
      if (rewardRisk >= minimumRewardRisk) return { direction: "BUY", entry, stopLoss, target, rewardRisk: Number(rewardRisk.toFixed(2)), breakoutLevel: rangeHigh, breakoutAt: breakout[0], retestAt: retest[0], source: "20_bar_range_breakout_retest", evidence: ["Completed candle closed above the prior 20-bar range high with displacement.", "Breakout volume exceeded 1.2x the preceding 20-bar average.", "Latest completed candle retested and held the broken range high.", "Measured-move target provides at least " + minimumRewardRisk + "R."] };
    }
    if (bearishBreak && retest[2] >= rangeLow - tolerance && retest[4] < rangeLow && retest[4] < retest[1] && priorRetest[4] <= rangeLow) {
      const entry = retest[4], stopLoss = retest[2] + atr * 0.15, target = rangeLow - rangeHeight;
      const risk = stopLoss - entry, rewardRisk = risk > 0 ? (entry - target) / risk : 0;
      if (rewardRisk >= minimumRewardRisk) return { direction: "SELL", entry, stopLoss, target, rewardRisk: Number(rewardRisk.toFixed(2)), breakoutLevel: rangeLow, breakoutAt: breakout[0], retestAt: retest[0], source: "20_bar_range_breakout_retest", evidence: ["Completed candle closed below the prior 20-bar range low with displacement.", "Breakout volume exceeded 1.2x the preceding 20-bar average.", "Latest completed candle retested and rejected the broken range low.", "Measured-move target provides at least " + minimumRewardRisk + "R."] };
    }
  }
  return null;
}
