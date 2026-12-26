/** Every completed trade, winning or losing, from every book. A field the book does not record stays null. */
import { bitgetCreds, bitgetGetSigned } from "../bitget/api.ts";
import { oandaApi, oandaConfigured } from "../oanda.ts";
import { KVPaperStore } from "../algo/paper.ts";
import { openStore } from "../portfolio/store.ts";
import { readRecords } from "./unknown.ts";
import { demoState } from "../demo-simulator.ts";

export interface Trade {
  ref: string; venue: string; symbol: string; side: "buy" | "sell" | null; entry: number | null; exit: number | null; qty: number | null;
  openedAt: number | null; closedAt: number; gross: number | null; fees: number | null; funding: number | null; net: number | null;
  agent: string; strategy: string; reason: string;
}
const num = (v: unknown) => (v !== null && v !== undefined && v !== "" && Number.isFinite(Number(v)) ? Number(v) : null);
const BOT: Record<string, string> = { scalping: "Scalping bot", day_trading: "Day trading bot" };
const who = (r: any) => ({ agent: BOT[r?.executionSource?.strategyId] ?? r?.executionSource?.sourceName ?? "Not recorded", strategy: r?.executionSource?.strategyId ?? (r?.executionSource?.actorType === "manual_user" ? "Manual" : "Not recorded") });
const ARCHIVE = "trade-archive:live";

export function paperTrades(ledger: any, records: any[] = [], venue = "ETI Paper"): Trade[] {
  const byId = new Map(records.map((r) => [r.clientOrderId, r]));
  return ((ledger?.closed ?? []) as any[]).map((c) => {
    const first = ledger.orders?.[c.fills?.[0]?.orderId], last = ledger.orders?.[c.fills?.[c.fills.length - 1]?.orderId], info = who(byId.get(first?.clientOrderId));
    return { ref: c.id, venue, symbol: c.symbol, side: "buy" as const, entry: num(c.entryPrice), exit: num(c.exitPrice), qty: num(c.qty), openedAt: num(c.entryAt), closedAt: c.exitAt, gross: num(c.gross), fees: c.unknownFees ? null : num(c.fees), funding: null, net: num(c.net),
      agent: info.agent, strategy: c.strategy ?? info.strategy, reason: String(last?.reason ?? "Manual or not recorded").replace(/_/g, " ") };
  });
}

/** The app's opening order for an exchange position, matched by symbol, side and time. */
function opening(records: any[], symbol: string, side: string, openedAt: number | null) {
  return openedAt ? records.find((r) => r.mode === "live" && !r.reduceOnly && r.tradeSide !== "close" && ["executed", "filled", "accepted"].includes(r.outcome) && r.symbol === symbol && r.side === side && Date.parse(r.at) <= openedAt + 120_000 && Date.parse(r.at) >= openedAt - 900_000) : null;
}

async function liveTrades(env: any, records: any[], warnings: string[], fetchImpl?: typeof fetch): Promise<Trade[]> {
  const out: Trade[] = [];
  if (bitgetCreds(env).complete) for (const productType of ["USDT-FUTURES", "USDC-FUTURES", "COIN-FUTURES"]) {
    try {
      let idLessThan: string | undefined;
      for (let page = 0; page < 5; page++) {
        const data: any = await bitgetGetSigned(env, "/api/v2/mix/position/history-position", { productType, limit: "100", idLessThan }, { fetchImpl });
        const list: any[] = data?.list ?? [];
        for (const h of list) {
          const side = h.holdSide === "short" ? "sell" : "buy", openedAt = num(h.ctime ?? h.cTime), closedAt = num(h.utime ?? h.uTime)!, info = who(opening(records, h.symbol, side, openedAt)), open = num(h.openFee), close = num(h.closeFee);
          out.push({ ref: String(h.positionId ?? h.symbol + ":" + closedAt), venue: "Bitget " + productType, symbol: h.symbol, side, entry: num(h.openAvgPrice), exit: num(h.closeAvgPrice), qty: num(h.closeTotalPos), openedAt, closedAt,
            gross: num(h.pnl), fees: open === null || close === null ? null : -(open + close), funding: num(h.totalFunding), net: num(h.netProfit), ...info, reason: "Closed on the exchange" });
        }
        if (list.length < 100 || !data.endId) break;
        idLessThan = String(data.endId);
      }
    } catch { warnings.push("Bitget " + productType + " history could not be read"); }
  }
  if (oandaConfigured(env)) try {
    const data: any = await oandaApi(env, "/v3/accounts/" + encodeURIComponent(env.OANDA_ACCOUNT_ID) + "/trades?state=CLOSED&count=500", {}, { fetchImpl });
    for (const t of data.trades ?? []) {
      const units = Number(t.initialUnits), side = units >= 0 ? "buy" : "sell", openedAt = Date.parse(t.openTime) || null, gross = num(t.realizedPL), funding = num(t.financing);
      out.push({ ref: "oanda:" + t.id, venue: "OANDA", symbol: t.instrument, side, entry: num(t.price), exit: num(t.averageClosePrice), qty: Math.abs(units), openedAt, closedAt: Date.parse(t.closeTime), gross, fees: null, funding,
        net: gross === null ? null : gross + (funding ?? 0), ...who(opening(records, t.instrument, side, openedAt)), reason: "Closed at the broker" });
    }
  } catch { warnings.push("OANDA history could not be read"); }
  return out;
}

export async function tradeHistory(env: any, mode: "live" | "demo", deps: { fetchImpl?: typeof fetch } = {}) {
  const kv = env.ETI_EXECUTION_LOG, warnings: string[] = [], trades: Trade[] = [];
  const guard = async (label: string, job: () => Promise<void>) => job().catch(() => { warnings.push(label + " history could not be read"); });
  const records = (await readRecords(kv).catch(() => [])).map((r) => r.record);
  if (mode === "live") {
    // Exchanges only keep recent history, so every trade seen is also kept here.
    let kept: Trade[] | null = [];
    try { kept = JSON.parse((await kv?.get(ARCHIVE)) || "[]"); } catch { kept = null; warnings.push("The saved trade archive could not be read"); }
    const all = new Map((kept ?? []).map((t) => [t.ref, t]));
    let changed = false;
    for (const t of await liveTrades(env, records, warnings, deps.fetchImpl)) {
      const old = all.get(t.ref);
      const next = old && old.agent !== "Not recorded" ? { ...t, agent: old.agent, strategy: old.strategy } : t;
      if (JSON.stringify(old) !== JSON.stringify(next)) { all.set(t.ref, next); changed = true; }
    }
    trades.push(...all.values());
    // Never overwrite an archive that could not be read.
    if (changed && kept) await kv?.put(ARCHIVE, JSON.stringify([...all.values()].sort((a, b) => b.closedAt - a.closedAt).slice(0, 5000))).catch(() => warnings.push("The trade archive could not be saved"));
  } else {
    await Promise.all([
      ...(["internal_paper", "exchange_testnet"] as const).map((e) => guard(e === "internal_paper" ? "Paper" : "Testnet", async () => { const s = openStore(env, e); if (s) trades.push(...paperTrades((await s.ledger()).ledger, records, e === "internal_paper" ? "ETI Paper" : "Testnet")); })),
      guard("Demo futures", async () => {
        for (const t of (await demoState(env)).closed) trades.push({ ...t, venue: "Demo futures (simulated)", funding: null });
      }),
      guard("Signal engine", async () => {
        for (const t of (kv ? (await new KVPaperStore(kv).load())?.closed ?? [] : []) as any[]) trades.push({ ref: t.id, venue: "Signal engine paper", symbol: t.symbol, side: t.direction ? (t.direction > 0 ? "buy" : "sell") : null, entry: num(t.entry), exit: num(t.exit), qty: num(t.qty), openedAt: t.openedAt, closedAt: t.closedAt,
          gross: num(t.pnl) !== null && num(t.fees) !== null ? t.pnl + t.fees : null, fees: num(t.fees), funding: null, net: num(t.pnl), agent: "Signal engine bot", strategy: t.engine, reason: t.reason ?? "Not recorded" });
      }),
      guard("Token engine", async () => {
        if (!env.ETI_PORTFOLIO_DB?.prepare) return;
        const found = (await env.ETI_PORTFOLIO_DB.prepare("SELECT * FROM eti_aoti_positions WHERE status='closed' ORDER BY closed_at DESC LIMIT 1000").all()).results ?? [];
        for (const r of found) { const p = JSON.parse(r.payload_json || "{}"); trades.push({ ref: "aoti:" + r.id, venue: "Token paper", symbol: r.symbol, side: "buy", entry: num(r.entry_price), exit: num(r.last_price), qty: num(r.quantity), openedAt: num(r.opened_at), closedAt: Number(r.closed_at), gross: null, fees: null, funding: null, net: num(r.realized_pnl_usd), agent: "Token opportunity bot", strategy: "AOTI", reason: p.exitReason ?? p.reason ?? "Not recorded" }); }
      }),
    ]);
  }
  return { at: Date.now(), trades: trades.sort((a, b) => b.closedAt - a.closedAt), warnings };
}
