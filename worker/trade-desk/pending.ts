/** Orders submitted but not completely filled, from every book, plus orders whose outcome is unknown. */
import { bitgetCreds, bitgetGetSigned, getOpenOrders } from "../bitget/api.ts";
import { openStore } from "../portfolio/store.ts";
import { cancelInternal } from "../portfolio/engine.ts";
import { oandaApi, oandaConfigured } from "../oanda.ts";
import { readRecords, lookupOrder, markResolved, signedTestnet } from "./unknown.ts";

export type OrderState = "Pending" | "Partially filled" | "Filled" | "Cancelled" | "Rejected" | "Expired" | "Execution unknown";
export interface PendingOrder {
  key: string; book: string; venue: string; symbol: string; orderId: string; clientOrderId: string; type: string; side: string;
  requested: number | null; executed: number | null; remaining: number | null; price: number | null; status: OrderState;
  submittedAt: number | null; agent: string; strategy: string; canCancel: boolean; canReconcile: boolean; canResolve: boolean; note?: string; productType?: string;
}
const PRODUCTS = ["USDT-FUTURES", "USDC-FUTURES", "COIN-FUTURES"] as const;
const num = (v: unknown) => (v !== null && v !== undefined && v !== "" && Number.isFinite(Number(v)) ? Number(v) : null);
export function orderState(raw: unknown, executed: number | null): OrderState {
  const s = String(raw ?? "").toLowerCase();
  if (/reject/.test(s)) return "Rejected";
  if (/expire/.test(s)) return "Expired";
  if (/cancel/.test(s)) return "Cancelled";
  if (/partial/.test(s)) return "Partially filled";
  if (s === "filled") return "Filled";
  if (/unknown/.test(s)) return "Execution unknown";
  return executed ? "Partially filled" : "Pending";
}
const amounts = (requested: number | null, executed: number | null) => ({ requested, executed, remaining: requested === null || executed === null ? null : Math.max(0, +(requested - executed).toFixed(10)) });
const who = (r: any) => ({ agent: [r?.executionSource?.sourceName, r?.executionSource?.actorId].filter(Boolean).join(" · ") || "Not recorded", strategy: r?.executionSource?.strategyId || (r?.executionSource?.actorType === "manual_user" ? "Manual order" : "Not recorded") });
const row = (o: Omit<PendingOrder, "canCancel" | "canReconcile" | "canResolve">, canCancel: boolean): PendingOrder => ({ ...o, canCancel, canReconcile: false, canResolve: false });

export async function pendingOrders(env: any, mode: "live" | "demo") {
  const orders: PendingOrder[] = [], finished: PendingOrder[] = [], warnings: string[] = [];
  const records = await readRecords(env.ETI_EXECUTION_LOG).catch(() => { warnings.push("The execution log could not be read, so unknown orders may be missing"); return []; });
  const byId = new Map(records.map((r) => [r.record.clientOrderId, r.record]));
  const safe = async (label: string, job: () => Promise<void>) => job().catch((e) => { warnings.push(label + " orders could not be read: " + (e instanceof Error ? e.message : "unavailable")); });

  if (mode === "live") {
    if (bitgetCreds(env).complete) await Promise.all([...PRODUCTS, "SPOT"].map((productType) => safe("Bitget " + productType, async () => {
      const market = (productType === "SPOT" ? "spot" : productType.toLowerCase()) as any;
      for (const o of await getOpenOrders(env, market)) {
        const done = num(o.baseVolume) ?? num(o.filledQty) ?? 0, cid = String(o.clientOid ?? "");
        orders.push(row({ key: "bitget:" + productType + ":" + o.orderId, book: "bitget", venue: "Bitget " + productType, productType, symbol: o.symbol, orderId: String(o.orderId), clientOrderId: cid,
          type: String(o.orderType ?? "limit"), side: String(o.side), ...amounts(num(o.size), done), price: num(o.price) || num(o.priceAvg), status: orderState(o.status ?? o.state, done), submittedAt: num(o.cTime ?? o.ctime), ...who(byId.get(cid)) }, true));
      }
    })));
    if (oandaConfigured(env)) await safe("OANDA", async () => {
      const found: any = await oandaApi(env, "/v3/accounts/" + encodeURIComponent(env.OANDA_ACCOUNT_ID) + "/pendingOrders");
      for (const o of found.orders ?? []) {
        if (o.tradeID) continue; // take-profit and stop-loss orders belong to the position
        const units = Number(o.units), cid = String(o.clientExtensions?.id ?? "");
        orders.push(row({ key: "oanda:" + o.id, book: "oanda", venue: "OANDA", symbol: o.instrument, orderId: String(o.id), clientOrderId: cid, type: String(o.type).toLowerCase(), side: units >= 0 ? "buy" : "sell",
          ...amounts(Math.abs(units), 0), price: num(o.price), status: "Pending", submittedAt: Date.parse(o.createTime) || null, ...who(byId.get(cid)) }, true));
      }
    });
  } else {
    await Promise.all((["internal_paper", "exchange_testnet"] as const).map((environment) => safe(environment === "internal_paper" ? "Paper" : "Testnet", async () => {
      const store = openStore(env, environment);
      if (!store) return;
      const all = Object.values((await store.ledger()).ledger.orders ?? {}) as any[];
      for (const o of all.sort((a, b) => b.createdAt - a.createdAt)) {
        const internal = environment === "internal_paper", open = ["pending", "open", "partially_filled", "new", "accepted", "submitted"].includes(o.status), info = who(byId.get(o.clientOrderId));
        const made = row({ key: environment + ":" + o.orderId, book: environment, venue: internal ? "ETI Paper (demo)" : "Testnet (" + o.venue + ")", symbol: o.symbol, orderId: o.brokerOrderId ?? o.orderId, clientOrderId: o.clientOrderId,
          type: o.type, side: o.side, ...amounts(num(o.qty), num(o.filledQty) ?? 0), price: num(o.type === "stop" ? o.stopPrice : o.limitPrice), status: orderState(o.status, num(o.filledQty)), submittedAt: num(o.createdAt),
          agent: info.agent, strategy: o.strategy ?? info.strategy }, open && (internal || /alpaca|binance/.test(o.venue)));
        if (open) orders.push(made); else if (finished.length < 15) finished.push({ ...made, canCancel: false });
      }
    })));
  }

  for (const { record: r } of records) {
    if (r.outcome !== "unknown" || (mode === "live") !== (r.mode === "live")) continue;
    const at = Date.parse(r.at) || null, unsupported = r.broker === "bitget" && String(r.market ?? "").startsWith("margin");
    // A read from the exchange wins over a stale unknown record for the same order.
    const i = orders.findIndex((o) => o.clientOrderId === r.clientOrderId); if (i >= 0) orders.splice(i, 1);
    orders.unshift({ key: "unknown:" + r.clientOrderId, book: r.broker, venue: r.broker, symbol: r.symbol, orderId: r.brokerOrderId ?? "Not received", clientOrderId: r.clientOrderId, type: r.type ?? "market", side: r.side,
      ...amounts(num(r.quantity), null), price: num(r.limitPrice ?? r.price), status: "Execution unknown", submittedAt: at, ...who(r), canCancel: false, canReconcile: !unsupported, canResolve: unsupported,
      note: unsupported ? "This market cannot be looked up here. Check the exchange, then mark it resolved." : "New orders on this venue are blocked until this is reconciled." });
  }
  return { orders, finished, warnings };
}

/** Cancel or reconcile one row. The row is re-read on the server, so nothing but its key is taken from the browser. */
export async function orderAction(env: any, mode: "live" | "demo", action: string, key: string, actor: string, send: (path: string, payload: Record<string, unknown>) => Promise<Response>): Promise<{ status: number; message: string }> {
  const o = (await pendingOrders(env, mode)).orders.find((x) => x.key === key);
  if (!o) return { status: 409, message: "That order is no longer pending." };
  if (action === "resolve-order" && o.canResolve) { await markResolved(env.ETI_EXECUTION_LOG, o.clientOrderId, "broker_rejected", "operator confirmed no order on the exchange"); return { status: 200, message: "Marked resolved." }; }
  if (action === "reconcile-order" && o.canReconcile) {
    const result = await lookupOrder(env, o.clientOrderId);
    return { status: result.resolved ? 200 : 409, message: result.message };
  }
  if (action !== "cancel-order" || !o.canCancel) return { status: 409, message: "That order is not eligible for this action." };
  try {
    if (o.book === "internal_paper") {
      const r = await cancelInternal(env, key.slice(key.indexOf(":") + 1), Date.now(), actor);
      return r.ok ? { status: 200, message: "Cancelled." } : { status: r.status, message: r.message ?? "Not cancelled." };
    }
    if (o.book === "oanda") await oandaApi(env, "/v3/accounts/" + encodeURIComponent(env.OANDA_ACCOUNT_ID) + "/orders/" + encodeURIComponent(o.orderId) + "/cancel", { method: "PUT" });
    else if (o.book === "exchange_testnet") await signedTestnet(env, /alpaca/.test(o.venue) ? "alpaca" : "binance", "DELETE", o.symbol, o.clientOrderId);
    else {
      const spot = o.productType === "SPOT";
      const res = await send(spot ? "/api/v2/spot/trade/cancel-order" : "/api/v2/mix/order/cancel-order", { symbol: o.symbol, orderId: o.orderId, ...(spot ? {} : { productType: o.productType }) });
      if (!res.ok) return { status: res.status, message: ((await res.json()) as any).message ?? "Bitget did not cancel the order." };
    }
    return { status: 200, message: "Cancel sent." };
  } catch (e) { return { status: 502, message: "Cancel not confirmed (" + (e instanceof Error ? e.message : "no answer").slice(0, 120) + "). Check the exchange." }; }
}
