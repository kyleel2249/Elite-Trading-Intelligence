import type { Kline } from "../market.ts";

export type Style = "scalping" | "day_trading";
export interface PairProfile {
  style: Style;
  executionTimeframe: "1m" | "15m";
  contextTimeframes: readonly string[];
  minimumRewardRisk: 2;
  minimumSetupScore: 75;
  sessionConfirmation: "london_or_new_york";
  maxTradeAgeMs: number;
  minTapeTrades: number;
  maxSpreadBps: number;
}
export const PAIR_PROFILES: Record<Style, PairProfile> = {
  scalping: { style: "scalping", executionTimeframe: "1m", contextTimeframes: ["15m", "1h"], minimumRewardRisk: 2, minimumSetupScore: 75, sessionConfirmation: "london_or_new_york", maxTradeAgeMs: 15_000, minTapeTrades: 20, maxSpreadBps: 12 },
  day_trading: { style: "day_trading", executionTimeframe: "15m", contextTimeframes: ["1h", "4h"], minimumRewardRisk: 2, minimumSetupScore: 75, sessionConfirmation: "london_or_new_york", maxTradeAgeMs: 60_000, minTapeTrades: 20, maxSpreadBps: 20 },
};

function localClock(now: number, timeZone: string) {
  const parts = new Intl.DateTimeFormat("en-GB", { timeZone, weekday: "short", hour: "2-digit", minute: "2-digit", hourCycle: "h23" }).formatToParts(new Date(now));
  const v = Object.fromEntries(parts.map(p => [p.type, p.value]));
  return { weekday: ["Mon", "Tue", "Wed", "Thu", "Fri"].includes(v.weekday), minutes: Number(v.hour) * 60 + Number(v.minute) };
}
/** DST-correct cash-session confirmation; the session clock is local to each financial centre. */
export function activeTradingSessions(now = Date.now()): string[] {
  const windows = [["London", "Europe/London"], ["New York", "America/New_York"]] as const;
  return windows.filter(([, tz]) => {
    const p = localClock(now, tz);
    return p.weekday && p.minutes >= 8 * 60 && p.minutes < 17 * 60;
  }).map(([name]) => name);
}
export const INTERVAL_MS: Record<string, number> = { "1m": 60_000, "3m": 180_000, "5m": 300_000, "15m": 900_000, "30m": 1_800_000, "1h": 3_600_000, "4h": 14_400_000 };
export function closedCandles(rows: Kline[], interval: string, now: number): Kline[] {
  const duration = INTERVAL_MS[interval];
  if (!duration) return [];
  return rows.filter(row => Number.isFinite(row[0]) && row[0] + duration <= now).sort((a,b) => a[0] - b[0]).slice(-300);
}
