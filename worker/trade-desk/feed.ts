/** One chronological timeline, built only from what the system recorded: agent cycles, order records and the paper ledger. */
import { openStore } from "../portfolio/store.ts";
import { readRecords } from "./unknown.ts";

export const KINDS = ["Market analysis", "Trading signal", "Strategy confirmation", "Agent decision", "Order submission", "Exchange acknowledgement", "Position opening", "Position modification", "TPSL update", "Partial closure", "Full closure", "Execution failure", "Reconciliation"] as const;
export interface FeedEvent { id: string; at: number; kind: (typeof KINDS)[number]; title: string; detail: string; agent: string; symbol: string | null; ref: string | null }
const words = (v: unknown) => String(v ?? "").replace(/_/g, " ");
const BOT: Record<string, string> = { scalping: "Scalping bot", day_trading: "Day trading bot" };

export function cycleEvents(c: any): FeedEvent[] {
  const at = Date.parse(c?.at), out: FeedEvent[] = [];
  if (!at || c.skipped || !c.outcomes?.length) return out;
  const bot = BOT[c.tradingStyle] ?? "Strategy engine";
  const add = (kind: FeedEvent["kind"], title: string, detail: string, agent: string, symbol: string | null, n: number) => out.push({ id: `cycle:${c.at}:${c.tradingStyle}:${kind}:${symbol}:${n}`, at, kind, title, detail, agent, symbol, ref: null });
  add("Market analysis", "Market scan completed", c.outcomes.map((o: any) => o.symbol).join(", ") + " evaluated.", bot, null, 0);
  c.outcomes.forEach((o: any) => {
    const reports = (o.councilDiagnostics ?? o.council?.councilDiagnostics)?.reports ?? [];
    reports.filter((r: any) => /sweep/i.test(r.summary ?? "")).slice(0, 2).forEach((r: any, i: number) => add("Market analysis", "Liquidity event identified", r.summary, r.agent, o.symbol, i + 1));
    (o.strategies ?? []).forEach((s: any, i: number) => { if (s.tradeable) add("Trading signal", "Trading signal", `${words(s.strategy)}: ${words(s.decision)}, confidence ${Math.round((s.confidence ?? 0) * 100)}%.`, "Strategy engine", o.symbol, i); });
    const aligned = o.alignedStrategies ?? [];
    if (aligned.length) add("Strategy confirmation", "Trade setup confirmed", aligned.map((s: any) => words(s.strategy ?? s)).join(", ") + " conditions satisfied.", "Strategy engine", o.symbol, 0);
    add("Agent decision", "Agent decision", words(o.status) + (o.reason || o.error ? ": " + words(o.reason || o.error) : "") + ".", bot, o.symbol, 0);
    if (o.status === "error") add("Execution failure", "Cycle error", words(o.error), bot, o.symbol, 0);
  });
  return out;
}

export function recordEvents(r: any): FeedEvent[] {
  const at = Date.parse(r.executedAt ?? r.at), out: FeedEvent[] = [];
  if (!at) return out;
  const s = r.executionSource ?? {}, agent = BOT[s.strategyId] ?? s.sourceName ?? "Execution engine", ref = r.clientOrderId;
  const add = (kind: FeedEvent["kind"], title: string, detail: string, who: string, time = at) => out.push({ id: kind + ":" + ref, at: time, kind, title, detail, agent: who, symbol: r.symbol ?? null, ref });
  const cancel = r.action === "cancel";
  const order = cancel ? `cancel order ${r.brokerOrderId ?? ""} on ${r.broker}` : `${words(r.side)} ${r.quantity ?? ""} ${words(r.type ?? "market")} on ${r.broker}`;
  // A refusal made before any broker was contacted was never submitted.
  if (r.outcome === "rejected") { add("Execution failure", "Order refused", (r.reasons?.[0] ?? words(r.error)) + " Nothing was sent.", agent); return out; }
  add("Order submission", cancel ? "Cancel requested" : "Order submitted", order + (r.simulated ? " (simulated)." : "."), agent);
  if (["executed", "filled", "accepted", "resting"].includes(r.outcome) && !r.simulated) add("Exchange acknowledgement", "Exchange acknowledged", "Order id " + (r.brokerOrderId ?? "not returned") + ".", "Execution engine");
  if (r.outcome === "broker_rejected" && !r.reconciledAt) add("Execution failure", "Order rejected", words(r.reasons?.[0] ?? r.error ?? "The broker rejected the order") + ".", "Execution engine");
  if (r.outcome === "cancel_rejected") add("Execution failure", "Cancel rejected", words(r.reasons?.[0] ?? "The broker did not cancel the order") + ".", "Execution engine");
  if (r.outcome === "unconfirmed" || (r.outcome === "sending" && Date.now() - at > 60_000)) add("Execution failure", "Not confirmed", "No definite answer to: " + order + ". Check the exchange before retrying.", "Execution engine");
  if (r.outcome === "unknown") add("Execution failure", "Execution unknown", "No definite answer. Reconcile under Pending orders.", "Execution engine");
  if (r.reconciledAt) add("Reconciliation", "Order reconciled", r.resolution + ".", "Exchange reconciliation", Date.parse(r.reconciledAt));
  if (r.mode === "live" && r.reduceOnly && ["executed", "accepted"].includes(r.outcome)) add(r.fullClose ? "Full closure" : "Partial closure", r.fullClose ? "Close order accepted" : "Reduce order accepted", order + ".", "Execution engine");
  return out;
}

export function ledgerEvents(ledger: any): FeedEvent[] {
  const out: FeedEvent[] = [], seen = new Set<string>(), closed = (ledger?.closed ?? []) as any[];
  const full = new Map(closed.map((c) => [c.fills?.[c.fills.length - 1]?.fillId, c]));
  for (const f of [...(ledger?.fills ?? [])].sort((a: any, b: any) => a.at - b.at)) {
    const o = ledger.orders?.[f.orderId], end = full.get(f.fillId), id = f.positionId ?? f.symbol;
    const [kind, title] = f.side === "sell" ? (end ? ["Full closure", "Position closed"] : ["Partial closure", "Position partly closed"]) : seen.has(id) ? ["Position modification", "Position increased"] : ["Position opening", "Position confirmed"];
    seen.add(id);
    out.push({ id: "fill:" + f.fillId, at: f.at, kind: kind as FeedEvent["kind"], title, detail: `${f.side} ${f.qty} at ${f.price}` + (o?.reason ? ", " + words(o.reason) : "") + (end ? `. Net result ${Number(end.net).toFixed(2)}.` : "."), agent: "Paper engine", symbol: f.symbol, ref: o?.clientOrderId ?? f.orderId });
  }
  for (const p of Object.values(ledger?.positions ?? {}) as any[]) {
    const lv = p.levels;
    if (p.levelsAt && (lv?.stop != null || lv?.tp?.some((t: unknown) => t != null))) out.push({ id: "tpsl:" + p.id, at: p.levelsAt, kind: "TPSL update", title: "TPSL set", detail: `Stop ${lv.stop ?? "none"}, targets ${lv.tp.filter((t: unknown) => t != null).join(", ") || "none"}.`, agent: "Paper engine", symbol: p.symbol, ref: null });
  }
  return out;
}

export async function activityFeed(env: any, mode: "live" | "demo", positions: any[], closed: any[] = []) {
  const kv = env.ETI_EXECUTION_LOG, demo = mode === "demo", warnings: string[] = [], events: FeedEvent[] = [];
  const read = async (label: string, job: () => Promise<void>) => job().catch(() => { warnings.push(label + " could not be read"); });
  await Promise.all([
    read("Agent cycles", async () => {
      if (!kv?.list) return;
      let names: string[] = [], cursor: string | undefined;
      for (let i = 0; i < 6; i++) {
        const page = await kv.list({ prefix: "feed:cycle:", limit: 1000, ...(cursor ? { cursor } : {}) });
        names = names.concat(page.keys.map((k: any) => k.name)).sort().slice(-40);
        if (page.list_complete !== false || !page.cursor) break;
        cursor = page.cursor;
      }
      for (const raw of await Promise.all(names.map((k) => kv.get(k)))) { const c = JSON.parse(raw || "null"); if (c && (c.mode !== "bitget_live") === demo) events.push(...cycleEvents(c)); }
    }),
    read("Order records", async () => { for (const { record: r } of await readRecords(kv)) if ((r.mode === "live") !== demo) events.push(...recordEvents(r)); }),
    read("Paper ledger", async () => { if (demo) events.push(...ledgerEvents((await openStore(env, "internal_paper")?.ledger())?.ledger)); }),
  ]);
  if (!demo) for (const p of positions) if (p.openedAt) events.push({ id: "live:" + p.key, at: p.openedAt, kind: "Position opening", title: "Position confirmed", detail: `The exchange reports an open ${p.side} of ${p.size} at ${p.entry}.`, agent: "Exchange reconciliation", symbol: p.symbol, ref: null });
  // Live closures come from the exchange's own position history, so closes made by TPSL or on the exchange appear too.
  if (!demo) for (const c of closed) if (c.at) events.push({ id: "closed:" + c.symbol + ":" + c.at, at: c.at, kind: "Full closure", title: "Position closed", detail: `The exchange reports a closed ${c.side ?? ""} position, net result ${Number(c.pnl).toFixed(2)}.`, agent: "Exchange reconciliation", symbol: c.symbol, ref: null });
  // Same order can appear in more than one record family.
  const unique = [...new Map(events.map((e) => [e.id, e])).values()];
  return { events: unique.sort((a, b) => b.at - a.at).slice(0, 150), warnings };
}
