/** Orders with no definite answer: find them, block new ones, and reconcile them against the exchange. */
import { bitgetGetSigned } from "../bitget/api.ts";
import { oandaApi } from "../oanda.ts";
import { newestKeys } from "./guard.ts";

const IN_FLIGHT_MS = 15_000, SETTLE_MS = 60_000;

const settled = new WeakMap<object, Map<string, string>>();

export async function readRecords(kv: any): Promise<{ key: string; record: any }[]> {
  if (!kv?.list) return [];
  const out: { key: string; record: any }[] = [], cache = settled.get(kv) ?? new Map<string, string>();
  settled.set(kv, cache);
  for (const prefix of ["exec:live:rec:", "exec:paper:rec:", "order:", "reject:"]) {
    const names = await newestKeys(kv, prefix, 100);
    const found = await Promise.all(names.map(async (key) => { try {
      const raw = cache.get(key) ?? await kv.get(key), record = JSON.parse(raw);
      if (record?.outcome && record.outcome !== "unknown" && record.outcome !== "sending") { if (cache.size > 1000) cache.clear(); cache.set(key, raw); }
      return { key, record };
    } catch { return null; } }));
    for (const f of found) {
      if (!f?.record) continue;
      const r = f.record, q = r.request ?? {};
      // Refusal journals keep the order under `request`.
      const broker = r.broker ?? q.broker, clientOrderId = r.clientOrderId ?? q.clientOrderId;
      if (clientOrderId) out.push({ key: f.key, record: { ...q, ...r, broker, clientOrderId, executionSource: r.executionSource ?? q.executionSource } });
    }
  }
  return out;
}

export async function unresolvedUnknown(kv: any, broker: string, now = Date.now()) {
  return (await readRecords(kv)).map((x) => x.record).find((r) => r.outcome === "unknown" && r.broker === broker && !(now - Date.parse(r.at) < IN_FLIGHT_MS)) ?? null;
}
export const unknownMessage = (r: any) => `An earlier ${r.broker} order (${r.symbol}, ${r.clientOrderId}) has an unknown outcome. Reconcile it under Pending orders before submitting another.`;

export async function markResolved(kv: any, clientOrderId: string, outcome: "executed" | "broker_rejected", resolution: string, extra: Record<string, unknown> = {}) {
  for (const { key, record } of await readRecords(kv)) {
    if (record.clientOrderId !== clientOrderId || record.outcome !== "unknown") continue;
    await kv.put(key, JSON.stringify({ ...record, ...extra, outcome, resolution, reconciledAt: new Date().toISOString() }), { expirationTtl: 90 * 86400 });
    if (record.mode === "live") await kv.put("exec:live:id:" + clientOrderId, outcome, { expirationTtl: 90 * 86400 });
  }
}

/** Signed lookup (GET) or cancel (DELETE) by client order id on the Alpaca paper or Binance testnet account. */
export async function signedTestnet(env: any, broker: "alpaca" | "binance", method: "GET" | "DELETE", symbol: string, cid: string, fetchImpl: typeof fetch = fetch): Promise<any> {
  const ask = async (url: string, init: RequestInit) => {
    const res = await fetchImpl(url, { ...init, signal: AbortSignal.timeout(10000) }), data: any = await res.json().catch(() => ({}));
    if (res.ok) return data;
    throw Object.assign(new Error(broker + " HTTP " + res.status), { notFound: broker === "alpaca" ? res.status === 404 : data.code === -2013 });
  };
  if (broker === "alpaca") {
    const headers = { "APCA-API-KEY-ID": env.ALPACA_API_KEY, "APCA-API-SECRET-KEY": env.ALPACA_SECRET_KEY }, base = "https://paper-api.alpaca.markets/v2/orders";
    const found = await ask(base + ":by_client_order_id?client_order_id=" + encodeURIComponent(cid), { headers });
    return method === "GET" ? found : ask(base + "/" + encodeURIComponent(found.id), { method, headers });
  }
  const q = new URLSearchParams({ symbol, origClientOrderId: cid, timestamp: String(Date.now()), recvWindow: "5000" });
  const k = await crypto.subtle.importKey("raw", new TextEncoder().encode(env.BINANCE_SECRET_KEY), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  q.set("signature", Array.from(new Uint8Array(await crypto.subtle.sign("HMAC", k, new TextEncoder().encode(q.toString()))), (b) => b.toString(16).padStart(2, "0")).join(""));
  return ask("https://testnet.binance.vision/api/v3/order?" + q, { method, headers: { "X-MBX-APIKEY": env.BINANCE_API_KEY } });
}

export async function lookupOrder(env: any, cid: string, deps: { fetchImpl?: typeof fetch; now?: number } = {}): Promise<{ resolved: boolean; message: string }> {
  const kv = env.ETI_EXECUTION_LOG, r = (await readRecords(kv)).map((x) => x.record).find((x) => x.clientOrderId === cid && x.outcome === "unknown");
  if (!r) return { resolved: true, message: "Already reconciled." };
  let found: any = null, missing = false;
  try {
    if (r.broker === "bitget") {
      const spot = r.market === "spot";
      const data = await bitgetGetSigned(env, spot ? "/api/v2/spot/trade/orderInfo" : "/api/v2/mix/order/detail", spot ? { clientOid: cid } : { symbol: r.symbol, productType: r.productType ?? String(r.market ?? "usdt-futures").toUpperCase(), clientOid: cid }, { fetchImpl: deps.fetchImpl });
      found = Array.isArray(data) ? data[0] ?? null : data?.orderId ? data : null;
      missing = Array.isArray(data) && !data.length;
    } else if (r.broker === "oanda") {
      found = ((await oandaApi(env, "/v3/accounts/" + encodeURIComponent(env.OANDA_ACCOUNT_ID) + "/orders/@" + encodeURIComponent(cid), {}, { fetchImpl: deps.fetchImpl })) as any).order ?? null;
    } else if (r.broker === "alpaca" || r.broker === "binance") found = await signedTestnet(env, r.broker, "GET", r.symbol, cid, deps.fetchImpl);
  } catch (e: any) { missing = e?.notFound === true || /^bitget_(40109|25204)$/.test(e?.code ?? "") || /oanda_http_404/.test(e?.message ?? ""); }
  if (found) {
    await markResolved(kv, cid, "executed", "found on the exchange", { brokerOrderId: found.orderId ?? found.id ?? null, brokerStatus: found.status ?? found.state ?? null });
    return { resolved: true, message: "The exchange has this order (" + (found.status ?? found.state ?? "accepted") + ")." };
  }
  if (missing && (deps.now ?? Date.now()) - Date.parse(r.at) >= SETTLE_MS) {
    await markResolved(kv, cid, "broker_rejected", "the exchange has no order with this id");
    return { resolved: true, message: "The exchange has no such order. New orders are allowed again." };
  }
  return { resolved: false, message: missing ? "Not on the exchange yet. Try again in a minute." : "The exchange could not be read, so the order stays unknown." };
}
