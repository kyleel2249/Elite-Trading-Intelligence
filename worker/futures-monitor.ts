/**
 * Futures TPSL monitor (Binance USD-M TESTNET). Runs from a Cron Trigger (every minute) or on demand.
 * Every open position gets a reduce-only trailing order that activates past breakeven plus charges, and stop-loss orders are cancelled.
 * It never opens, increases or transfers anything.
 */
import { tpslActivation, tpslConfig } from "./trade-desk/tpsl.ts";
import { FUTURES_BASE } from "./futures.ts";
import type { FuturesEnv } from "./futures.ts";

export interface MonitorAlert { level: "warning" | "critical"; symbol: string; code: string; detail: string }
export interface MonitorAction { symbol: string; action: "place_tpsl" | "remove_stop_loss"; price: number; ok: boolean; detail?: string }
export interface MonitorResult { schema: "eti.futures.monitor/1"; at: string; ran: boolean; reason?: string; positions: Record<string, unknown>[]; alerts: MonitorAlert[]; actions: MonitorAction[] }

async function hmacHex(secret: string, q: string) {
  const key = await crypto.subtle.importKey("raw", new TextEncoder().encode(secret), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  return [...new Uint8Array(await crypto.subtle.sign("HMAC", key, new TextEncoder().encode(q)))].map((x) => x.toString(16).padStart(2, "0")).join("");
}
async function signedReq(env: FuturesEnv, method: "GET" | "POST" | "DELETE", path: string, params: Record<string, string>): Promise<Response> {
  const q = new URLSearchParams({ ...params, timestamp: String(Date.now()), recvWindow: "5000" });
  q.set("signature", await hmacHex(env.BINANCE_FUTURES_SECRET_KEY as string, q.toString()));
  const headers = { "X-MBX-APIKEY": env.BINANCE_FUTURES_API_KEY as string };
  return method !== "POST"
    ? fetch(FUTURES_BASE + path + "?" + q.toString(), { method, headers, signal: AbortSignal.timeout(6000) })
    : fetch(FUTURES_BASE + path, { method: "POST", headers: { ...headers, "content-type": "application/x-www-form-urlencoded" }, body: q.toString(), signal: AbortSignal.timeout(6000) });
}
const fmt = (n: number) => { const s = String(n); return /e/i.test(s) ? n.toFixed(12).replace(/0+$/, "").replace(/\.$/, "") : s; };

export async function runFuturesMonitor(env: FuturesEnv, now = Date.now()): Promise<MonitorResult> {
  const out: MonitorResult = { schema: "eti.futures.monitor/1", at: new Date(now).toISOString(), ran: false, positions: [], alerts: [], actions: [] };
  if (env.ETI_FUTURES_ENABLED !== "true") return { ...out, reason: "futures_disabled" };
  if (!env.BINANCE_FUTURES_API_KEY || !env.BINANCE_FUTURES_SECRET_KEY || !env.ETI_EXECUTION_LOG) return { ...out, reason: "not_configured" };
  const kv = env.ETI_EXECUTION_LOG;
  try {
    const pr = await signedReq(env, "GET", "/fapi/v2/positionRisk", {});
    if (!pr.ok) return { ...out, reason: "positions_unavailable" };
    const rows = ((await pr.json()) as any[]).filter((x) => Number(x.positionAmt) !== 0);
    out.ran = true;
    const oo = await signedReq(env, "GET", "/fapi/v1/openOrders", {}).catch(() => null);
    const open: any[] | null = oo && oo.ok ? ((await oo.json()) as any[]) : null;
    if (rows.length && !open) out.alerts.push({ level: "warning", symbol: "*", code: "open_orders_unavailable", detail: "Could not confirm existing orders; no TPSL was placed to avoid duplicates." });

    for (const x of rows) {
      const sym = String(x.symbol), amt = Number(x.positionAmt), mark = Number(x.markPrice), liq = Number(x.liquidationPrice), long = amt > 0;
      const dist = liq > 0 && mark > 0 ? (Math.abs(mark - liq) / mark) * 100 : null;
      out.positions.push({ symbol: sym, direction: long ? "long" : "short", positionAmt: amt, entryPrice: Number(x.entryPrice), markPrice: mark, liquidationPrice: liq || null, liquidationDistancePct: dist, leverage: Number(x.leverage), marginType: x.marginType });
      if (dist !== null && dist < 15) out.alerts.push({ level: dist < 8 ? "critical" : "warning", symbol: sym, code: "liquidation_distance", detail: `Liquidation is ${dist.toFixed(1)}% from mark.` });
      if (!open) continue;
      const exit = long ? "SELL" : "BUY", side = long ? "long" as const : "short" as const, entry = Number(x.entryPrice), mine = open.filter((o) => o.symbol === sym && o.side === exit);
      const config = tpslConfig(env), activation = tpslActivation(entry, side, config);
      const good = mine.some((o) => o.type === "TRAILING_STOP_MARKET" && Number(o.activatePrice ?? o.activationPrice) * (long ? 1 : -1) >= activation * (long ? 1 : -1) * (1 - (long ? 1e-4 : -1e-4)));
      const stops = mine.filter((o) => o.type === "STOP_MARKET" || o.type === "STOP");
      if (env.ETI_KILL_SWITCH === "true") { if (!good) out.alerts.push({ level: "warning", symbol: sym, code: "tpsl_blocked_by_kill_switch", detail: "The kill switch blocks automatic TPSL placement." }); continue; }
      if (!good && entry > 0 && mark > 0) {
        const clientOrderId = "tpsl-" + now.toString(36) + "-" + crypto.randomUUID().replace(/-/g, "").slice(0, 8);
        const decimals = String(x.entryPrice).split(".")[1]?.length ?? 2, step = 10 ** decimals, raw = long ? Math.max(activation, mark * 1.0005) : Math.min(activation, mark * 0.9995);
        const price = (long ? Math.ceil(raw * step) : Math.floor(raw * step)) / step;
        const params = { symbol: sym, side: exit, type: "TRAILING_STOP_MARKET", activationPrice: fmt(price), callbackRate: config.callbackPct.toFixed(1), quantity: fmt(Math.abs(amt)), reduceOnly: "true", workingType: "MARK_PRICE", newClientOrderId: clientOrderId };
        const r = await signedReq(env, "POST", "/fapi/v1/order", params).catch(() => null), data: any = r ? await r.json().catch(() => ({})) : {};
        const ok = !!r && r.ok;
        out.actions.push({ symbol: sym, action: "place_tpsl", price, ok, ...(ok ? {} : { detail: data?.msg ?? "request_failed" }) });
        if (!ok) out.alerts.push({ level: "critical", symbol: sym, code: "tpsl_failed", detail: String(data?.msg ?? "Exchange rejected the trailing order") });
      }
      for (const o of stops) {
        const r = await signedReq(env, "DELETE", "/fapi/v1/order", { symbol: sym, orderId: String(o.orderId) }).catch(() => null);
        out.actions.push({ symbol: sym, action: "remove_stop_loss", price: Number(o.stopPrice), ok: !!r?.ok });
      }
    }
    await kv.put("futures:monitor", JSON.stringify(out), { expirationTtl: 60 * 60 * 24 });
    return out;
  } catch (e) { return { ...out, reason: "monitor_error:" + (e instanceof Error ? e.name : "unknown") }; }
}
