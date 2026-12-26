/**
 * Loss limits for live orders placed by anonymous callers while ETI_OPEN_TRADING is on. They protect the exchange
 * account without asking anyone to sign in. Agents, MFA administrators and the API token are not limited here.
 * The price is read by the Worker: a caller's referencePrice is never trusted for sizing.
 */
import { getMarketData, type Ticker } from "./market.ts";
import { acquireLock, type LockDB } from "./execution-lock.ts";

export interface PublicLimitEnv {
  ETI_PUBLIC_MAX_NOTIONAL_USDT?: string; ETI_PUBLIC_MAX_LEVERAGE?: string; ETI_PUBLIC_MAX_LIVE_ORDERS_PER_DAY?: string;
  ETI_EXECUTION_LOG?: any;
  ETI_PORTFOLIO_DB?: any;
}
export type PriceOf = (symbol: string) => Promise<number | null>;
export type PublicCheck = { ok: true; body: any } | { ok: false; status: number; error: string; message: string };

const DAY_MS = 86_400_000;

/**
 * Claims one of the day's order slots in D1. A single INSERT decides the winner, so parallel requests cannot exceed
 * the cap the way a KV read-then-write counter can.
 */
async function claimSlot(db: LockDB, day: string, from: number, perDay: number, now: number): Promise<boolean> {
  for (let slot = from; slot < perDay; slot++) {
    if (await acquireLock(db, `public-live:${day}:${slot}`, 2 * DAY_MS, now)) return true;
  }
  return false;
}

const positive = (v: unknown, fallback: number) => { const n = Number(v ?? fallback); return Number.isFinite(n) && n >= 0 ? n : fallback; };

async function bitgetPrice(symbol: string, market: string): Promise<number | null> {
  try {
    const futures = market.endsWith("futures");
    const r = await getMarketData("ticker", { symbol, interval: "1m", limit: 1, market: futures ? "futures" : "spot" }, [futures ? "bitget_mix" : "bitget"]);
    const price = Number((r.data as Ticker).lastPrice);
    return price > 0 ? price : null;
  } catch { return null; }
}

export async function checkPublicLiveOrder(env: PublicLimitEnv, body: any, now: number, priceOf?: PriceOf): Promise<PublicCheck> {
  const refuse = (status: number, error: string, message: string): PublicCheck => ({ ok: false, status, error, message });
  const market = String(body?.bitgetMarket ?? body?.market ?? "spot"), futures = market.endsWith("futures");
  // A reduce-only futures close can only shrink a position, so it is never limited.
  if (body?.broker === "bitget" && futures && body?.tradeSide === "close" && body?.reduceOnly === true) return { ok: true, body };

  const perDay = positive(env.ETI_PUBLIC_MAX_LIVE_ORDERS_PER_DAY, 20);
  const kv = env.ETI_EXECUTION_LOG;
  if (!kv) return refuse(503, "audit_log_not_configured", "Live orders need the audit log.");
  const day = new Date(now).toISOString().slice(0, 10), key = "public:live:" + day;
  const used = Number(await kv.get(key)) || 0;
  const limitReached = () => refuse(429, "public_daily_limit", `The public limit of ${perDay} live orders a day has been reached.`);
  if (used >= perDay) return limitReached();

  let next = body;
  if (body?.broker === "bitget") {
    const maxLeverage = Math.max(1, positive(env.ETI_PUBLIC_MAX_LEVERAGE, 3));
    if (futures && !(Number(body?.leverage ?? 1) <= maxLeverage)) return refuse(400, "public_leverage_limit", `Public orders are limited to ${maxLeverage}x leverage.`);
    const symbol = String(body?.symbol ?? "").trim().toUpperCase();
    const price = await (priceOf ? priceOf(symbol) : bitgetPrice(symbol, market));
    if (!price) return refuse(503, "price_unavailable", "The Worker could not read a market price, so the order size cannot be checked.");
    const quoteBuy = !futures && body?.type !== "limit" && String(body?.side).toLowerCase() === "buy";
    const notional = quoteBuy ? Number(body?.quoteAmount) : Number(body?.quantity) * Math.max(price, Number(body?.limitPrice) || 0);
    const maxNotional = positive(env.ETI_PUBLIC_MAX_NOTIONAL_USDT, 100);
    if (!(notional > 0) || notional > maxNotional) return refuse(400, "public_notional_limit", `Public live orders are limited to ${maxNotional} USDT each.`);
    next = { ...body, referencePrice: price, referencePriceTimestamp: now };
  }
  const db = env.ETI_PORTFOLIO_DB;
  if (db && typeof db.prepare === "function") {
    try {
      if (!(await claimSlot(db, day, used, Math.floor(perDay), now))) return limitReached();
    } catch { return refuse(503, "order_limit_unavailable", "The daily order limit could not be checked, so no order was sent."); }
  }
  await kv.put(key, String(used + 1), { expirationTtl: 172800 });
  return { ok: true, body: next };
}
