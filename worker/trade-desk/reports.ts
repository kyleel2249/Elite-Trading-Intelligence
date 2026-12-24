/** Downloadable PDF trade reports, built only from recorded history, order records and decision evidence. */
import type { Trade } from "./history.ts";
import type { Report } from "./intelligence.ts";

export const REPORT_TYPES: Record<string, string> = {
  daily: "Daily trading summary", trade: "Individual trade report", agent: "Agent performance", scalping: "Scalping performance", day_trading: "Day-trading performance",
  london: "London session", new_york: "New York session", strategy: "Strategy performance", rejected: "Rejected trade analysis", reconciliation: "Execution and exchange reconciliation",
};
export const SESSIONS = { london: { zone: "Europe/London", from: 8 * 60, to: 16 * 60 + 30, text: "08:00-16:30 London time" }, new_york: { zone: "America/New_York", from: 8 * 60, to: 17 * 60, text: "08:00-17:00 New York time" } };
export function inSession(at: number, name: keyof typeof SESSIONS): boolean {
  const s = SESSIONS[name], [h, m] = new Intl.DateTimeFormat("en-GB", { timeZone: s.zone, hour: "2-digit", minute: "2-digit", hourCycle: "h23" }).format(at).split(":").map(Number);
  const t = h * 60 + m;
  return t >= s.from && t < s.to;
}
const when = (t: unknown) => (t && Number.isFinite(new Date(t as any).getTime()) ? new Date(t as any).toISOString().replace("T", " ").slice(0, 19) + " UTC" : "not recorded");
const val = (v: unknown) => (v === null || v === undefined || v === "" ? "not recorded" : String(v));
const cash = (v: number | null) => (v === null ? "not recorded" : v.toFixed(4));
export const isStyle = (t: Trade, style: string) => t.strategy === style || t.agent === (style === "scalping" ? "Scalping bot" : "Day trading bot");

export function totals(trades: Trade[]): string {
  const known = trades.filter((t) => t.net !== null), wins = known.filter((t) => t.net! > 0), losses = known.filter((t) => t.net! < 0);
  const sum = (a: Trade[]) => a.reduce((s, t) => s + t.net!, 0), lost = Math.abs(sum(losses));
  return `Trades ${trades.length} | net ${known.length ? sum(known).toFixed(4) : "not recorded"} | wins ${wins.length} | losses ${losses.length} | win rate ${known.length ? Math.round((wins.length / known.length) * 100) + "%" : "n/a"} | profit factor ${lost ? (sum(wins) / lost).toFixed(2) : "n/a"}${trades.length > known.length ? ` | ${trades.length - known.length} without recorded P&L` : ""}`;
}

/** Decision evidence has no shared id with a closed trade, so it is matched on pair, side and opening time. */
export function evidenceFor(t: Trade, decisions: Report[]): string[] {
  const d = t.openedAt ? decisions.find((r) => r.symbol === t.symbol && (!t.side || r.action === t.side.toUpperCase()) && Date.parse(r.at) <= t.openedAt! + 120_000 && Date.parse(r.at) >= t.openedAt! - 900_000) : undefined;
  if (!d) return ["  Decision evidence: none stored for this trade"];
  return [`  Decision evidence (matched by pair, side and time), ${when(d.at)}, order ${val(d.record.execution.clientOrderId)}`,
    ...d.sections.flatMap((s) => s.checks.filter((c) => c.state === "pass" || c.state === "fail" || c.state === "info").map((c) => `    ${s.title} / ${c.label}: ${c.state} - ${c.detail}`)),
    ...d.record.agents.filter((a) => a.stance === "bullish" || a.stance === "bearish").map((a) => `    ${a.agent} (${a.stance}): ${a.summary}`)];
}
function detail(t: Trade, decisions: Report[]): string[] {
  return ["", `${t.symbol} ${t.side?.toUpperCase() ?? "side not recorded"} | ref ${t.ref} | ${t.venue}`,
    `  Opened ${when(t.openedAt)} at ${val(t.entry)} | closed ${when(t.closedAt)} at ${val(t.exit)} | size ${val(t.qty)}`,
    `  Gross ${cash(t.gross)} | fees ${cash(t.fees)} | funding ${cash(t.funding)} | net P&L ${cash(t.net)}`,
    `  Agent ${t.agent} | strategy ${t.strategy} | exit reason ${t.reason}`, ...evidenceFor(t, decisions)];
}
function grouped(trades: Trade[], key: "agent" | "strategy"): string[] {
  return [...new Set(trades.map((t) => t[key]))].sort().map((k) => `${k}: ${totals(trades.filter((t) => t[key] === k))}`);
}

export interface Input { type: string; from: number; to: number; ref?: string; trades: Trade[]; decisions: Report[]; rejected: Report[]; records: any[]; warnings: string[] }
export function reportBody(i: Input): string {
  const within = (at: unknown) => { const t = new Date(at as any).getTime(); return t >= i.from && t < i.to; };
  let trades = i.trades.filter((t) => within(t.closedAt));
  if (i.type === "trade") trades = i.trades.filter((t) => t.ref === i.ref);
  if (i.type === "scalping" || i.type === "day_trading") trades = trades.filter((t) => isStyle(t, i.type));
  if (i.type === "london" || i.type === "new_york") trades = trades.filter((t) => inSession(t.openedAt ?? t.closedAt, i.type as keyof typeof SESSIONS));
  const out = [i.type === "trade" ? "Trade reference: " + i.ref : `Period: ${when(i.from)} to ${when(i.to)}`];
  if (i.type === "london" || i.type === "new_york") out.push(`Session: ${SESSIONS[i.type].text}, by opening time (closing time if opening is not recorded). The two sessions overlap.`);
  if (i.warnings.length) out.push("INCOMPLETE DATA: " + i.warnings.join("; "));
  if (i.type === "rejected") {
    const rows = i.rejected.filter((r) => r.verdict !== "traded" && within(r.at)), count = new Map<string, number>();
    rows.forEach((r) => r.rejections.forEach((w) => count.set(w, (count.get(w) ?? 0) + 1)));
    out.push("", `Rejected or blocked decisions: ${rows.length}. No order was filled, so there is no profit or loss.`, ...[...count].sort((a, b) => b[1] - a[1]).map(([w, n]) => `${w}: ${n}`));
    for (const r of rows.slice(0, 300)) out.push("", `${when(r.at)} | ${r.symbol} ${r.timeframe} | ref ${r.id}`, `  ${r.verdict.replace(/_/g, " ")}: ${r.summary}`,
      ...r.record.agents.filter((a) => a.stance === "bullish" || a.stance === "bearish").slice(0, 4).map((a) => `  ${a.agent} (${a.stance}): ${a.summary}`), ...r.record.alternatives.slice(0, 3).map((a) => "  " + a));
    if (rows.length > 300) out.push("", `Only the newest 300 of ${rows.length} are listed; the counts cover all of them.`);
  } else if (i.type === "reconciliation") {
    const rows = i.records.filter((r) => within(r.executedAt ?? r.at)), open = rows.filter((r) => r.outcome === "unknown");
    out.push("", `Order records: ${rows.length} | unresolved: ${open.length} | reconciled: ${rows.filter((r) => r.reconciledAt).length}. Profit and loss is per closed trade, listed below.`);
    for (const r of rows) out.push("", `${when(r.executedAt ?? r.at)} | ${val(r.symbol)} ${val(r.side)} ${val(r.quantity)} on ${val(r.broker)}`,
      `  Client ref ${val(r.clientOrderId)} | exchange ref ${val(r.brokerOrderId)} | outcome ${val(r.outcome)}`,
      `  Agent ${val(r.executionSource?.sourceName)} | trigger ${val(r.executionSource?.triggerReason)}`,
      ...(r.reconciledAt ? [`  Reconciled ${when(r.reconciledAt)}: ${val(r.resolution)}`] : []), ...(r.reasons?.length ? ["  " + r.reasons.join("; ")] : []));
    out.push("", "Closed trades in the period: " + totals(trades), ...trades.map((t) => `${when(t.closedAt)} | ${t.ref} | ${t.symbol} | ${t.agent} | net ${cash(t.net)}`));
  } else {
    out.push("", totals(trades));
    if (i.type !== "trade") out.push("", "By agent", ...grouped(trades, "agent"), "", "By strategy", ...grouped(trades, "strategy"));
    if (!trades.length) out.push("", "No closed trades were recorded for this selection.");
    for (const t of trades.slice(0, 300)) out.push(...detail(t, i.decisions));
    if (trades.length > 300) out.push("", `Only the newest 300 of ${trades.length} trades are detailed; the totals cover all of them.`);
  }
  return out.join("\n");
}
