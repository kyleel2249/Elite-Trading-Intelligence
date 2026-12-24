/** Every registered bot and agent, always listed, with only the activity and results that are actually recorded. */
import { AGENT_ROSTER } from "../agents/types.ts";
import { autopilotTradingProfile } from "../agents/autopilot.ts";
import { KVPaperStore } from "../algo/paper.ts";
import { openStore } from "../portfolio/store.ts";
import { readRecords } from "./unknown.ts";
import type { Control } from "./control.ts";

export type AgentStatus = "Monitoring" | "Analysing" | "Executing" | "Managing position" | "Idle" | "Execution error";
export interface AgentCard {
  id: string; name: string; category: "Scalping" | "Day trading" | "Analysis and support"; strategy: string; focus: string[]; instruments: string[];
  direction: string; analysis: string; reasoning: string[]; status: AgentStatus; execution: string; lastActivity: number | null;
  positions: { symbol: string; side: string; size: number; entry: number; pnl: number | null; openedAt: number | null }[];
  history: { symbol: string; side: string; pnl: number | null; at: number; note: string }[];
  executed: number | null; realized: number | null; unrealized: number | null; winRate: number | null; trades: boolean;
}

const FOCUS = {
  Scalping: ["Short-duration opportunities", "Lower timeframes", "Quick breakout and retest", "Liquidity sweeps and short-term momentum", "Entry precision and execution quality"],
  "Day trading": ["Broader intraday market structure", "Higher-timeframe directional confirmation", "Institutional liquidity and structure", "London and New York opportunities", "Longer intraday positions"],
};
const sum = (xs: (number | null)[]) => xs.reduce<number>((s, x) => s + (x ?? 0), 0);
const direction = (stances: string[]) => { const up = stances.filter((s) => s === "bullish" || s === "BUY").length, down = stances.filter((s) => s === "bearish" || s === "SELL").length; return !stances.length ? "No reading yet" : up > down ? "Bullish" : down > up ? "Bearish" : "Neutral"; };
const reportsOf = (cycle: any): any[] => (cycle?.outcomes ?? []).flatMap((o: any) => ((o.councilDiagnostics ?? o.council?.councilDiagnostics)?.reports ?? []).map((r: any) => ({ ...r, symbol: o.symbol })));
const json = async (kv: any, key: string) => { try { return JSON.parse((await kv?.get(key)) || "null"); } catch { return null; } };

/** Realised figures from a list of closed trades. A null list means this source records none, which is not the same as zero. */
function results(closed: AgentCard["history"] | null) {
  if (!closed) return { realized: null, winRate: null };
  const known = closed.filter((t) => t.pnl !== null);
  return { realized: sum(known.map((t) => t.pnl)), winRate: known.length ? (known.filter((t) => t.pnl! > 0).length / known.length) * 100 : null };
}

export async function workforce(env: any, mode: "live" | "demo", control: Control | null, positions: any[], now = Date.now()): Promise<{ agents: AgentCard[]; warnings: string[] }> {
  const kv = env.ETI_EXECUTION_LOG, warnings: string[] = [], demo = mode === "demo";
  const guard = async <T>(label: string, p: Promise<T>, fallback: T) => p.catch(() => { warnings.push(label + " could not be read"); return fallback; });
  const [records, last, scalp, day, beat] = await Promise.all([guard("Execution log", readRecords(kv), []), json(kv, "agent-autopilot:last"), json(kv, "agent-autopilot:last:scalping"), json(kv, "agent-autopilot:last:day_trading"), json(kv, "agent-autopilot:heartbeat")]);
  const mine = records.map((r) => r.record).filter((r) => (r.mode === "live") !== demo);
  const ledger: any = demo ? await guard("Paper ledger", (async () => (await openStore(env, "internal_paper")?.ledger())?.ledger ?? null)(), null) : null;
  const alive = !!beat && now - Date.parse(beat.at) < 180_000;
  const bots: AgentCard[] = [];

  for (const style of ["scalping", "day_trading"] as const) {
    const label = style === "scalping" ? "Scalping" : "Day trading", profile = autopilotTradingProfile(style, env);
    const cycle = style === "scalping" ? scalp : day, orders = mine.filter((r) => r.executionSource?.actorId === "eti-multi-agent-autopilot" && r.executionSource?.strategyId === style);
    const ids = new Set(orders.map((r) => r.clientOrderId));
    const ours = (orderId: unknown) => ids.has(ledger?.orders?.[String(orderId)]?.clientOrderId);
    const closed = ledger ? ((ledger.closed ?? []) as any[]).filter((t) => ours(t.fills?.[0]?.orderId)).map((t) => ({ symbol: t.symbol, side: t.direction, pnl: t.net as number, at: t.exitAt as number, note: "Entry " + t.entryPrice + ", exit " + t.exitPrice })) : null;
    const held = positions.filter((p) => String(p.agent).includes("eti-multi-agent-autopilot") && p.strategy === style);
    const enabled = !!control?.enabled && control.mode === mode && control.styles.includes(style);
    const stuck = orders.find((r) => r.outcome === "unknown"), failed = (cycle?.outcomes ?? []).find((o: any) => o.status === "error");
    const at = cycle?.at ? Date.parse(cycle.at) : null, reports = reportsOf(cycle);
    const status: AgentStatus = stuck && now - Date.parse(stuck.at) < 15_000 ? "Executing" : stuck || failed ? "Execution error" : held.length ? "Managing position" : !enabled || !alive ? "Idle" : at && now - at < 30_000 ? "Analysing" : "Monitoring";
    bots.push({
      id: "autopilot-" + style, name: label + " bot", category: label, strategy: profile.strategies.join(", ") + " on " + profile.interval + " candles", focus: FOCUS[label], instruments: control?.symbols ?? [],
      direction: direction(reports.map((r) => r.stance)), analysis: !cycle ? "No cycle recorded yet." : cycle.skipped ? "Cycle skipped: " + cycle.skipped : (cycle.evaluated ?? 0) + " pair(s) evaluated, " + (cycle.submitted ?? 0) + " order(s) sent.",
      reasoning: (cycle?.outcomes ?? []).slice(0, 12).map((o: any) => o.symbol + ": " + String(o.status).replace(/_/g, " ") + (o.reason || o.error ? " (" + String(o.reason || o.error).replace(/_/g, " ") + ")" : "")),
      status, execution: stuck ? "Outcome unknown: reconcile under Pending orders" : failed ? String(failed.error ?? "Cycle error") : orders.length ? "Last order " + orders.map((r) => r.at).sort().pop()!.slice(0, 19).replace("T", " ") + " UTC" : "No orders sent",
      lastActivity: at, positions: held, history: closed ?? orders.map((r) => ({ symbol: r.symbol, side: r.side, pnl: null, at: Date.parse(r.at), note: String(r.outcome) })),
      executed: orders.filter((r) => ["executed", "filled", "accepted"].includes(r.outcome)).length, ...results(closed), unrealized: sum(held.map((p) => p.pnl)), trades: true,
    });
  }

  // The two engines below only run simulated books.
  const algo: any = demo && kv ? await guard("Signal engine", new KVPaperStore(kv).load(), null) : null;
  const tokens: any[] | null = demo && env.ETI_PORTFOLIO_DB?.prepare ? await guard("Token engine", env.ETI_PORTFOLIO_DB.prepare("SELECT symbol,status,realized_pnl_usd,opened_at,closed_at FROM eti_aoti_positions ORDER BY opened_at DESC LIMIT 200").all().then((r: any) => r.results ?? []), null as any) : null;
  const engine = (id: string, name: string, category: AgentCard["category"], strategy: string, book: string, closed: AgentCard["history"] | null, executed: number | null): AgentCard => {
    const held = positions.filter((p) => p.book === book), at = Math.max(0, ...(closed ?? []).map((t) => t.at), ...held.map((p) => p.openedAt ?? 0));
    return { id, name, category, strategy, focus: category === "Scalping" || category === "Day trading" ? FOCUS[category] : [], instruments: [...new Set(held.map((p) => p.symbol))],
      direction: direction(held.map((p) => (p.side === "long" ? "BUY" : "SELL"))), analysis: held.length ? held.length + " open position(s) under management." : "No open positions.", reasoning: held.map((p) => p.symbol + ": " + p.entryReason),
      status: held.length ? "Managing position" : "Idle", execution: demo ? "Simulated orders only" : "Does not trade live", lastActivity: at || null, positions: held, history: closed ?? [], executed, ...results(closed), unrealized: demo ? sum(held.map((p) => p.pnl)) : null, trades: true };
  };
  const algoClosed = algo ? (algo.closed as any[]).map((t) => ({ symbol: t.symbol, side: "closed (side not recorded)", pnl: (t.pnl ?? null) as number | null, at: Number(t.closedAt ?? 0), note: String(t.engine ?? "") })) : null;
  bots.push(engine("signal-engine", "Signal engine bot", "Day trading", "Swift and Gainz signals with staged take profits", "algo", algoClosed, algo ? (algo.orderIds?.length ?? 0) : null));
  const tokenClosed = tokens ? tokens.filter((t) => t.status === "closed").map((t) => ({ symbol: t.symbol, side: "long", pnl: Number(t.realized_pnl_usd), at: Number(t.closed_at), note: "Token paper trade" })) : null;
  bots.push(engine("token-engine", "Token opportunity bot", "Scalping", "AOTI gates, 25 minute maximum hold", "aoti", tokenClosed, tokens ? tokens.length : null));

  const latest = reportsOf(last);
  for (const a of AGENT_ROSTER) {
    const reports = latest.filter((r) => r.agent === a.id), at = reports.length ? Date.parse(last.at) : null;
    bots.push({
      id: a.id, name: a.name, category: "Analysis and support", strategy: a.mandate, focus: a.inputs, instruments: control?.symbols ?? [], direction: direction(reports.map((r) => r.stance)),
      analysis: reports.length ? reports[0].symbol + ": " + reports[0].summary : "No report in the last cycle.",
      reasoning: reports.slice(0, 12).map((r) => r.symbol + ": " + r.stance + ", confidence " + Math.round((r.confidence ?? 0) * 100) + "%. " + r.summary),
      status: reports.some((r) => r.status === "error") ? "Execution error" : !control?.enabled || control.mode !== mode || !alive ? "Idle" : at && now - at < 30_000 ? "Analysing" : "Monitoring",
      execution: "Advises only; does not place orders", lastActivity: at, positions: [], history: [], executed: null, realized: null, unrealized: null, winRate: null, trades: false,
    });
  }
  return { agents: bots, warnings };
}
