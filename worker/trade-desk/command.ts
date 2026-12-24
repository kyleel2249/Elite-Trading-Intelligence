/** Trade page command centre: one snapshot of agents, positions, orders, executions and PnL, plus position close / order cancel. */
import { authenticate, isOperator, rateLimit } from "../auth/session.ts";
import { bitgetCreds, bitgetGetSigned, bitgetSign, getAssets, getOpenOrders, getPositions, signedNow } from "../bitget/api.ts";
import { getMarketData, type Ticker } from "../market.ts";
import { ensureInit } from "../portfolio/engine.ts";
import { openStore } from "../portfolio/store.ts";
import { liveBlockers, readControl } from "./control.ts";

const reply = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store", "x-content-type-options": "nosniff" } });
const n = (v: unknown) => (Number.isFinite(Number(v)) ? Number(v) : 0);
const list = (v: any): any[] => (Array.isArray(v) ? v : Array.isArray(v?.entrustedList) ? v.entrustedList : Array.isArray(v?.list) ? v.list : []);

async function parse(kv: any, key: string): Promise<any> {
  try { return JSON.parse((await kv?.get(key)) || "null"); } catch { return null; }
}

async function mark(symbol: string): Promise<number> {
  try {
    const r = await getMarketData("ticker", { symbol, interval: "1m", limit: 1, market: "futures" }, ["bitget_mix"]);
    return n((r.data as Ticker).lastPrice);
  } catch { return 0; }
}

async function demoBook(env: any) {
  const store = openStore(env, "internal_paper");
  if (!store) return { error: "Demo portfolio storage is not configured." };
  const now = Date.now();
  await ensureInit(env, now);
  const { ledger }: any = await store.ledgerFast(now);
  const held = (Object.values(ledger.positions ?? {}) as any[]).filter((p) => n(p.qty) !== 0);
  const positions = await Promise.all(held.map(async (p) => {
    const entry = n(p.avgEntry), qty = n(p.qty), price = (await mark(p.symbol)) || n(ledger.marks?.[p.symbol]) || entry;
    return { symbol: p.symbol, side: qty > 0 ? "long" : "short", size: Math.abs(qty), entry, mark: price, pnl: (price - entry) * qty, pnlPct: entry ? ((price - entry) / entry) * 100 * Math.sign(qty) : 0, leverage: 1, stop: n(p.levels?.stop) || null, target: n(p.levels?.tp1) || null };
  }));
  const all = Object.values(ledger.orders ?? {}) as any[];
  const shape = (o: any) => ({ id: String(o.id ?? o.orderId ?? o.clientOrderId ?? ""), symbol: o.symbol, side: o.side, type: o.type, size: n(o.qty ?? o.quantity), price: n(o.avgFillPrice ?? o.limitPrice ?? o.price) || null, status: o.status, at: o.updatedAt ?? o.createdAt ?? o.at ?? null });
  const openStatus = ["pending", "open", "partially_filled"];
  const start = n(ledger.startingBalance), unrealized = positions.reduce((s, p) => s + p.pnl, 0);
  const equity = n(ledger.cash) + positions.reduce((s, p) => s + p.mark * p.size * (p.side === "long" ? 1 : -1), 0);
  const done = (ledger.closed ?? []) as any[], today = new Date(now).setUTCHours(0, 0, 0, 0);
  return {
    exchange: "ETI Paper (demo)", currency: String(ledger.currency || "USDT"),
    account: { balance: equity - unrealized, equity, available: n(ledger.cash), usedMargin: positions.reduce((s, p) => s + p.entry * p.size, 0), unrealized, realized: equity - start - unrealized, total: equity - start,
      today: done.filter((t) => n(t.exitAt) >= today).reduce((s, t) => s + n(t.net), 0) + unrealized, openPositions: positions.length, activeOrders: all.filter((o) => openStatus.includes(o.status)).length,
      trades: done.length, winRate: done.length ? (done.filter((t) => n(t.net) > 0).length / done.length) * 100 : null },
    closed: done.slice(-30).reverse().map((t) => ({ symbol: t.symbol, side: t.direction, pnl: n(t.net), entry: n(t.entryPrice), exit: n(t.exitPrice), at: n(t.exitAt) })),
    positions,
    orders: all.filter((o) => openStatus.includes(o.status)).map(shape),
    executions: all.filter((o) => !openStatus.includes(o.status)).slice(-30).reverse().map(shape),
    curve: (ledger.curve ?? []).slice(-200).map((p: any) => n(p.equity)),
  };
}

async function liveBook(env: any) {
  if (!bitgetCreds(env).complete) return { error: "Bitget API credentials are missing on the Worker." };
  const errors: string[] = [];
  const safe = async (label: string, p: Promise<unknown>) => p.catch((e) => { errors.push(label + ": " + (e instanceof Error ? e.message : "unavailable")); return null; });
  const [assets, rawPositions, rawOrders, history] = await Promise.all([
    safe("account", getAssets(env, "usdt-futures")),
    safe("positions", getPositions(env, "usdt-futures")),
    safe("orders", getOpenOrders(env, "usdt-futures")),
    safe("history", bitgetGetSigned(env, "/api/v2/mix/position/history-position", { productType: "USDT-FUTURES", limit: "100" }, {})),
  ]);
  const positions = list(rawPositions).filter((p) => n(p.total ?? p.size) > 0).map((p) => {
    const margin = n(p.marginSize), pnl = n(p.unrealizedPL);
    return { symbol: p.symbol, side: String(p.holdSide ?? p.posSide ?? "long").toLowerCase(), size: n(p.total ?? p.size), entry: n(p.openPriceAvg), mark: n(p.markPrice), pnl, pnlPct: margin ? (pnl / margin) * 100 : 0, leverage: n(p.leverage), marginMode: p.marginMode, liquidation: n(p.liquidationPrice) || null, stop: n(p.stopLoss) || null, target: n(p.takeProfit) || null };
  });
  const closed = list(history).map((h) => ({ symbol: h.symbol, side: h.holdSide, pnl: n(h.netProfit ?? h.pnl), entry: n(h.openAvgPrice), exit: n(h.closeAvgPrice), at: n(h.utime ?? h.uTime ?? h.ctime ?? h.cTime) })).sort((a, b) => a.at - b.at);
  let sum = 0;
  const curve = closed.map((c) => (sum += c.pnl));
  const row: any = (Array.isArray(assets) ? assets.find((a: any) => String(a.marginCoin).toUpperCase() === "USDT") : assets) ?? {};
  const unrealized = positions.reduce((s, p) => s + p.pnl, 0), wins = closed.filter((c) => c.pnl > 0).length;
  const logs: any[] = [];
  try {
    const found = await env.ETI_EXECUTION_LOG?.list({ prefix: "exec:live:rec:", limit: 1000 });
    for (const k of (found?.keys ?? []).slice(-30).reverse()) {
      const r = await parse(env.ETI_EXECUTION_LOG, k.name);
      if (r) logs.push({ symbol: r.symbol, side: r.side, type: r.type, size: r.quantity, price: r.referencePrice, status: r.outcome, at: r.at, by: r.executionSource?.sourceName });
    }
  } catch { errors.push("execution log unavailable"); }
  // A failed or empty exchange read is reported as unknown (null), never as zero.
  const num = (v: unknown) => (v !== null && v !== undefined && v !== "" && Number.isFinite(Number(v)) ? Number(v) : null);
  const havePos = rawPositions !== null, haveHist = history !== null, today = new Date().setUTCHours(0, 0, 0, 0);
  const equity = num(row.accountEquity ?? row.usdtEquity), open = num(row.unrealizedPL) ?? (havePos ? unrealized : null);
  return {
    exchange: "Bitget USDT-M futures", currency: "USDT",
    account: { balance: equity !== null && open !== null ? equity - open : null, equity, available: num(row.available), unrealized: open,
      usedMargin: havePos ? list(rawPositions).reduce((s, p) => s + n(p.marginSize), 0) : null,
      realized: haveHist ? sum : null, total: haveHist && open !== null ? sum + open : null,
      today: haveHist && open !== null ? closed.filter((c) => c.at >= today).reduce((s, c) => s + c.pnl, 0) + open : null,
      openPositions: havePos ? positions.length : null, activeOrders: rawOrders !== null ? list(rawOrders).length : null,
      trades: haveHist ? closed.length : null, winRate: haveHist && closed.length ? (wins / closed.length) * 100 : null },
    positions,
    orders: list(rawOrders).map((o) => ({ id: String(o.orderId ?? ""), symbol: o.symbol, side: o.side, type: o.orderType, size: n(o.size), price: n(o.price) || null, status: o.status ?? o.state })),
    executions: logs,
    closed: closed.slice(-30).reverse(),
    curve,
    error: errors.join(" · ") || undefined,
  };
}

async function send(env: any, path: string, payload: Record<string, unknown>): Promise<Response> {
  const c = bitgetCreds(env);
  if (!c.complete) return reply({ error: "credentials_missing", message: "Bitget credentials are missing." }, 503);
  const body = JSON.stringify(payload), ts = String(signedNow({}));
  const sign = await bitgetSign(c.secret!, ts, "POST", path, "", body);
  try {
    const r = await fetch("https://api.bitget.com" + path, { method: "POST", body, signal: AbortSignal.timeout(12000), headers: { "ACCESS-KEY": c.key!, "ACCESS-SIGN": sign, "ACCESS-TIMESTAMP": ts, "ACCESS-PASSPHRASE": c.passphrase!, "Content-Type": "application/json", locale: "en-US" } });
    const data: any = await r.json().catch(() => ({}));
    const failed = data?.data?.failureList?.[0];
    if (!r.ok || data?.code !== "00000" || failed) return reply({ error: "broker_rejected", message: String(failed?.errorMsg ?? data?.msg ?? "Bitget rejected the request").slice(0, 240) }, 502);
    return reply({ ok: true });
  } catch { return reply({ error: "broker_outcome_unknown", message: "No answer from Bitget. Check Bitget before retrying." }, 502); }
}

/** `env` must already carry defaults and the KV compatibility layer. Live account data and actions need an operator or the API token. */
export async function commandCentre(request: Request, env: any): Promise<Response> {
  const auth = await authenticate(request, env), operator = isOperator(auth), kv = env.ETI_EXECUTION_LOG;
  if (request.method === "GET") {
    const wantLive = new URL(request.url).searchParams.get("mode") === "live";
    const [control, last, heartbeat, lastSuccess] = await Promise.all([readControl(kv), parse(kv, "agent-autopilot:last"), parse(kv, "agent-autopilot:heartbeat"), parse(kv, "agent-autopilot:last-success")]);
    let book: any;
    if (wantLive && !operator) book = { locked: true, error: "Enter the API token to see the live account." };
    else if (!wantLive && !operator && !auth.open && !auth.scopes.has("paper")) book = { locked: true, error: "Start a demo session to see the demo account." };
    else {
      try { book = wantLive ? await liveBook(env) : await demoBook(env); }
      catch (e) { book = { error: e instanceof Error ? e.message : "Account unavailable." }; }
    }
    return reply({ at: Date.now(), mode: wantLive ? "live" : "demo", agents: { control, last, heartbeat, lastSuccess }, killSwitch: env.ETI_KILL_SWITCH === "true", liveBlockers: liveBlockers(env), book });
  }
  if (request.method !== "POST") return reply({ error: "method_not_allowed" }, 405);
  if (!operator) return reply({ error: "unauthorized", message: "Closing or cancelling live trades needs the API token." }, 401);
  const limit = await rateLimit(env, "command:" + (request.headers.get("cf-connecting-ip") || "operator"), 60, 600, Date.now());
  if (!limit.ok) return reply({ error: "rate_limited", message: "Too many requests." }, 429);
  const body: any = await request.json().catch(() => null);
  const symbol = String(body?.symbol ?? "").toUpperCase();
  if (!/^[A-Z0-9]{5,24}$/.test(symbol)) return reply({ error: "invalid_symbol" }, 400);
  // Closing and cancelling only reduce risk, so they stay available while the kill switch is on.
  if (body.action === "close") return send(env, "/api/v2/mix/order/close-positions", { symbol, productType: "USDT-FUTURES", ...(body.holdSide === "long" || body.holdSide === "short" ? { holdSide: body.holdSide } : {}) });
  if (body.action === "cancel" && /^[0-9]{5,30}$/.test(String(body.orderId))) return send(env, "/api/v2/mix/order/cancel-order", { symbol, productType: "USDT-FUTURES", orderId: String(body.orderId) });
  return reply({ error: "invalid_action" }, 400);
}
