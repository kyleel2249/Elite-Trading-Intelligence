/** Trade intelligence: auditable reports built only from evidence recorded at decision time. Nothing is recomputed later. */
export type State = "pass" | "fail" | "info" | "missing" | "skipped";
export interface Check { label: string; state: State; detail: string }
export type Verdict = "traded" | "no_opportunity" | "blocked" | "engine_fault";
export interface Report {
  id: string; at: string; mode: "demo" | "live"; symbol: string; timeframe: string; style: string; verdict: Verdict; action: string; summary: string;
  rejections: string[]; sections: { title: string; checks: Check[] }[];
  record: { agents: any[]; strategies: any[]; alternatives: string[]; execution: any };
}
const words = (v: unknown) => String(v ?? "").replace(/_/g, " ");
const check = (label: string, state: State, detail: string): Check => ({ label, state, detail });
const TTL_CYCLE = 60 * 60 * 24 * 14, TTL_TRADE = 60 * 60 * 24 * 90;

export function buildReport(o: any, cycle: any, seen: { analysis?: any; liquidity?: any; execution?: any } = {}): Report {
  const a = seen.analysis, lf = seen.liquidity, x = seen.execution, best = lf?.precision?.best;
  const agents: any[] = Array.isArray(a?.reports) ? a.reports : [];
  const ev = (label: string) => { for (const r of agents) { const e = r.evidence?.find((q: any) => q.label === label); if (e && e.value != null) return e; } return null; };
  const side: string = o.action === "SELL" || o.action === "BUY" ? o.action : a?.decision?.action ?? "NO_TRADE";
  const fromEv = (label: string, key: string, unit = "") => { const e = ev(key); return e ? check(label, "info", `${words(e.value)}${unit}${e.note ? ". " + e.note : ""}`) : check(label, "missing", "Not recorded"); };
  const gate = (label: string, ok: boolean | null, detail: string) => ok === null ? check(label, lf ? "missing" : "skipped", lf ? "Not recorded" : "Not evaluated: an earlier gate stopped this setup") : check(label, ok ? "pass" : "fail", detail);
  const has = (re: RegExp) => !!best?.passed?.some((p: string) => re.test(p));
  const sweep = best?.liquiditySweep ?? lf?.latestSweep;

  const structure: Check[] = [
    best ? gate("Higher-timeframe bias", has(/Higher-timeframe structure agrees/), has(/Higher-timeframe structure agrees/) ? "Higher-timeframe structure agrees" : "Agreement not confirmed") : fromEv("Higher-timeframe bias", "market_structure"),
    gate("Break of structure", best ? !!best.bos : null, best?.bos ? `${best.bos.type} at ${best.bos.level}` : "No qualifying break of structure"),
    gate("Liquidity sweep", lf ? !!sweep : null, sweep ? `Sweep and reclaim at ${sweep.level}` : "No recent sweep"),
    gate("Fair value gap", lf ? !!best : null, best ? `${best.direction} zone ${best.zone.lower} to ${best.zone.upper} (${words(best.state)})` : "No qualified gap"),
    gate("Breakout and retest", lf ? best?.state === "confirmed" : null, best?.reaction?.reason ?? (best?.state === "confirmed" ? "First retest confirmed" : "No confirmed retest")),
  ];
  const flow: Check[] = [
    fromEv("Aggressor delta (recent public trades, not session CVD)", "aggressor_delta_pct", "%"),
    fromEv("Volume against recent average", "relative_volume_last_closed", "x"),
    fromEv("Spread", "spread_bps", " bps"),
    fromEv("Bid depth within 1%", "bid_depth_usd_1pct", " USD"),
    fromEv("Ask depth within 1%", "ask_depth_usd_1pct", " USD"),
    lf?.manipulation ? check("Stop-run risk", "info", `${lf.manipulation.level} (${lf.manipulation.score}/100)`) : fromEv("Stop-run risk", "liquidity_manipulation_risk"),
  ];
  const risk = a?.risk, ticket = x?.ticket, sent = !!x?.ok;
  const failed: any[] = (risk?.checks ?? []).filter((c: any) => !c.passed);
  const notSent = check("", "skipped", "No order was prepared");
  const execution: Check[] = [
    lf ? check("Entry confirmation", lf.autopilotEligible ? "pass" : "fail", lf.autopilotEligible ? "Liquidity and FVG gate passed" : (lf.blocks ?? []).join("; ") || "Gate not passed") : { ...notSent, label: "Entry confirmation", detail: "Not evaluated" },
    risk ? check("Risk manager", risk.approved ? "pass" : "fail", risk.approved ? "Approved" : (failed.map((c) => c.detail).join("; ") || words(risk.decision))) : check("Risk manager", "skipped", "No trade was proposed"),
    x ? check("Exchange instrument validation", sent ? "pass" : "fail", sent ? (x.adjustments ?? []).join(" ") || "Order accepted" : (x.reasons ?? []).join("; ") || words(x.error) || "Order rejected") : { ...notSent, label: "Exchange instrument validation" },
    ticket ? check("Position and quantity", sent ? "pass" : "info", `${ticket.side} ${ticket.quantity} at limit ${ticket.limitPrice}`) : { ...notSent, label: "Position and quantity" },
    (() => { const p = a?.decision?.proposal; return p?.stop && p?.targets?.length ? check("TPSL readiness", "pass", `Stop ${p.stop}, targets ${p.targets.join(", ")}`) : check("TPSL readiness", p ? "fail" : "skipped", p ? "Stop or targets missing" : "No trade plan was built"); })(),
  ];

  const traded = /submitted|filled|accepted/.test(o.status ?? "");
  const unavailable = o.status === "error" || o.reason === "agent_analysis_unavailable";
  const why: string[] = [];
  if (!traded) {
    if (unavailable || a?.decision?.vetoedBy === "insufficient_data" || agents.filter((r) => r.status === "insufficient_data").length >= 4) why.push("Insufficient market data");
    if (lf && best?.state !== "confirmed") why.push(best ? "Retest incomplete" : "Breakout not confirmed");
    const stances = new Set(agents.map((r) => r.stance));
    if (o.reason === "agent_council_or_risk_gate_not_met" && stances.has("bullish") && stances.has("bearish")) why.push("Conflicting directional evidence");
    if (failed.some((c) => /spread|liquid|depth/i.test(c.id + c.detail)) || lf?.manipulation?.level === "high") why.push("Liquidity conditions unsuitable");
    if (o.status === "blocked" || (x && !sent)) why.push("Execution unavailable");
    if (!why.length) why.push(words(o.reason || o.error || "Conditions not met"));
  }
  const verdict: Verdict = traded ? "traded" : unavailable ? "engine_fault" : o.status === "blocked" || o.status === "skipped" || (x && !sent) ? "blocked" : "no_opportunity";
  const strategies: any[] = o.strategies ?? [];
  const alternatives = [
    ...agents.filter((r) => (side === "BUY" && r.stance === "bearish") || (side === "SELL" && r.stance === "bullish")).map((r) => `${words(r.agent)} argued ${r.stance}: ${r.summary}`),
    ...strategies.filter((s) => !(s.tradeable && s.decision === side)).map((s) => `${words(s.strategy)} strategy not aligned: ${words(s.decision)}${s.hardFailures?.length ? " (" + s.hardFailures.map(words).join(", ") + ")" : ""}`),
    ...(a?.deliberation?.direction === "none" && a.deliberation.reason ? [String(a.deliberation.reason)] : []),
  ];
  return {
    id: `${cycle.at}:${cycle.tradingStyle}:${o.symbol}`, at: cycle.at, mode: cycle.mode === "bitget_live" ? "live" : "demo", symbol: o.symbol, timeframe: cycle.interval, style: cycle.tradingStyle, verdict, action: side,
    summary: traded ? `${side} order sent` : why.join(". "), rejections: why,
    sections: [{ title: "Market structure", checks: structure }, { title: "Order flow", checks: flow }, { title: "Execution assessment", checks: execution }],
    record: {
      agents: agents.map((r) => ({ agent: r.agent, stance: r.stance, status: r.status, confidence: r.confidence, summary: r.summary, missingInputs: r.missingInputs ?? [], evidence: (r.evidence ?? []).slice(0, 12) })),
      strategies, alternatives,
      execution: { status: o.status, reason: o.reason ?? null, error: o.error ?? null, confidence: o.confidence ?? o.council?.confidence ?? null, agreement: o.agreement ?? o.council?.agreement ?? null, clientOrderId: ticket?.clientOrderId ?? null, brokerOrderId: x?.broker?.brokerOrderId ?? null },
    },
  };
}

// Inverted timestamps: KV lists keys ascending, so the newest report comes first.
const inv = (at: string) => String(9_999_999_999_999 - Date.parse(at)).padStart(13, "0");

export async function saveReports(kv: any, cycle: any, evidence: Map<string, any>): Promise<void> {
  const reports = (cycle.outcomes ?? []).filter((o: any) => o.reason !== "already_processed_this_slot").map((o: any) => buildReport(o, cycle, evidence.get(o.symbol)));
  if (!reports.length) return;
  const mode = reports[0].mode, stem = `${inv(cycle.at)}:${cycle.tradingStyle}`;
  await kv.put(`intel:${mode}:cycle:${stem}`, JSON.stringify(reports), { expirationTtl: TTL_CYCLE });
  for (const r of reports) if (evidence.get(r.symbol)?.execution) await kv.put(`intel:${mode}:trade:${stem}:${r.symbol}`, JSON.stringify([r]), { expirationTtl: TTL_TRADE });
}

export async function listReports(kv: any, mode: "demo" | "live", q: { symbol?: string; verdict?: string; cursor?: string } = {}) {
  const trades = q.verdict === "traded";
  const page = await kv.list({ prefix: `intel:${mode}:${trades ? "trade" : "cycle"}:`, limit: 40, ...(q.cursor ? { cursor: q.cursor } : {}) });
  const rows: Report[] = (await Promise.all(page.keys.map((k: any) => kv.get(k.name)))).flatMap((raw: any) => JSON.parse(raw || "[]"));
  const reports = rows.filter((r) => (!q.symbol || r.symbol === q.symbol) && (!q.verdict || r.verdict === q.verdict));
  return { reports, cursor: page.list_complete === false ? page.cursor : null };
}

/** Says whether silence means "no opportunity" or "the engine is not running". */
export async function engineHealth(kv: any, now = Date.now(), manual = false) {
  const read = async (k: string) => JSON.parse((await kv.get(k)) || "null");
  const [beat, ok, last] = await Promise.all([read("agent-autopilot:heartbeat"), read("agent-autopilot:last-success"), read("agent-autopilot:last")]);
  const age = beat?.at ? now - Date.parse(beat.at) : Infinity;
  const state = manual ? "manual" : !beat ? "never_run" : !beat.enabled ? "stopped" : age > 20 * 60_000 ? "stalled" : beat.status === "failed" ? "failing" : last?.skipped ? "paused" : "running";
  return { state, lastRun: beat?.at ?? null, lastSuccessfulScan: ok?.at ?? null, note: beat?.error ?? last?.skipped ?? null };
}
