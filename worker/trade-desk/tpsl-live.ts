import { newestKeys } from "./guard.ts";
/**
 * Keeps every live position on a trailing profit stop and removes fixed stop-loss orders.
 * Bitget: a native trailing order (moving_plan) whose activation is past breakeven plus charges.
 * OANDA: a native trailing stop, attached only once the trade is far enough in profit.
 * Nothing here can open or enlarge a position.
 */
import { bitgetGetSigned, bitgetCreds, getPositions } from "../bitget/api.ts";
import { bitgetPost } from "../bitget/trading.ts";
import { isUta } from "../bitget/uta.ts";
import { oandaConfigured, oandaOpenTrades, setOandaTradeOrders } from "../oanda.ts";
import { beyondFloor, tpslActivation, tpslConfig, tpslFloor, type Side, type TpslConfig } from "./tpsl.ts";

const PRODUCTS = [["usdt-futures", "USDT-FUTURES"], ["usdc-futures", "USDC-FUTURES"], ["coin-futures", "COIN-FUTURES"]] as const;
const STOP_LOSS_PLANS = ["loss_plan", "pos_loss"];
const rows = (v: any): any[] => (Array.isArray(v) ? v : Array.isArray(v?.entrustedList) ? v.entrustedList : Array.isArray(v?.list) ? v.list : []);
const n = (v: unknown) => (Number.isFinite(Number(v)) ? Number(v) : 0);
export interface TpslAction { venue: "bitget" | "oanda"; symbol: string; action: "trailing_placed" | "stop_loss_removed" | "trailing_replaced" | "failed"; detail: string }

/** True when a trailing order cannot close this position below breakeven plus charges. */
export function compliantTrailing(order: any, entry: number, side: Side, c: TpslConfig): boolean {
  const trigger = n(order.triggerPrice), callback = n(order.callbackRatio ?? order.rangeRate);
  if (String(order.planType) !== "moving_plan" || !(trigger > 0) || !(callback > 0)) return false;
  const d = side === "long" ? 1 : -1, exit = trigger * (1 - (d * callback) / 100);
  return (exit - tpslFloor(entry, side, c)) * d >= -entry * 1e-5;
}

/** Round a price away from the entry onto the contract's price step, so rounding never weakens the floor. */
export function onStep(price: number, side: Side, contract: any): string {
  const places = Math.max(0, Math.min(12, n(contract?.pricePlace))), step = (n(contract?.priceEndStep) || 1) / 10 ** places;
  const units = price / step;
  return ((side === "long" ? Math.ceil(units - 1e-9) : Math.floor(units + 1e-9)) * step).toFixed(places);
}

async function bitgetSweep(env: any, c: TpslConfig, deps: { fetchImpl?: typeof fetch; now?: () => number }, out: TpslAction[]) {
  if (env.ETI_BITGET_LIVE_ENABLED !== "true" || env.ETI_BITGET_EGRESS_VERIFIED !== "true" || !bitgetCreds(env).complete) return;
  const now = (deps.now ?? Date.now)(), http = deps.fetchImpl ?? fetch;
  for (const [market, productType] of PRODUCTS) {
    let held: any[], plans: any[];
    try {
      held = rows(await getPositions(env, market, deps)).filter((p) => n(p.total) > 0);
      if (!held.length) continue;
      plans = rows(await bitgetGetSigned(env, "/api/v2/mix/order/orders-plan-pending", { productType, planType: "profit_loss" }, deps));
    } catch { continue; } // Unreadable account: change nothing and try again next minute.
    if (isUta(env)) { await utaProtect(env, productType, held, plans, c, deps, out); continue; }
    for (const p of held) {
      const symbol = String(p.symbol), side: Side = String(p.holdSide).toLowerCase() === "short" ? "short" : "long";
      const entry = n(p.openPriceAvg), mark = n(p.markPrice), size = n(p.total), hedge = p.posMode === "hedge_mode";
      if (!(entry > 0) || !(mark > 0)) continue;
      const mine = plans.filter((o) => o.symbol === symbol && (!o.posSide || o.posSide === "net" || o.posSide === side));
      const trailing = mine.filter((o) => o.planType === "moving_plan");
      const covered = trailing.filter((o) => compliantTrailing(o, entry, side, c)).reduce((s, o) => s + n(o.size), 0);
      let safe = covered >= size * 0.999;
      if (!safe) {
        try {
          const res = await http("https://api.bitget.com/api/v2/mix/market/contracts?productType=" + productType.toLowerCase() + "&symbol=" + symbol, { signal: AbortSignal.timeout(8000) });
          const contract = ((await res.json()) as any)?.data?.[0];
          if (!contract) throw new Error("contract rules unavailable");
          const activation = tpslActivation(entry, side, c);
          const trigger = onStep(side === "long" ? Math.max(activation, mark * 1.0005) : Math.min(activation, mark * 0.9995), side, contract);
          const sent = await bitgetPost(env, "/api/v2/mix/order/place-tpsl-order", {
            symbol, productType: productType.toLowerCase(), marginCoin: p.marginCoin, planType: "moving_plan", triggerPrice: trigger, triggerType: "mark_price",
            holdSide: hedge ? side : side === "long" ? "buy" : "sell", size: String(p.total), rangeRate: c.callbackPct.toFixed(2), clientOid: "etitpsl" + now.toString(16) + out.length,
          }, deps);
          if (!sent.ok) throw new Error(String((sent as any).data?.message ?? "Bitget rejected the trailing order"));
          safe = true;
          out.push({ venue: "bitget", symbol, action: trailing.length ? "trailing_replaced" : "trailing_placed", detail: `${side} arms at ${trigger}, callback ${c.callbackPct}%` });
          // Remove trailing orders that could close below the floor, only after the good one is in place.
          for (const o of trailing.filter((x) => !compliantTrailing(x, entry, side, c)))
            await bitgetPost(env, "/api/v2/mix/order/cancel-plan-order", { symbol, productType: productType.toLowerCase(), marginCoin: p.marginCoin, planType: "moving_plan", orderIdList: [{ orderId: o.orderId }] }, deps);
        } catch (e) { out.push({ venue: "bitget", symbol, action: "failed", detail: "TPSL not placed: " + (e instanceof Error ? e.message : "unavailable") }); }
      }
      if (env.ETI_KILL_SWITCH === "true") continue;
      for (const o of mine.filter((x) => STOP_LOSS_PLANS.includes(String(x.planType)))) {
        const sent = await bitgetPost(env, "/api/v2/mix/order/cancel-plan-order", { symbol, productType: productType.toLowerCase(), marginCoin: p.marginCoin, planType: o.planType, orderIdList: [{ orderId: o.orderId }] }, deps);
        out.push(sent.ok
          ? { venue: "bitget", symbol, action: "stop_loss_removed", detail: `${side} stop loss at ${o.triggerPrice} cancelled${safe ? "" : " (TPSL not yet placed)"}` }
          : { venue: "bitget", symbol, action: "failed", detail: "Stop loss at " + o.triggerPrice + " could not be cancelled" });
      }
    }
  }
}

/**
 * UTA: the trailing profit stop is a position stop held on Bitget past breakeven plus charges, moved further into profit on
 * each pass. A stop on the losing side of that floor is a stop loss and is removed.
 */
async function utaProtect(env: any, productType: string, held: any[], plans: any[], c: TpslConfig, deps: { fetchImpl?: typeof fetch; now?: () => number }, out: TpslAction[]) {
  const now = (deps.now ?? Date.now)(), http = deps.fetchImpl ?? fetch, killed = env.ETI_KILL_SWITCH === "true";
  for (const p of held) {
    const symbol = String(p.symbol), side: Side = String(p.holdSide).toLowerCase() === "short" ? "short" : "long", d = side === "long" ? 1 : -1;
    const entry = n(p.openPriceAvg), mark = n(p.markPrice);
    if (!(entry > 0) || !(mark > 0)) continue;
    const stops = plans.filter((o) => o.symbol === symbol && o.planType === "moving_plan" && (!o.posSide || o.posSide === side));
    const profit = stops.find((o) => beyondFloor(n(o.stopLoss), entry, side, c));
    const losses = stops.filter((o) => !beyondFloor(n(o.stopLoss), entry, side, c));
    let reuse: any = null;
    if ((mark - tpslActivation(entry, side, c)) * d >= 0) {
      try {
        const res = await http("https://api.bitget.com/api/v2/mix/market/contracts?productType=" + productType.toLowerCase() + "&symbol=" + symbol, { signal: AbortSignal.timeout(8000) });
        const contract = ((await res.json()) as any)?.data?.[0];
        if (!contract) throw new Error("contract rules unavailable");
        const stop = onStep(mark * (1 - (d * c.callbackPct) / 100), side, contract);
        if (profit && (Number(stop) - n(profit.stopLoss)) * d <= 0) { /* never moved back */ }
        else {
          reuse = profit ?? losses[0] ?? null;
          const sent = reuse
            ? await bitgetPost(env, "/api/v3/trade/modify-strategy-order", { orderId: String(reuse.orderId), qty: String(p.total), stopLoss: stop, slTriggerBy: "mark", slOrderType: "market" }, deps)
            : await bitgetPost(env, "/api/v3/trade/place-strategy-order", {
                category: productType, symbol, type: "tpsl", tpslMode: "full", posSide: side, marginMode: p.marginMode,
                stopLoss: stop, slTriggerBy: "mark", slOrderType: "market", clientOid: "etitpsl" + now.toString(16) + out.length,
              }, deps);
          if (!sent.ok) throw new Error(String((sent as any).data?.message ?? "Bitget rejected the trailing stop"));
          out.push({ venue: "bitget", symbol, action: profit ? "trailing_replaced" : "trailing_placed", detail: `${side} profit stop at ${stop}, trailing ${c.callbackPct}%` });
        }
      } catch (e) { reuse = null; out.push({ venue: "bitget", symbol, action: "failed", detail: "TPSL not placed: " + (e instanceof Error ? e.message : "unavailable") }); }
    }
    if (killed) continue;
    for (const o of losses) {
      if (o === reuse) continue;
      const sent = await bitgetPost(env, "/api/v3/trade/cancel-strategy-order", { orderId: String(o.orderId) }, deps);
      out.push(sent.ok
        ? { venue: "bitget", symbol, action: "stop_loss_removed", detail: `${side} stop loss at ${o.stopLoss} cancelled` }
        : { venue: "bitget", symbol, action: "failed", detail: "Stop loss at " + o.stopLoss + " could not be cancelled" });
    }
  }
}

async function oandaSweep(env: any, c: TpslConfig, deps: { fetchImpl?: typeof fetch }, out: TpslAction[]) {
  if (env.OANDA_LIVE_ENABLED !== "true" || !oandaConfigured(env)) return;
  let found: Awaited<ReturnType<typeof oandaOpenTrades>>;
  try { found = await oandaOpenTrades(env, deps); } catch { return; }
  for (const t of found.trades) {
    const symbol = String(t.instrument), side: Side = n(t.currentUnits) >= 0 ? "long" : "short", d = side === "long" ? 1 : -1;
    const entry = n(t.price), mark = n(found.prices[symbol]), places = String(t.price).split(".")[1]?.length ?? 5;
    const armed = mark > 0 && entry > 0 && (mark - tpslActivation(entry, side, c)) * d >= 0;
    const patch: Record<string, unknown> = {};
    if (armed && !t.trailingStopLossOrder) patch.trailingStopLoss = { distance: ((mark * c.callbackPct) / 100).toFixed(places), timeInForce: "GTC" };
    if (t.stopLossOrder && env.ETI_KILL_SWITCH !== "true") patch.stopLoss = null;
    if (!Object.keys(patch).length) continue;
    const ok = await setOandaTradeOrders(env, String(t.id), patch, deps).catch(() => false);
    if (!ok) { out.push({ venue: "oanda", symbol, action: "failed", detail: "OANDA refused the TPSL change" }); continue; }
    if (patch.trailingStopLoss) out.push({ venue: "oanda", symbol, action: "trailing_placed", detail: `${side} trailing ${c.callbackPct}% from ${mark}` });
    if ("stopLoss" in patch) out.push({ venue: "oanda", symbol, action: "stop_loss_removed", detail: `${side} stop loss at ${t.stopLossOrder.price} cancelled` });
  }
}

/** The most recent audited TPSL actions, newest first. */
export async function recentTpslActions(env: any, count = 20): Promise<{ at: string; actions: TpslAction[] }[]> {
  const kv = env.ETI_EXECUTION_LOG;
  if (!kv) return [];
  const names = await newestKeys(kv, "tpsl:log:", count);
  const rows = await Promise.all(names.reverse().map(async (name) => {
    try { return JSON.parse((await kv.get(name)) || "null"); } catch { return null; }
  }));
  return rows.filter((r) => r && typeof r.at === "string" && Array.isArray(r.actions));
}

/** One pass over every live position. Every change, including each cancelled stop-loss price, is written to the audit log. */
export async function enforceLiveTpsl(env: any, deps: { fetchImpl?: typeof fetch; now?: () => number } = {}): Promise<TpslAction[]> {
  const c = tpslConfig(env), out: TpslAction[] = [];
  await bitgetSweep(env, c, deps, out);
  await oandaSweep(env, c, deps, out);
  const kv = env.ETI_EXECUTION_LOG;
  if (out.length && kv) {
    const at = new Date((deps.now ?? Date.now)()).toISOString();
    await kv.put("tpsl:log:" + at, JSON.stringify({ at, actions: out }), { expirationTtl: 90 * 86400 }).catch(() => {});
  }
  return out;
}
