/**
 * TPSL = Trailing Profit Stop Loss. It is the only stop this app places or runs.
 *
 * It does nothing while a position is at a loss or only just in profit. It arms once the price has moved far enough that the
 * trailing level is already past breakeven plus every charge, then only ever moves further into profit.
 * A price gap or slippage can still fill worse than the trigger level.
 */
export interface TpslConfig { callbackPct: number; costPct: number; minProfitPct: number }

const pct = (v: unknown, fallback: number, max: number) => { const n = Number(v); return v !== undefined && v !== "" && n > 0 && n <= max ? n : fallback; };

/** costPct is the whole round trip: entry and exit fees, slippage and a funding allowance. */
export function tpslConfig(env: any = {}): TpslConfig {
  return {
    callbackPct: pct(env.ETI_TPSL_CALLBACK_PCT, 0.5, 10),
    costPct: pct(env.ETI_TPSL_COST_PCT, 0.25, 10),
    minProfitPct: pct(env.ETI_TPSL_MIN_PROFIT_PCT, 0.1, 10),
  };
}

export type Side = "long" | "short";
const dirOf = (side: Side) => (side === "long" ? 1 : -1);

/** Worst level the TPSL may sit at: breakeven plus charges plus the minimum profit. */
export const tpslFloor = (entry: number, side: Side, c: TpslConfig) => entry * (1 + (dirOf(side) * (c.costPct + c.minProfitPct)) / 100);

/** Price the market must reach before the TPSL arms, so that one callback below it is still at or past the floor. */
export const tpslActivation = (entry: number, side: Side, c: TpslConfig) => tpslFloor(entry, side, c) / (1 - (dirOf(side) * c.callbackPct) / 100);

export const beyondFloor = (price: number, entry: number, side: Side, c: TpslConfig) => (price - tpslFloor(entry, side, c)) * dirOf(side) >= 0;

export interface Trail { entry: number; best: number; stop: number | null }

/** Feed the most favourable price seen (bar high for a long, low for a short). The stop only ratchets toward profit. */
export function advanceTrail(prev: Trail | null | undefined, entry: number, side: Side, price: number, c: TpslConfig): Trail {
  const d = dirOf(side), kept = prev && Math.abs(prev.entry - entry) <= entry * 1e-9 ? prev : null;
  const best = kept ? (d > 0 ? Math.max(kept.best, price) : Math.min(kept.best, price)) : price;
  if ((best - tpslActivation(entry, side, c)) * d < -entry * 1e-12) return { entry, best, stop: null };
  const floor = tpslFloor(entry, side, c), trail = best * (1 - (d * c.callbackPct) / 100);
  let stop = d > 0 ? Math.max(floor, trail) : Math.min(floor, trail);
  if (kept?.stop) stop = d > 0 ? Math.max(stop, kept.stop) : Math.min(stop, kept.stop);
  return { entry, best, stop };
}

export const describeTrail = (t: Trail | null | undefined, entry: number, side: Side, c: TpslConfig) =>
  t?.stop
    ? `TPSL armed: exits at ${+t.stop.toPrecision(8)}, trailing ${c.callbackPct}% behind the best price`
    : `TPSL waiting: arms at ${+tpslActivation(entry, side, c).toPrecision(8)} (beyond breakeven and charges)`;
