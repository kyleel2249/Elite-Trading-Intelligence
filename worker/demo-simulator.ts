/**
 * Credential-free Demo venue.
 * Uses public market prices and keeps simulated futures positions, fills and P&L in the execution KV.
 * It never contacts a broker. Exits: manual close (full or partial), stop and take-profit.
 */
import { authenticate, sameOrigin } from "./auth/session.ts";
import { loadMinuteBars } from "./algo/market-inputs.ts";
import { TRADING_SYMBOLS } from "./agents/portfolio-config.ts";

type KV = { get(k: string): Promise<string | null>; put(k: string, v: string, o?: any): Promise<void>; delete?(k: string): Promise<void> };
export type DemoEnv = { ETI_EXECUTION_LOG?: KV; ETI_KILL_SWITCH?: string; ETI_EXECUTION_TOKEN?: string };
export type PriceOf = (symbol: string) => Promise<number | null>;
export interface DemoPosition {
  symbol: string; direction: "long" | "short"; quantity: number; entryPrice: number; markPrice: number; unrealizedPnl: number; entryFee: number; leverage: number;
  stop: number | null; takeProfit: number | null; openedAt: string; agentId: string; strategyId: string; clientOrderId: string;
}
export interface DemoTrade { ref: string; symbol: string; side: "buy" | "sell"; entry: number; exit: number; qty: number; openedAt: number; closedAt: number; gross: number; fees: number; net: number; agent: string; strategy: string; reason: string }

export const DEMO_STARTING_BALANCE = 10_000;
const FEE_RATE = 0.0006, SLIPPAGE_BPS = 2, LIMIT_TOLERANCE_BPS = 10, TTL = { expirationTtl: 60 * 60 * 24 * 180 };
const ACCOUNT_KEY = "demo-sim:account";
const positionKey = (symbol: string) => "demo-sim:position:" + symbol;
const json = (v: unknown) => JSON.stringify(v);
const reply = (v: unknown, status = 200) => new Response(json(v), { status, headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store", "x-content-type-options": "nosniff" } });
const n = (v: unknown) => (v !== null && v !== "" && Number.isFinite(Number(v)) ? Number(v) : NaN);
const sign = (p: { direction: "long" | "short" }) => (p.direction === "long" ? 1 : -1);
const refused = (error: string, status: number, extra: Record<string, unknown> = {}) => reply({ error, simulated: true, broker_contacted: false, ...extra }, status);
export const marketPrice = (env: any): PriceOf => async (symbol) => { try { const p = Number((await loadMinuteBars(env, symbol, null, Date.now())).price); return p > 0 ? p : null; } catch { return null; } };

async function read<T>(kv: KV, key: string, fallback: T): Promise<T> {
  const raw = await kv.get(key);
  if (!raw) return fallback;
  try { return JSON.parse(raw) as T; } catch { return fallback; }
}
const readAccount = (kv: KV) => read<{ closed: DemoTrade[] }>(kv, ACCOUNT_KEY, { closed: [] });
const readPosition = async (kv: KV, symbol: string) => {
  const p = await read<DemoPosition | null>(kv, positionKey(symbol), null);
  return p && p.quantity > 0 ? p : null;
};
/** An emptied key, so this also works with stores that have no delete. */
const dropPosition = (kv: KV, symbol: string) => kv.put(positionKey(symbol), "null", { expirationTtl: 60 });

async function record(kv: KV, oid: string, at: string, value: Record<string, unknown>) {
  await kv.put("demo-sim:order:" + oid, json(value), TTL);
  await kv.put("exec:demo:id:" + oid, "executed", TTL);
  await kv.put("order:" + at + ":demo:" + oid, json(value), TTL);
}

export async function demoPositions(env: DemoEnv, priceOf?: PriceOf): Promise<DemoPosition[]> {
  const kv = env.ETI_EXECUTION_LOG;
  if (!kv) return [];
  const held = (await Promise.all(TRADING_SYMBOLS.map((s) => readPosition(kv, s)))).filter((p): p is DemoPosition => !!p);
  if (!priceOf) return held;
  return Promise.all(held.map(async (p) => {
    const mark = await priceOf(p.symbol);
    return mark ? { ...p, markPrice: mark, unrealizedPnl: (mark - p.entryPrice) * p.quantity * sign(p) } : p;
  }));
}

export async function demoState(env: DemoEnv, priceOf?: PriceOf) {
  const kv = env.ETI_EXECUTION_LOG;
  const positions = await demoPositions(env, priceOf);
  const closed = kv ? (await readAccount(kv)).closed : [];
  const realized = closed.reduce((s, t) => s + t.net, 0);
  const unrealized = positions.reduce((s, p) => s + p.unrealizedPnl, 0);
  const openFees = positions.reduce((s, p) => s + p.entryFee, 0);
  const usedMargin = positions.reduce((s, p) => s + (p.entryPrice * p.quantity) / p.leverage, 0);
  const balance = DEMO_STARTING_BALANCE + realized - openFees, equity = balance + unrealized;
  return {
    simulated: true as const, currency: "USDT",
    account: { startingBalance: DEMO_STARTING_BALANCE, balance, equity, available: Math.max(0, equity - usedMargin), usedMargin, realized, unrealized, trades: closed.length,
      winRate: closed.length ? (closed.filter((t) => t.net > 0).length / closed.length) * 100 : null },
    positions, closed,
  };
}

/** Closes all or part of a simulated position at `price`, with exit slippage and fee. Returns null when nothing is held. */
async function settle(kv: KV, symbol: string, price: number, reason: string, now: number, quantity?: number, oid?: string) {
  const p = await readPosition(kv, symbol);
  if (!p) return null;
  const qty = quantity && quantity > 0 ? Math.min(quantity, p.quantity) : p.quantity;
  const exit = price * (1 - (sign(p) * SLIPPAGE_BPS) / 10_000);
  const entryFee = p.entryFee * (qty / p.quantity), exitFee = exit * qty * FEE_RATE;
  const gross = (exit - p.entryPrice) * qty * sign(p), net = gross - entryFee - exitFee;
  const id = oid ?? ("x" + now.toString(36) + symbol.slice(0, 6)).slice(0, 36);
  const at = new Date(now).toISOString();
  const trade: DemoTrade = { ref: "sim:" + id, symbol, side: p.direction === "long" ? "buy" : "sell", entry: p.entryPrice, exit, qty, openedAt: Date.parse(p.openedAt), closedAt: now, gross, fees: entryFee + exitFee, net, agent: p.agentId, strategy: p.strategyId, reason };
  const account = await readAccount(kv);
  account.closed = [...account.closed, trade].slice(-500);
  await kv.put(ACCOUNT_KEY, json(account), TTL);
  const remaining = p.quantity - qty;
  const position = remaining > p.quantity * 1e-9 ? { ...p, quantity: remaining, entryFee: p.entryFee - entryFee, unrealizedPnl: (price - p.entryPrice) * remaining * sign(p), markPrice: price } : null;
  if (position) await kv.put(positionKey(symbol), json(position), TTL); else await dropPosition(kv, symbol);
  const side = p.direction === "long" ? "sell" : "buy";
  const fill = { id: "sim-" + id, orderId: "sim-" + id, symbol, side, quantity: qty, price: exit, notional: exit * qty, fee: exitFee, feeRate: FEE_RATE, slippageBps: SLIPPAGE_BPS, filledAt: at };
  const value = { ok: true, outcome: "filled", broker: "eti_demo_simulator", mode: "demo", environment: "bitget_demo", simulated: true, exchangeOrderPlaced: false, brokerContacted: false,
    clientOrderId: id, symbol, side, quantity: qty, referencePrice: price, reduceOnly: true, tradeSide: "close", order: fill, fill, position, trade, reason, at, executedAt: at };
  await record(kv, id, at, value);
  return value;
}

export async function placeDemoSimulatedOrder(env: DemoEnv, body: any, now = Date.now()) {
  const kv = env.ETI_EXECUTION_LOG;
  if (!kv) return reply({ error: "demo_storage_unavailable", broker_contacted: false }, 503);
  if (env.ETI_KILL_SWITCH === "true") return refused("execution_disabled", 423);
  const symbol = String(body?.symbol ?? "").toUpperCase(), side = String(body?.side ?? "").toLowerCase();
  const qty = n(body?.quantity), ref = n(body?.referencePrice), oid = String(body?.clientOrderId ?? "");
  if (!/^[A-Z0-9._-]{2,24}$/.test(symbol) || !["buy", "sell"].includes(side) || !(qty > 0) || !(ref > 0) || !/^[A-Za-z0-9_-]{8,36}$/.test(oid))
    return refused("invalid_demo_order", 400);
  if (await kv.get("demo-sim:order:" + oid)) return refused("duplicate_client_order_id", 409);
  const open = await readPosition(kv, symbol);
  if (body?.tradeSide === "close" || body?.reduceOnly === true) {
    if (!open || (open.direction === "long") !== (side === "sell")) return refused("no_matching_demo_position", 409, { symbol });
    return reply(await settle(kv, symbol, ref, "manual close", now, qty, oid), 201);
  }
  if (open) return refused("demo_position_already_open", 409, { symbol });
  // The simulator fills immediately, so a limit order the market has not reached is refused instead of filled at a better price.
  const limit = n(body?.limitPrice);
  if (body?.type === "limit" && limit > 0 && (side === "buy" ? ref > limit * (1 + LIMIT_TOLERANCE_BPS / 10_000) : ref < limit * (1 - LIMIT_TOLERANCE_BPS / 10_000)))
    return refused("demo_limit_not_reached", 409, { symbol, marketPrice: ref, limitPrice: limit });
  const direction = side === "buy" ? "long" as const : "short" as const, d = direction === "long" ? 1 : -1;
  const fillPrice = ref * (1 + (d * SLIPPAGE_BPS) / 10_000);
  const leverage = Math.max(1, Math.min(20, Math.floor(n(body?.leverage) || 1)));
  const notional = fillPrice * qty, fee = notional * FEE_RATE;
  const { account } = await demoState(env);
  if (notional / leverage + fee > account.available) return refused("demo_insufficient_balance", 409, { available: account.available, required: notional / leverage + fee });
  // Only levels on the correct side of the fill are kept, so a bad plan can never close the trade at once.
  const level = (v: unknown, towardProfit: boolean) => { const x = n(v); return x > 0 && (x - fillPrice) * d * (towardProfit ? 1 : -1) > 0 ? x : null; };
  const at = new Date(now).toISOString();
  const fill = { id: "sim-" + oid, orderId: "sim-" + oid, symbol, side, quantity: qty, price: fillPrice, notional, fee, feeRate: FEE_RATE, slippageBps: SLIPPAGE_BPS, filledAt: at };
  const position: DemoPosition = { symbol, direction, quantity: qty, entryPrice: fillPrice, markPrice: ref, unrealizedPnl: (ref - fillPrice) * qty * d, entryFee: fee, leverage,
    stop: level(body?.plan?.stop, false), takeProfit: level(body?.plan?.tp1, true), openedAt: at, clientOrderId: oid,
    agentId: String(body?.executionSource?.actorId ?? "manual"), strategyId: String(body?.executionSource?.strategyId ?? "demo") };
  const value = { ok: true, outcome: "filled", broker: "eti_demo_simulator", mode: "demo", environment: "bitget_demo", simulated: true, exchangeOrderPlaced: false, brokerContacted: false,
    brokerOrderId: fill.orderId, clientOrderId: oid, symbol, side, quantity: qty, referencePrice: ref, order: fill, fill, position, executionSource: body?.executionSource ?? null, at, executedAt: at };
  await kv.put(positionKey(symbol), json(position), TTL);
  await record(kv, oid, at, value);
  return reply(value, 201);
}

/** Closes every position whose stop or take-profit the current price has reached. Runs from the one-minute cron. */
export async function sweepDemoPositions(env: DemoEnv, priceOf: PriceOf, now = Date.now()) {
  const kv = env.ETI_EXECUTION_LOG, closed: string[] = [];
  if (!kv) return closed;
  for (const p of await demoPositions(env)) {
    const price = await priceOf(p.symbol);
    if (!price) continue;
    const d = sign(p);
    const reason = p.stop !== null && p.stop !== undefined && (price - p.stop) * d <= 0 ? "stop" : p.takeProfit !== null && p.takeProfit !== undefined && (price - p.takeProfit) * d >= 0 ? "take profit" : null;
    if (reason && (await settle(kv, p.symbol, price, reason, now))) closed.push(p.symbol);
  }
  return closed;
}

export async function closeDemoPosition(env: DemoEnv, symbol: string, fraction: number, priceOf: PriceOf, now = Date.now()) {
  const kv = env.ETI_EXECUTION_LOG;
  if (!kv) return refused("demo_storage_unavailable", 503);
  const p = await readPosition(kv, symbol);
  if (!p) return refused("no_matching_demo_position", 409, { symbol });
  const price = await priceOf(symbol);
  if (!price) return refused("price_unavailable", 503);
  return reply(await settle(kv, symbol, price, "manual close", now, fraction > 0 && fraction < 1 ? p.quantity * fraction : p.quantity));
}

/** GET /api/demo/state (public), POST /api/demo/close and /api/demo/reset (demo session or operator). */
export async function handleDemo(request: Request, env: any, priceOf: PriceOf = marketPrice(env), now = Date.now()): Promise<Response> {
  const path = new URL(request.url).pathname;
  if (path === "/api/demo/state") {
    if (request.method !== "GET") return reply({ error: "method_not_allowed" }, 405);
    return reply(await demoState(env, priceOf));
  }
  if (path !== "/api/demo/close" && path !== "/api/demo/reset") return reply({ error: "not_found" }, 404);
  if (request.method !== "POST") return reply({ error: "method_not_allowed" }, 405);
  const auth = await authenticate(request, env, now);
  if (!auth.master && !auth.scopes.has("paper") && !auth.scopes.has("testnet")) return reply({ error: "unauthorized" }, 401);
  if (auth.viaCookie && !sameOrigin(request)) return reply({ error: "csrf_origin_mismatch" }, 403);
  let body: any;
  try { body = await request.json(); } catch { return reply({ error: "invalid_json" }, 400); }
  if (path === "/api/demo/reset") {
    if (body?.confirm !== "RESET") return reply({ error: "confirmation_required", message: "Send confirm: RESET to erase the demo account." }, 400);
    const kv = env.ETI_EXECUTION_LOG as KV | undefined;
    if (!kv) return refused("demo_storage_unavailable", 503);
    for (const symbol of TRADING_SYMBOLS) await dropPosition(kv, symbol);
    await kv.put(ACCOUNT_KEY, json({ closed: [] }), TTL);
    return reply({ ok: true, ...(await demoState(env)) });
  }
  const symbol = String(body?.symbol ?? "").toUpperCase();
  return closeDemoPosition(env, symbol, Number(body?.fraction ?? 1), priceOf, now);
}
