/** Runs shared deterministic evidence-analysis modules for the assigned portfolio trader and records their structured exchanges. These modules have no independent trading identity or order-submission authority. */
import { AGENT_IDS, MessageBus, errorReport, validateReport } from "./types.ts";
import type { AccountState, AgentId, AgentMessage, AgentReport, Integrity, MarketInput, SuppliedData } from "./types.ts";
import { cryptoIntelligence, buildProposal, eliteTraderResearcher, eventHazard, macroIntelligence, newsIntelligence, quantitativeAnalyst, technicalAnalyst } from "./analysts.ts";
import { fundamentalAnalyst } from "./fundamental.ts";
import { auditorReport, executionReport, prepareTicket, riskManager, riskReport, securityAnalyst } from "./controls.ts";
import type { AuditSummary, DecisionRecord, ExecutionRequest, ExecutionReview, RiskDecision, SecurityReport } from "./controls.ts";
import { commanderReport, deliberate, finalize } from "./commander.ts";
import type { Deliberation, FinalDecision } from "./commander.ts";
import { atrSeries, lastFinite } from "./math.ts";
import { evaluateV3Alpha } from "../algo/v3-alpha.ts";
import type { Strategy, Timeframe } from "../algo/timeframes.ts";

export interface AnalyzeInput {
  market: MarketInput; supplied?: SuppliedData; account?: AccountState; integrity: Integrity; audit?: AuditSummary | null; strategy?: Strategy;
  execution?: ExecutionRequest; maxOrderQuantity?: number; now?: number; id?: string;
}
export interface AnalysisResult {
  schema: "eti.analysis/1"; id: string; symbol: string; interval: string; generatedAt: string;
  decision: FinalDecision; deliberation: Deliberation; reports: AgentReport[]; risk: RiskDecision | null; security: SecurityReport; execution: ExecutionReview;
  messages: AgentMessage[]; dataQuality: Record<string, unknown>; disclosures: string[];
}

export function analyze(input: AnalyzeInput): AnalysisResult {
  const now = input.now ?? Date.now(), id = input.id ?? crypto.randomUUID(), bus = new MessageBus();
  const ctx = { market: input.market, supplied: input.supplied ?? {}, now, integrity: input.integrity };
  const safe = (agent: AgentId, fn: () => AgentReport): AgentReport => {
    let r: AgentReport;
    try { r = fn(); } catch (e) { return errorReport(agent, e instanceof Error ? e.message : "unknown", now); }
    const errs = validateReport(r);
    return errs.length ? errorReport(agent, "invalid report: " + errs.join(","), now) : r;
  };
  const reports = new Map<AgentId, AgentReport>();
  const run = (agent: AgentId, fn: () => AgentReport) => { const r = safe(agent, fn); reports.set(agent, r); bus.send(agent, "commander", "report", r, now); return r; };
  run("quant", () => quantitativeAnalyst(ctx)); run("technical", () => { const report = technicalAnalyst(ctx); const strategyByInterval: Record<string, Strategy> = { "5m": "scalp", "15m": "intraday", "4h": "swing", "1d": "position" }; const strategy = input.strategy ?? strategyByInterval[input.market.interval]; if (!strategy || input.market.candles.length < 100) return report; const v3 = evaluateV3Alpha({ symbol: input.market.symbol, strategy, candles: { [input.market.interval as Timeframe]: input.market.candles }, now }); return { ...report, evidence: [...report.evidence, { label: "eti_v3_alpha_strategy", value: strategy }, { label: "eti_v3_alpha_direction", value: v3.direction, note: `${v3.action}; score ${v3.score}/${v3.threshold}; regime ${v3.regime}` }, { label: "eti_v3_alpha_status", value: v3.status }], warnings: [...report.warnings, "V3 Alpha is supporting technical context, not a separate consensus voter; this council snapshot contains one timeframe only."] }; }); run("fundamental", () => fundamentalAnalyst(ctx));
  run("macro", () => macroIntelligence(ctx)); run("crypto", () => cryptoIntelligence(ctx)); run("news", () => newsIntelligence(ctx)); run("researcher", () => eliteTraderResearcher(ctx));
  let security: SecurityReport;
  try { security = securityAnalyst(ctx); } catch (e) { security = { ...errorReport("security", e instanceof Error ? e.message : "unknown", now), severity: "high", flags: [{ id: "security_agent_failed", severity: "high", detail: "Security analysis failed; failing closed." }] }; }
  reports.set("security", security); bus.send("security", "all", "security_alert", { severity: security.severity, flags: security.flags }, now);
  const audit = input.audit ?? null, aud = auditorReport(audit, now); reports.set("auditor", aud); bus.send("auditor", "commander", "report", aud, now);

  const delib = deliberate([...reports.values()], audit);
  for (const d of delib.disputes) bus.send("commander", "all", "dispute", d, now);
  let proposal = null as ReturnType<typeof buildProposal>, risk: RiskDecision | null = null;
  if (delib.direction !== "none") {
    const technical = reports.get("technical");
    const evidence = technical?.evidence ?? [];
    const evidenceValue = (label: string) => evidence.find((e) => e.label === label)?.value;
    const eligible = evidenceValue("liquidity_fvg_autopilot_eligible") === true;
    const setupDirection = evidenceValue("liquidity_fvg_direction");
    const setupEntry = evidenceValue("liquidity_fvg_entry");
    const setupStop = evidenceValue("liquidity_fvg_stop");
    const expectedSide = delib.direction === "long" ? "BUY" : "SELL";
    if (eligible && setupDirection === expectedSide && typeof setupEntry === "number" && Number.isFinite(setupEntry)) {
      proposal = buildProposal(input.market.symbol, delib.direction === "long" ? "buy" : "sell", input.market.candles, { entry: setupEntry, ...(typeof setupStop === "number" && Number.isFinite(setupStop) ? { stop: setupStop } : {}) });
    }
    if (proposal) {
      bus.send("commander", "risk", "proposal", proposal, now);
      risk = riskManager({ proposal, market: input.market, account: input.account, integrity: input.integrity, security: { severity: security.severity }, hazard: eventHazard(ctx.supplied.news, now), now });
      bus.send("risk", "commander", "risk_decision", risk, now);
    }
  }
  const decision = finalize({ id, deliberation: delib, proposal, risk, securitySeverity: security.severity });
  for (const d of decision.disagreements) if (d.topic === "risk_veto") bus.send("commander", "all", "dispute", d, now);
  const execution = prepareTicket({ request: input.execution, action: decision.action, proposal: decision.action === "NO_TRADE" ? null : proposal, risk: decision.action === "NO_TRADE" ? null : risk, account: input.account, integrity: input.integrity, maxOrderQuantity: input.maxOrderQuantity, decisionId: id });
  bus.send("execution", "commander", "execution_review", execution, now);
  bus.send("commander", "all", "final_decision", decision, now);
  reports.set("risk", riskReport(risk, now)); reports.set("execution", executionReport(execution, now)); reports.set("commander", commanderReport(decision, now));

  const m = input.market;
  return {
    schema: "eti.analysis/1", id, symbol: m.symbol, interval: m.interval, generatedAt: new Date(now).toISOString(), decision, deliberation: delib,
    reports: AGENT_IDS.map((a) => reports.get(a)!), risk, security, execution, messages: bus.messages,
    dataQuality: { provider: m.provider, candles: m.candles.length, lastCandleOpen: m.candles.length ? new Date(m.candles[m.candles.length - 1][0]).toISOString() : null, atr14: lastFinite(atrSeries(m.candles, 14)), orderBook: m.depth ? "rest_snapshot" : "unavailable", orderFlow: m.orderFlow ? { status: "available", provider: m.orderFlow.provider, trades: m.orderFlow.tape.trades, tradeAgeMs: m.orderFlow.dataQuality.tradeAgeMs } : "unavailable", priceCrossCheck: m.crossCheck ? { status: "verified", provider: m.crossCheck.provider, price: m.crossCheck.price } : { status: "not_performed", reason: m.failures.cross_check ?? "No independent provider price was available." }, failures: m.failures },
    disclosures: ["Agents are deterministic statistical/rule-based modules, not language models.", "Fundamental, macro, news and on-chain agents analyse only provider data or data supplied with the request; absent data is reported as insufficient, never invented.", "Outputs are analytical and are not financial advice. No outcome, return or win rate is guaranteed."],
  };
}

export function toDecisionRecord(r: AnalysisResult, executed = false): DecisionRecord {
  const stances: DecisionRecord["stances"] = {};
  for (const rep of r.reports) if (rep.status === "ok" && (rep.stance === "bullish" || rep.stance === "bearish") && rep.agent !== "commander") stances[rep.agent] = rep.stance;
  const p = r.decision.action === "NO_TRADE" ? null : r.decision.proposal;
  return { schema: "eti.agent.decision/1", id: r.id, at: r.generatedAt, symbol: r.symbol, interval: r.interval, action: r.decision.action, confidence: r.decision.confidence, entry: p?.entry ?? null, stop: p?.stop ?? null, targets: p?.targets ?? null, riskDecision: r.risk?.decision ?? null, stances, disputes: r.decision.disagreements.length, vetoedBy: r.decision.vetoedBy, executed };
}
