/** Finished orders (completed, cancelled, expired, rejected) and reconciliation records, read only from what venues and the system recorded. */
import { bitgetCreds, getOrders } from "../bitget/api.ts";
import { oandaApi, oandaConfigured } from "../oanda.ts";
import { openStore } from "../portfolio/store.ts";
import { orderState, type OrderState } from "./pending.ts";
import { readRecords } from "./unknown.ts";

export interface FinishedOrder {
  key: string; venue: string; symbol: string; orderId: string; clientOrderId: string; type: string; side: string;
  requested: number | null; executed: number | null; price: number | null; status: OrderState; at: number | null; agent: string; reason: string | null;
}
const num = (v: unknown) => (v !== null && v !== undefined && v !== "" && Number.isFinite(Number(v)) ? Number(v) : null);
const DONE: OrderState[] = ["Filled", "Cancelled", "Rejected", "Expired"];
const agentOf = (r: any) => [r?.executionSource?.sourceName, r?.executionSource?.actorId].filter(Boolean).join(" · ") || "Not recorded";
const rows = (v: any): any[] => (Array.isArray(v) ? v : v?.entrustedList ?? v?.orderList ?? []);

export async function orderHistory(env: any, mode: "live" | "demo") {
  const orders: FinishedOrder[] = [], warnings: string[] = [];
  const records = await readRecords(env.ETI_EXECUTION_LOG).catch(() => { warnings.push("The execution log could not be read, so refused orders may be missing"); return []; });
  const byId = new Map(records.map((r) => [r.record.clientOrderId, r.record]));
  const safe = async (label: string, job: () => Promise<void>) => job().catch((e) => { warnings.push(label + " order history could not be read: " + (e instanceof Error ? e.message : "unavailable")); });
  const add = (o: Omit<FinishedOrder, "agent" | "reason"> & { reason?: string | null }) => {
    if (!DONE.includes(o.status)) return;
    const record = byId.get(o.clientOrderId);
    orders.push({ ...o, agent: agentOf(record), reason: o.reason ?? null });
  };

  if (mode === "live") {
    if (bitgetCreds(env).complete) await Promise.all((["usdt-futures", "usdc-futures", "coin-futures", "spot"] as const).map((market) => safe("Bitget " + market, async () => {
      for (const o of rows(await getOrders(env, market, { limit: 100 }))) {
        const filled = num(o.baseVolume) ?? num(o.filledQty) ?? 0;
        add({ key: "bitget:" + market + ":" + o.orderId, venue: "Bitget " + market, symbol: o.symbol, orderId: String(o.orderId), clientOrderId: String(o.clientOid ?? ""), type: String(o.orderType ?? ""), side: String(o.side ?? ""),
          requested: num(o.size), executed: filled, price: num(o.priceAvg) || num(o.price), status: orderState(o.status ?? o.state, filled), at: num(o.uTime ?? o.utime ?? o.cTime ?? o.ctime) });
      }
    })));
    if (oandaConfigured(env)) await safe("OANDA", async () => {
      const found: any = await oandaApi(env, "/v3/accounts/" + encodeURIComponent(env.OANDA_ACCOUNT_ID) + "/orders?state=ALL&count=100");
      for (const o of found.orders ?? []) {
        if (o.tradeID || o.state === "PENDING" || o.state === "TRIGGERED") continue;
        const units = Math.abs(Number(o.units));
        add({ key: "oanda:" + o.id, venue: "OANDA", symbol: o.instrument, orderId: String(o.id), clientOrderId: String(o.clientExtensions?.id ?? ""), type: String(o.type).toLowerCase(), side: Number(o.units) >= 0 ? "buy" : "sell",
          requested: units, executed: o.state === "FILLED" ? units : 0, price: num(o.price), status: orderState(o.state, null), at: Date.parse(o.filledTime ?? o.cancelledTime ?? o.createTime) || null });
      }
    });
  } else {
    await Promise.all((["internal_paper", "exchange_testnet"] as const).map((environment) => safe(environment === "internal_paper" ? "Paper" : "Testnet", async () => {
      const store = openStore(env, environment);
      if (!store) return;
      for (const o of Object.values((await store.ledger()).ledger.orders ?? {}) as any[]) {
        add({ key: environment + ":" + o.orderId, venue: environment === "internal_paper" ? "ETI Paper (demo)" : "Testnet (" + o.venue + ")", symbol: o.symbol, orderId: o.brokerOrderId ?? o.orderId, clientOrderId: o.clientOrderId,
          type: o.type, side: o.side, requested: num(o.qty), executed: num(o.filledQty) ?? 0, price: num(o.avgFillPrice ?? o.limitPrice ?? o.stopPrice), status: orderState(o.status, num(o.filledQty)), at: num(o.updatedAt ?? o.createdAt), reason: o.statusReason ?? null });
      }
    })));
  }

  // Refusals never reach a venue's order list, so they come from the system's own records.
  const known = new Set(orders.map((o) => o.clientOrderId));
  for (const { key, record: r } of records) {
    if ((r.mode === "live") !== (mode === "live") || !["rejected", "broker_rejected"].includes(r.outcome) || known.has(r.clientOrderId)) continue;
    known.add(r.clientOrderId);
    orders.push({ key, venue: r.broker ?? "Not sent", symbol: r.symbol ?? "Unknown", orderId: r.brokerOrderId ?? "Not received", clientOrderId: r.clientOrderId, type: r.type ?? "market", side: r.side ?? "",
      requested: num(r.quantity), executed: 0, price: num(r.limitPrice), status: "Rejected", at: Date.parse(r.reconciledAt ?? r.at) || null, agent: agentOf(r),
      reason: r.reasons?.[0] ?? r.resolution ?? r.error ?? null });
  }
  return { orders: orders.sort((a, b) => (b.at ?? 0) - (a.at ?? 0)).slice(0, 300), warnings };
}

/** Orders that had no definite answer: those still unresolved and those since reconciled. */
export async function reconciliationRecords(env: any, mode: "live" | "demo") {
  const warnings: string[] = [];
  const found = await readRecords(env.ETI_EXECUTION_LOG).catch(() => { warnings.push("The execution log could not be read"); return []; });
  const records = [...new Map(found.map((r) => r.record).filter((r: any) => (r.mode === "live") === (mode === "live") && (r.outcome === "unknown" || r.reconciledAt)).map((r: any) => [r.clientOrderId, r])).values()]
    .map((r: any) => ({ clientOrderId: r.clientOrderId, symbol: r.symbol ?? "Unknown", broker: r.broker ?? "Unknown", side: r.side ?? "", at: Date.parse(r.at) || null, reconciledAt: Date.parse(r.reconciledAt) || null,
      state: r.reconciledAt ? "Reconciled" : "Unresolved", result: r.reconciledAt ? r.resolution ?? r.outcome : "New orders on this venue are blocked until this is reconciled." }))
    .sort((a, b) => (b.at ?? 0) - (a.at ?? 0));
  return { records, warnings };
}
