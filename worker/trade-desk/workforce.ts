/** Six portfolio-bound trading agents only; shared evidence modules are not trader cards. */
import { AGENT_ROSTER } from "../agents/types.ts";
import { tradingAssignmentByAgentId } from "../agents/portfolio-config.ts";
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
  Scalping: ["Short-duration opportunities", "One-minute execution profile", "Liquidity sweeps and momentum", "Fast rejection and reversal confirmation", "Short-only futures execution"],
  "Day trading": ["Intraday market structure", "Fifteen-minute execution profile", "Breakout and retest confirmation", "Higher-timeframe directional context", "Long-only position management"],
};
const sum = (xs: (number | null)[]) => xs.reduce<number>((s, x) => s + (x ?? 0), 0);
const json = async (kv: any, key: string) => { try { return JSON.parse((await kv?.get(key)) || "null"); } catch { return null; } };
const resultStats = (closed: AgentCard["history"] | null) => {
  if (!closed) return { realized: null, winRate: null };
  const known = closed.filter((t) => t.pnl !== null);
  return { realized: sum(known.map((t) => t.pnl)), winRate: known.length ? known.filter((t) => t.pnl! > 0).length / known.length * 100 : null };
};

export async function workforce(env: any, mode: "live" | "demo", control: Control | null, positions: any[], now = Date.now()): Promise<{ agents: AgentCard[]; warnings: string[] }> {
  const kv = env.ETI_EXECUTION_LOG, warnings: string[] = [], demo = mode === "demo";
  const guard = async <T>(label: string, p: Promise<T>, fallback: T) => p.catch(() => { warnings.push(label + " could not be read"); return fallback; });
  const [records, last, scalp, day, beat] = await Promise.all([
    guard("Execution log", readRecords(kv), []),
    json(kv, "agent-autopilot:last"), json(kv, "agent-autopilot:last:scalping"),
    json(kv, "agent-autopilot:last:day_trading"), json(kv, "agent-autopilot:heartbeat"),
  ]);
  const mine = records.map((r: any) => r.record).filter((r: any) => (r.mode === "live") !== demo);
  const ledger: any = demo ? await guard("Paper ledger", (async () => (await openStore(env, "internal_paper")?.ledger())?.ledger ?? null)(), null) : null;
  const alive = !!beat && Number.isFinite(Date.parse(beat.at)) && now - Date.parse(beat.at) < 180_000;
  const cards: AgentCard[] = [];

  for (const agent of AGENT_ROSTER) {
    const assignment = tradingAssignmentByAgentId(agent.id);
    if (!assignment) continue;
    const style = assignment.role === "scalper" ? "scalping" : "day_trading";
    const label = style === "scalping" ? "Scalping" : "Day trading";
    const cycle = style === "scalping" ? scalp : day;
    const outcome = (cycle?.outcomes ?? []).find((o: any) => o.agentId === agent.id);
    const orders = mine.filter((r: any) => r.executionSource?.actorId === agent.id);
    const ids = new Set(orders.map((r: any) => r.clientOrderId));
    const orderMatches = (orderId: unknown) => ids.has(ledger?.orders?.[String(orderId)]?.clientOrderId);
    const closed: AgentCard["history"] | null = ledger ? ((ledger.closed ?? []) as any[])
      .filter((t: any) => orderMatches(t.fills?.[0]?.orderId) && t.symbol === assignment.symbol)
      .map((t: any) => ({ symbol: t.symbol, side: t.direction, pnl: typeof t.net === "number" ? t.net : null, at: Number(t.exitAt ?? 0), note: "Entry " + t.entryPrice + ", exit " + t.exitPrice })) : null;
    const held = positions.filter((p: any) => p.agent === agent.id || p.agentId === agent.id || p.executionSource?.actorId === agent.id);
    const enabled = !!control?.enabled && control.mode === mode && control.styles.includes(style);
    const stuck = orders.find((r: any) => r.outcome === "unknown");
    const failed = outcome?.status === "error" || outcome?.status === "blocked";
    const at = cycle?.at ? Date.parse(cycle.at) : null;
    const recent = Number.isFinite(at) && at !== null && now - at < 30_000;
    const status: AgentStatus = stuck && now - Date.parse(stuck.at) < 15_000 ? "Executing" : stuck || failed ? "Execution error" : held.length ? "Managing position" : !enabled || !alive ? "Idle" : recent ? "Analysing" : "Monitoring";
    const reports = outcome?.councilDiagnostics?.reports ?? outcome?.council?.councilDiagnostics?.reports ?? [];
    const reasoning = [
      outcome?.reason ? "Gate: " + String(outcome.reason).replace(/_/g, " ") : null,
      outcome?.error ? "Error: " + String(outcome.error) : null,
      ...(reports.slice(0, 5).map((r: any) => r.agent + ": " + r.stance + " (" + Math.round((r.confidence ?? 0) * 100) + "%)"))
    ].filter((x): x is string => !!x);
    const history = closed ?? orders.map((r: any) => ({ symbol: r.symbol, side: r.side, pnl: null, at: Date.parse(r.at), note: String(r.outcome) }));
    cards.push({
      id: agent.id, name: agent.name, category: label, strategy: assignment.strategy + " · " + assignment.interval,
      focus: FOCUS[label], instruments: [assignment.symbol], direction: assignment.side,
      analysis: !cycle ? "No cycle recorded yet." : cycle.skipped ? "Cycle skipped: " + cycle.skipped : outcome ? assignment.symbol + ": " + String(outcome.status).replace(/_/g, " ") : "Awaiting this agent's result.",
      reasoning, status,
      execution: stuck ? "Outcome unknown: reconcile before retrying" : outcome?.error ? String(outcome.error) : orders.length ? "Last order " + orders.map((r: any) => r.at).sort().pop()!.slice(0, 19).replace("T", " ") + " UTC" : style === "scalping" && demo ? "Live futures required; paper short entries disabled" : "No orders sent",
      lastActivity: Number.isFinite(at) ? at : null, positions: held, history,
      executed: orders.filter((r: any) => ["executed", "filled", "accepted", "live_order_filled", "live_order_accepted"].includes(r.outcome)).length,
      ...resultStats(closed), unrealized: sum(held.map((p: any) => typeof p.pnl === "number" ? p.pnl : null)), trades: true,
    });
  }
  return { agents: cards, warnings };
}
