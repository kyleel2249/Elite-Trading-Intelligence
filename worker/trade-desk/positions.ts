/**
 * Open positions from every book: what the exchange reports (live), and every simulated or testnet book (demo).
 * Each position carries one TPSL status, read from where the TPSL actually lives. Nothing here creates, edits or cancels a TPSL.
 */
import { describeTrail, tpslActivation, tpslConfig } from "./tpsl.ts";
import { compliantTrailing } from "./tpsl-live.ts";
import { KVPaperStore, PaperEngine, DEFAULT_PAPER_CONFIG } from "../algo/paper.ts";
import { loadMinuteBars } from "../algo/market-inputs.ts";
import { bitgetGetSigned, getFills, getPositions } from "../bitget/api.ts";
import { openStore } from "../portfolio/store.ts";
import { demoPositions } from "../demo-simulator.ts";
import { oandaConfigured, oandaOpenTrades } from "../oanda.ts";

export type TpslState = "active" | "waiting" | "partial" | "none" | "unknown" | "alert_only";
export interface Tpsl { state: TpslState; summary: string; trailing: string; lines: string[] }
export interface OpenPosition {
  key: string; book: "bitget" | "oanda" | "paper" | "testnet" | "algo" | "aoti" | "sim"; venue: string; symbol: string; side: "long" | "short";
  size: number; entry: number; mark: number | null; pnl: number | null; pnlPct: number | null; leverage: number | null; margin: number | null;
  marginMode?: string; liquidation?: number | null; openedAt: number | null; stop: number | null; target: number | null; tpsl: Tpsl;
  strategy: string; agent: string; entryReason: string; exitPlan: string; attribution: string;
  executions: string[]; orders: string[]; attention: string[]; monitored: string | null;
  canClose: boolean; canPartial: boolean; closeNote?: string; productType?: string; id?: string;
}

const PRODUCTS = [["usdt-futures", "USDT-FUTURES"], ["usdc-futures", "USDC-FUTURES"], ["coin-futures", "COIN-FUTURES"]] as const;
const num = (v: unknown) => (v !== null && v !== undefined && v !== "" && Number.isFinite(Number(v)) ? Number(v) : null);
const positive = (v: unknown) => { const n = num(v); return n !== null && n > 0 ? n : null; };
const rows = (v: any): any[] => (Array.isArray(v) ? v : Array.isArray(v?.entrustedList) ? v.entrustedList : Array.isArray(v?.list) ? v.list : []);
const when = (t: number) => new Date(t).toISOString().replace("T", " ").slice(0, 19) + " UTC";
const parse = async (kv: any, key: string): Promise<any> => { try { return JSON.parse((await kv?.get(key)) || "null"); } catch { return null; } };
async function keys(kv: any, prefix: string): Promise<string[]> {
  const out: string[] = []; let cursor: string | undefined;
  for (let i = 0; i < 10; i++) {
    const r: any = await kv?.list({ prefix, limit: 1000, ...(cursor ? { cursor } : {}) });
    if (!r) break;
    out.push(...r.keys.map((k: any) => k.name));
    if (r.list_complete !== false || !r.cursor) break;
    cursor = r.cursor;
  }
  return out.sort();
}

interface Who { strategy: string; agent: string; entryReason: string; attribution: string }
const UNKNOWN: Who = { strategy: "Not recorded", agent: "Not opened by this app, or the record has expired", entryReason: "No entry record is stored for this trade.", attribution: "none" };

async function who(kv: any, record: any, clientOrderId: string, attribution: string): Promise<Who> {
  const s = record?.executionSource ?? {}, why = await parse(kv, "trade-reason:" + clientOrderId);
  const detail = why ? [why.rationale?.join?.("; "), why.confidence ? "confidence " + Math.round(why.confidence * 100) + "%" : "", why.agreement ? "agreement " + Math.round(Math.abs(why.agreement) * 100) + "%" : "",
    why.strategies?.length ? "aligned strategies: " + why.strategies.join(", ") : "", why.agents?.length ? why.agents.join(" | ") : ""].filter(Boolean).join(". ") : "";
  return {
    strategy: s.strategyId || why?.style || (s.actorType === "manual_user" ? "Manual order" : "Not recorded"),
    agent: [s.sourceName, s.actorId].filter(Boolean).join(" · ") || "Not recorded",
    entryReason: [s.triggerReason, detail].filter(Boolean).join(". ") || "No reasoning was recorded with this order.",
    attribution,
  };
}

// ---------------------------------------------------------------------------------------------- Bitget (live, exchange-confirmed)
const PLAN_NAMES: Record<string, string> = { profit_plan: "Take profit", loss_plan: "Stop loss", pos_profit: "Position take profit", pos_loss: "Position stop loss", moving_plan: "Trailing stop" };

/** One TPSL status from the exchange's pending plan orders. TPSL means a trailing order that cannot exit below breakeven plus charges. */
export function liveTpsl(position: any, plans: any[] | null, side: "long" | "short", config = tpslConfig()): Tpsl {
  if (plans === null) return { state: "unknown", summary: "TPSL status could not be read from Bitget", trailing: "Unknown", lines: [] };
  const mine = plans.filter((o) => o.symbol === position.symbol && (!o.posSide || o.posSide === "net" || o.posSide === side) && /profit|loss|moving/.test(String(o.planType)));
  const lines = mine.map((o) => `${PLAN_NAMES[o.planType] ?? o.planType} at ${o.triggerPrice}${o.callbackRatio ? ", callback " + o.callbackRatio + "%" : ""}${positive(o.size) ? ", size " + o.size : ", whole position"} (${o.planStatus ?? "pending"})`);
  const entry = Number(position.openPriceAvg), trail = mine.filter((o) => o.planType === "moving_plan");
  const good = trail.filter((o) => compliantTrailing(o, entry, side, config));
  const hasSl = mine.some((o) => /loss/.test(o.planType)) || positive(position.stopLoss) !== null;
  const trailing = good.length ? "Trails " + good[0].callbackRatio + "% once price reaches " + good[0].triggerPrice : "No trailing profit stop on the exchange yet";
  const state: TpslState = hasSl ? "partial" : good.length ? "active" : "none";
  const summary = hasSl ? "A stop-loss order is still on Bitget; it is removed on the next pass" : good.length ? "TPSL set on Bitget" : "No TPSL on the exchange yet";
  return { state, summary, trailing, lines };
}

async function openingRecords(kv: any) {
  const all = (await keys(kv, "exec:live:rec:")).reverse().slice(0, 150);
  const cache = new Map<string, any>();
  return async (symbol: string, side: "long" | "short", openedAt: number | null) => {
    for (const key of all) {
      if (!cache.has(key)) cache.set(key, await parse(kv, key));
      const r = cache.get(key);
      if (!r || r.symbol !== symbol || !["executed", "filled", "accepted"].includes(r.outcome) || r.reduceOnly || r.tradeSide === "close" || r.side !== (side === "long" ? "buy" : "sell")) continue;
      const at = Date.parse(r.at);
      if (openedAt && (at > openedAt + 120_000 || at < openedAt - 900_000)) continue;
      return r;
    }
    return null;
  };
}

export async function bitgetPositions(env: any, deps: { fetchImpl?: typeof fetch } = {}) {
  const kv = env.ETI_EXECUTION_LOG, warnings: string[] = [], out: OpenPosition[] = [], raw: any[] = [];
  let usdtRead = false;
  await Promise.all(PRODUCTS.map(async ([market, productType]) => {
    try {
      const held = rows(await getPositions(env, market, deps)).filter((p) => Number(p.total ?? p.size) > 0);
      if (market === "usdt-futures") usdtRead = true;
      if (!held.length) return;
      const [plans, fills] = await Promise.all([
        bitgetGetSigned(env, "/api/v2/mix/order/orders-plan-pending", { productType, planType: "profit_loss" }, deps).then(rows).catch(() => null),
        getFills(env, market, { limit: 100 }, deps).catch(() => null),
      ]);
      for (const p of held) raw.push({ p, productType, plans, fills });
    } catch (e) { warnings.push(productType + " positions could not be read: " + (e instanceof Error ? e.message : "unavailable")); }
  }));
  const find = raw.length ? await openingRecords(kv) : null;
  for (const { p, productType, plans, fills } of raw) {
    const side = String(p.holdSide ?? p.posSide ?? "long").toLowerCase() === "short" ? "short" : "long";
    const size = Number(p.total ?? p.size), margin = num(p.marginSize), pnl = num(p.unrealizedPL), mark = positive(p.markPrice), liq = positive(p.liquidationPrice);
    const openedAt = positive(p.cTime ?? p.ctime), tpsl = liveTpsl(p, plans, side, tpslConfig(env));
    const record = await find!(p.symbol, side, openedAt);
    const attribution = record ? await who(kv, record, record.clientOrderId, "matched to the app's order by symbol, side and time") : UNKNOWN;
    const attention: string[] = [];
    if (tpsl.state !== "active") attention.push(tpsl.summary);
    if (liq && mark && Math.abs(mark - liq) / mark < 0.1) attention.push("Within 10% of liquidation");
    const executions = fills === null ? ["Fill history could not be read from Bitget."]
      : (fills as any[]).filter((f) => f.symbol === p.symbol && (!openedAt || f.ts >= openedAt - 60_000)).map((f) => `${when(f.ts)} · ${f.side}${f.tradeSide ? " (" + f.tradeSide + ")" : ""} ${f.qty} @ ${f.price} · fee ${f.fee} ${f.feeCoin}`);
    out.push({
      key: `bitget:${productType}:${p.symbol}:${side}`, book: "bitget", venue: "Bitget " + productType, productType, symbol: p.symbol, side, size,
      entry: Number(p.openPriceAvg), mark, pnl, pnlPct: pnl !== null && margin ? (pnl / margin) * 100 : null, leverage: num(p.leverage), margin, marginMode: p.marginMode, liquidation: liq, openedAt,
      stop: positive(p.stopLoss), target: positive(p.takeProfit), tpsl, ...attribution,
      exitPlan: "Bitget closes the position when a TPSL order triggers. No exit has happened for the open size.",
      executions, orders: tpsl.lines.map((l) => "TPSL · " + l), attention,
      monitored: tpsl.state === "active" ? "TPSL held by the exchange" : null, canClose: true, canPartial: true,
    });
  }
  return { positions: out, warnings, usdtRead };
}

// ---------------------------------------------------------------------------------------------- OANDA (live or practice account)
export async function oandaPositions(env: any, deps: { fetchImpl?: typeof fetch } = {}) {
  if (!oandaConfigured(env)) return { positions: [] as OpenPosition[], warnings: [] as string[] };
  try {
    const found = await oandaOpenTrades(env, deps), find = found.trades.length ? await openingRecords(env.ETI_EXECUTION_LOG) : null;
    const positions: OpenPosition[] = [];
    for (const t of found.trades) {
      const units = Number(t.currentUnits), side = units >= 0 ? "long" : "short", size = Math.abs(units), openedAt = Date.parse(t.openTime) || null;
      const pnl = num(t.unrealizedPL), margin = positive(t.marginUsed), stop = positive(t.stopLossOrder?.price), target = positive(t.takeProfitOrder?.price), distance = t.trailingStopLossOrder?.distance;
      const state: TpslState = stop ? "partial" : distance ? "active" : "waiting";
      const lines = [target ? "Take profit at " + target : "", stop ? "Stop loss at " + stop : "", distance ? "Trailing profit stop, distance " + distance : ""].filter(Boolean);
      const arms = tpslActivation(Number(t.price), side, tpslConfig(env)).toPrecision(8);
      const tpsl: Tpsl = { state, lines, summary: stop ? "A stop-loss order is still on OANDA; it is removed on the next pass" : distance ? "TPSL active on OANDA" : "TPSL waiting: arms at " + +arms,
        trailing: distance ? "Trailing active (distance " + distance + ")" : "Not armed: the trade is not far enough in profit" };
      const record = await find!(t.instrument, side, openedAt);
      positions.push({
        key: "oanda:" + t.id, id: String(t.id), book: "oanda", venue: "OANDA " + (env.OANDA_ENVIRONMENT === "practice" ? "practice" : "live"), symbol: t.instrument, side, size,
        entry: Number(t.price), mark: found.prices[t.instrument] ?? null, pnl, pnlPct: pnl !== null && margin ? (pnl / margin) * 100 : null, leverage: null, margin, openedAt, stop, target, tpsl,
        ...(record ? await who(env.ETI_EXECUTION_LOG, record, record.clientOrderId, "matched to the app's order by symbol, side and time") : UNKNOWN),
        exitPlan: "OANDA closes the trade when the trailing profit stop or a take profit triggers. There is no stop loss.", executions: [`${when(openedAt ?? 0)} · opened ${size} @ ${t.price}`], orders: lines.map((l) => "TPSL · " + l),
        attention: state === "partial" ? [tpsl.summary] : [], monitored: state === "active" ? "TPSL held by the broker" : "Checked every minute", canClose: true, canPartial: true,
      });
    }
    return { positions, warnings: [] as string[] };
  } catch (e) { return { positions: [] as OpenPosition[], warnings: ["OANDA trades could not be read: " + (e instanceof Error ? e.message : "unavailable")] }; }
}

// ---------------------------------------------------------------------------------------------- simulated and testnet books
const price = async (env: any, symbol: string): Promise<number | null> => { try { return positive((await loadMinuteBars(env, symbol, null, Date.now())).price); } catch { return null; } };

/** ETI internal paper and exchange testnet ledgers. `marks` are prices the caller already has. */
export async function ledgerPositions(env: any, ledger: any, environment: "internal_paper" | "exchange_testnet", monitorAlive: boolean, marks: Record<string, number | null> = {}) {
  const kv = env.ETI_EXECUTION_LOG, held = (Object.values(ledger.positions ?? {}) as any[]).filter((p) => Number(p.qty) > 0), internal = environment === "internal_paper";
  if (!held.length) return [] as OpenPosition[];
  const records = await keys(kv, internal ? "exec:paper:rec:" : "order:"), orders = Object.values(ledger.orders ?? {}) as any[];
  return Promise.all(held.map(async (p): Promise<OpenPosition> => {
    const current = marks[p.symbol] ?? (await price(env, p.symbol)), mark = current ?? positive(ledger.marks?.[p.symbol]), entry = Number(p.avgEntry), size = Number(p.qty), pnl = mark === null ? null : (mark - entry) * size;
    const opening = String(p.fillIds?.[0] ?? "").split("|")[0], openingOrder: any = ledger.orders?.[opening], cid = openingOrder?.clientOrderId ?? opening.replace(/^paper-/, "");
    const key = records.find((k) => k.endsWith(":" + cid)), record = key ? await parse(kv, key) : null;
    const lv = p.levels ?? { stop: null, tp: [], hit: [] }, targets = (lv.tp ?? []) as (number | null)[], config = tpslConfig(env);
    const store = internal ? openStore(env, "internal_paper") : null, trail = store ? await store.kvGet<any>("tpsl:" + p.id, null).catch(() => null) : null;
    const lines = [internal ? describeTrail(trail, entry, "long", config) : "", ...targets.map((t, i) => (t === null ? "" : `TP${i + 1} at ${t} (${[40, 30, 30][i]}%) · ${lv.hit?.[i] ? "filled" : "waiting"}`))].filter(Boolean);
    const state: TpslState = !internal ? (lines.length ? "alert_only" : "none") : trail?.stop ? "active" : "waiting";
    const tpsl: Tpsl = { state, lines, trailing: trail?.stop ? "Exits at " + +trail.stop.toPrecision(8) : "Not armed: not far enough in profit",
      summary: internal ? describeTrail(trail, entry, "long", config) : state === "none" ? "No TPSL on the testnet" : "Testnet levels are alert only; no exchange order" };
    const attention = internal ? [] : [tpsl.summary];
    if (current === null) attention.push(mark === null ? "No current price" : "Price is not live: showing the last recorded one");
    if (internal && !monitorAlive) attention.push("The scheduler that executes this TPSL has not reported recently");
    const fills = ((ledger.fills ?? []) as any[]).filter((f) => f.positionId === p.id);
    const info = record ? await who(kv, record, cid, "from the order that opened the position") : { ...UNKNOWN, strategy: p.strategy ?? "Not recorded", agent: openingOrder?.venue ?? "Not recorded" };
    return {
      key: `${environment}:${p.symbol}`, book: internal ? "paper" : "testnet", venue: internal ? "ETI Paper (demo)" : "Exchange testnet (" + p.venue + ")", symbol: p.symbol, side: "long", size, entry, mark, pnl,
      pnlPct: pnl === null || !entry ? null : (pnl / (entry * size)) * 100, leverage: 1, margin: entry * size, openedAt: p.openedAt ?? null, stop: trail?.stop ?? null, target: targets.find((t, i) => t !== null && !lv.hit?.[i]) ?? null, tpsl, ...info,
      exitPlan: fills.some((f) => f.side === "sell") ? "Partly exited: " + fills.filter((f) => f.side === "sell").map((f) => `${f.qty} @ ${f.price} (${ledger.orders?.[f.orderId]?.reason ?? "manual"})`).join("; ") : "No exit yet. " + (internal ? "The TPSL exits only in profit; there is no stop loss." : "Exit is manual."),
      executions: fills.map((f) => `${when(f.at)} · ${f.side} ${f.qty} @ ${f.price}${f.fee === null ? "" : " · fee " + Number(f.fee).toFixed(4)}`),
      orders: orders.filter((o) => o.symbol === p.symbol && o.createdAt >= (p.openedAt ?? 0) - 1000).map((o) => `${o.side} ${o.type} ${o.qty} · ${o.status}${o.reason ? " · " + o.reason : ""}`),
      attention, monitored: internal && monitorAlive ? "Checked every minute by the paper engine" : null,
      canClose: true, canPartial: true,
    };
  }));
}

/** Positions held by the Swift/Gainz paper engine. Its stop moves to break-even after TP1 and trails after TP2. */
export async function algoPositions(env: any): Promise<OpenPosition[]> {
  const kv = env.ETI_EXECUTION_LOG;
  if (!kv) return [];
  const state = await new KVPaperStore(kv).load().catch(() => null);
  return Promise.all((state?.positions ?? []).map(async (p): Promise<OpenPosition> => {
    const mark = await price(env, p.symbol), pnl = mark === null ? null : (mark - p.entry) * p.remainingQty * p.direction, cost = p.entry * p.remainingQty;
    const config = tpslConfig(env), side = p.direction > 0 ? "long" as const : "short" as const, note = describeTrail(p.tpsl, p.entry, side, config);
    const lines = [note, ...p.targets.map((t) => `${t.label} at ${t.price} (${Math.round(t.fraction * 100)}%) · ${t.hit ? "filled" : "waiting"}`)];
    const trailing = p.tpsl?.stop ? "Exits at " + +p.tpsl.stop.toPrecision(8) : "Not armed: not far enough in profit";
    return {
      key: "algo:" + p.clientOrderId, id: p.clientOrderId, book: "algo", venue: "Signal engine paper", symbol: p.symbol, side: p.direction > 0 ? "long" : "short", size: p.remainingQty, entry: p.entry, mark, pnl,
      pnlPct: pnl === null || !cost ? null : (pnl / cost) * 100, leverage: 1, margin: cost, openedAt: p.openedAt, stop: p.tpsl?.stop ?? null, target: p.targets.find((t) => !t.hit)?.price ?? null,
      tpsl: { state: p.tpsl?.stop ? "active" : "waiting", summary: note, trailing, lines },
      strategy: p.engine, agent: "Signal paper engine", entryReason: "Opened from a " + p.engine + " signal with confidence " + p.confidence + ".", attribution: "from the engine's own position",
      exitPlan: "TPSL once armed, otherwise TP1, TP2, TP3. No stop loss. " + trailing + ".", executions: [`${when(p.openedAt)} · opened ${p.qty} @ ${p.entry}`, ...p.targets.filter((t) => t.hit).map((t) => t.label + " filled at " + t.price)], orders: [],
      attention: mark === null ? ["No current price"] : [], monitored: "Managed by the signal engine cycle", canClose: true, canPartial: true,
    };
  }));
}

/** On-chain token paper positions (AOTI). Exits are fixed rules in the AOTI engine. */
export async function aotiPositions(env: any): Promise<OpenPosition[]> {
  if (!env.ETI_PORTFOLIO_DB?.prepare) return [];
  let found: any[] = [];
  try { found = (await env.ETI_PORTFOLIO_DB.prepare("SELECT * FROM eti_aoti_positions WHERE status='open' ORDER BY opened_at DESC LIMIT 50").all()).results ?? []; } catch { return []; }
  return found.map((r) => {
    const p = JSON.parse(r.payload_json || "{}"), entry = Number(r.entry_price), mark = positive(r.last_price), notional = Number(r.notional_usd) * Number(r.remaining_pct) / 100;
    const pnl = mark === null || !entry ? null : notional * ((mark - entry) / entry);
    const armed = p.tpsl?.stop ?? null, trailing = p.takeProfit2xDone && p.takeProfit4xDone ? "Trailing active: 25% below the high" : armed ? "Exits at " + +armed.toPrecision(8) : "Not armed: not far enough in profit";
    return {
      key: "aoti:" + r.id, id: String(r.id), book: "aoti" as const, venue: "Token paper (" + r.chain + ")", symbol: r.symbol, side: "long" as const, size: Number(r.quantity) * Number(r.remaining_pct) / 100, entry, mark, pnl,
      pnlPct: pnl === null || !notional ? null : (pnl / notional) * 100, leverage: 1, margin: notional, openedAt: Number(r.opened_at), stop: armed, target: null,
      tpsl: { state: armed ? "active" as const : "waiting" as const, summary: armed ? "TPSL armed in the token engine" : "TPSL waiting for enough profit", trailing, lines: ["TPSL trails 10% once past costs; no stop loss", "Take 40% at 2x, 30% at 4x", "Trail the rest 25% below the high", "Time exit after 25 minutes"] },
      strategy: "AOTI opportunity", agent: "AOTI engine", entryReason: "Passed the AOTI market and security gates.", attribution: "from the engine's own position",
      exitPlan: "Trailing profit stop, staged take profits, trailing runner or 25-minute time exit. No stop loss.", executions: [`${when(Number(r.opened_at))} · opened ${r.quantity} @ ${entry}`], orders: [], attention: mark === null ? ["No current price"] : [],
      monitored: "Managed by the token engine cycle", canClose: true, canPartial: false, closeNote: "This engine only supports a full close.",
    };
  });
}

/** Credential-free Demo futures positions (long and short). */
export async function simPositions(env: any): Promise<OpenPosition[]> {
  const held = await demoPositions(env, (s) => price(env, s));
  return held.map((p) => {
    const cost = p.entryPrice * p.quantity, lines = [p.stop ? "Stop at " + +p.stop.toPrecision(8) : "No stop", p.takeProfit ? "Take profit at " + +p.takeProfit.toPrecision(8) : "No take profit"];
    return {
      key: "sim:" + p.symbol, id: p.clientOrderId, book: "sim" as const, venue: "Demo futures (simulated)", symbol: p.symbol, side: p.direction, size: p.quantity, entry: p.entryPrice, mark: p.markPrice, pnl: p.unrealizedPnl,
      pnlPct: cost ? (p.unrealizedPnl / (cost / p.leverage)) * 100 : null, leverage: p.leverage, margin: cost / p.leverage, openedAt: Date.parse(p.openedAt), stop: p.stop, target: p.takeProfit,
      tpsl: { state: p.stop || p.takeProfit ? "active" as const : "none" as const, summary: lines.join(" · "), trailing: "Fixed levels", lines },
      strategy: p.strategyId, agent: p.agentId, entryReason: "Simulated fill at the public market price.", attribution: "from the simulator's own position",
      exitPlan: "Closes at the stop or take profit (checked every minute), or when you close it.", executions: [`${when(Date.parse(p.openedAt))} · opened ${p.quantity} @ ${p.entryPrice}`], orders: [], attention: [],
      monitored: "Checked every minute", canClose: true, canPartial: true,
    };
  });
}

/** Demo view: every simulated or testnet book other than the primary ETI paper ledger. */
export async function otherDemoPositions(env: any, monitorAlive: boolean) {
  const warnings: string[] = [];
  const safe = async (label: string, p: Promise<OpenPosition[]>) => p.catch(() => { warnings.push(label + " positions could not be read"); return [] as OpenPosition[]; });
  const testnet = async () => { const s = openStore(env, "exchange_testnet"); return s ? ledgerPositions(env, (await s.ledger()).ledger, "exchange_testnet", monitorAlive) : []; };
  const lists = await Promise.all([safe("Testnet", testnet()), safe("Signal engine", algoPositions(env)), safe("Token engine", aotiPositions(env)), safe("Demo futures", simPositions(env))]);
  return { positions: lists.flat(), warnings };
}

/** Full or partial manual close of a signal-engine paper position at the current price. Stop and targets stay as they are. */
export async function closeAlgo(env: any, id: string, fraction: number) {
  const engine = await PaperEngine.create(new KVPaperStore(env.ETI_EXECUTION_LOG), DEFAULT_PAPER_CONFIG);
  const p = engine.state.positions.find((x) => x.clientOrderId === id);
  if (!p) return { ok: false, message: "That position is no longer open." };
  const mark = await price(env, p.symbol);
  if (mark === null) return { ok: false, message: "No current price, so the position was not closed." };
  await engine.closeManual(id, mark, fraction);
  return { ok: true };
}
