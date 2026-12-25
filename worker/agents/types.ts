/**
 * Deterministic analysis-module contracts. These internal modules provide evidence to the six registered portfolio traders;
 * they do not have independent order-submission authority. Confidence values are heuristic scores, not probabilities of profit.
 */
import type { Depth, Kline } from "../market.ts";
export type { Depth, Kline };

/** Internal evidence-analysis roles only; executable trading identities are exclusively the six AGENT_ROSTER entries below. */
export const AGENT_IDS = [
  "commander", "quant", "technical", "fundamental", "macro", "crypto",
  "news", "researcher", "risk", "execution", "auditor", "security",
] as const;
export type AgentId = (typeof AGENT_IDS)[number];
/** Analysis modules whose stance contributes to directional consensus. Risk/Execution/Auditor/Security never vote on direction. */
export const DIRECTIONAL_AGENTS: AgentId[] = ["quant", "technical", "fundamental", "macro", "crypto", "news", "researcher"];

export interface AgentProfile { id: string; number: number; name: string; mandate: string; responsibilities: string[]; inputs: string[]; externalDataRequired: string | null }
/** Exactly six active trading agents. Risk, execution, audit and data-quality checks remain shared control services, not autonomous traders. */
export const AGENT_ROSTER: AgentProfile[] = [
  { id: "gold_day_long", number: 1, name: "GOLD DAY TRADER · LONG", mandate: "Trades XAUUSDT only; day-trading timeframe; long entries only; assigned Gold intraday strategy.",    responsibilities: ["Confirm H1 trend and 15m structure", "Trade Gold intraday breakout/retest setups long-only", "Verify volatility, liquidity and order-book quality before entry", "Manage partial exits and tighten the assigned trailing-profit plan"],
    inputs: ["XAUUSDT candles", "Gold intraday strategy", "risk approval"], externalDataRequired: null },
  { id: "gold_scalper_short", number: 2, name: "GOLD SCALPER · SHORT", mandate: "Trades XAUUSDT only; one-minute scalping; short entries only; assigned Gold intraday strategy.",    responsibilities: ["Monitor 1m Gold liquidity sweeps and short-term order-flow shifts", "Enter short-only after confirmed rejection and momentum failure", "Reject wide spreads, stale ticks and weak liquidity", "Manage fast exits and prevent duplicate exposure"],
    inputs: ["XAUUSDT candles", "Gold intraday strategy", "risk approval"], externalDataRequired: null },
  { id: "gbp_day_long", number: 3, name: "GBP DAY TRADER · LONG", mandate: "Trades GBPUSDUSDT only; day-trading timeframe; long entries only; assigned GBP swing strategy.",    responsibilities: ["Maintain GBP/USD H4 directional context and H1 swing structure", "Use the assigned GBP swing strategy for 15m long-only entries", "Confirm London/New York liquidity and macro-event risk", "Manage position duration and strategy-defined exits"],
    inputs: ["GBPUSDUSDT candles", "GBP swing strategy", "risk approval"], externalDataRequired: null },
  { id: "gbp_scalper_short", number: 4, name: "GBP SCALPER · SHORT", mandate: "Trades GBPUSDUSDT only; one-minute scalping; short entries only; assigned GBP swing strategy.",    responsibilities: ["Monitor 1m GBP/USD microstructure and short-term liquidity sweeps", "Enter short-only when the GBP swing thesis confirms a bearish retest", "Check spread, session liquidity and event risk before execution", "Manage fast exits without changing the assigned strategy"],
    inputs: ["GBPUSDUSDT candles", "GBP swing strategy", "risk approval"], externalDataRequired: null },
  { id: "eur_day_long", number: 5, name: "EUR DAY TRADER · LONG", mandate: "Trades EURUSDUSDT only; day-trading timeframe; long entries only; assigned EUR position strategy.",    responsibilities: ["Maintain EUR/USD H4 macro and correlated-market context", "Use the assigned EUR position strategy for 15m long-only entries", "Confirm structure, volatility and event-risk conditions", "Manage position duration and strategy-defined exits"],
    inputs: ["EURUSDUSDT candles", "EUR position strategy", "risk approval"], externalDataRequired: null },
  { id: "eur_scalper_short", number: 6, name: "EUR SCALPER · SHORT", mandate: "Trades EURUSDUSDT only; one-minute scalping; short entries only; assigned EUR position strategy.",    responsibilities: ["Monitor 1m EUR/USD liquidity and order-flow imbalance", "Enter short-only after a confirmed bearish sweep/rejection", "Check spread, session liquidity and stale-data conditions", "Manage fast exits and prevent overlapping EUR exposure"],
    inputs: ["EURUSDUSDT candles", "EUR position strategy", "risk approval"], externalDataRequired: null },
];

export type Stance = "bullish" | "bearish" | "neutral" | "no_data";
export type ReportStatus = "ok" | "insufficient_data" | "error";
export interface Evidence { label: string; value: number | string | boolean | null; note?: string }
export const REPORT_SCHEMA = "eti.agent.report/1" as const;
export interface AgentReport {
  schema: typeof REPORT_SCHEMA; agent: AgentId; status: ReportStatus; stance: Stance;
  /** Heuristic strength of the agent's own view, 0..1. Not a probability. */
  confidence: number; summary: string; evidence: Evidence[]; warnings: string[]; missingInputs: string[]; generatedAt: string;
}
export interface ReportInit { status?: ReportStatus; stance?: Stance; confidence?: number; summary: string; evidence?: Evidence[]; warnings?: string[]; missingInputs?: string[] }

const c01 = (x: number) => Math.min(1, Math.max(0, Number.isFinite(x) ? x : 0));
const sig = (x: number) => Number(x.toPrecision(7));
export function makeReport(agent: AgentId, r: ReportInit, now = Date.now()): AgentReport {
  return {
    schema: REPORT_SCHEMA, agent, status: r.status ?? "ok", stance: r.stance ?? "neutral",
    confidence: Math.round(c01(r.confidence ?? 0) * 1000) / 1000,
    summary: r.summary.slice(0, 600),
    evidence: (r.evidence ?? []).slice(0, 40).map((e) => ({
      label: e.label,
      value: typeof e.value === "number" ? (Number.isFinite(e.value) ? sig(e.value) : null) : e.value,
      ...(e.note ? { note: e.note.slice(0, 300) } : {}),
    })),
    warnings: (r.warnings ?? []).slice(0, 20).map((w) => w.slice(0, 300)),
    missingInputs: (r.missingInputs ?? []).slice(0, 20),
    generatedAt: new Date(now).toISOString(),
  };
}
export const noData = (agent: AgentId, summary: string, missing: string[], now = Date.now()) =>
  makeReport(agent, { status: "insufficient_data", stance: "no_data", confidence: 0, summary, missingInputs: missing }, now);
export const errorReport = (agent: AgentId, err: string, now = Date.now()) =>
  makeReport(agent, { status: "error", stance: "no_data", confidence: 0, summary: "Agent failed: " + err, warnings: [err] }, now);

/** Returns a list of schema violations (empty = valid). The Commander only consumes reports that validate. */
export function validateReport(x: unknown): string[] {
  if (!x || typeof x !== "object") return ["not_object"];
  const r = x as Record<string, unknown>; const e: string[] = [];
  if (r.schema !== REPORT_SCHEMA) e.push("schema");
  if (!AGENT_IDS.includes(r.agent as AgentId)) e.push("agent");
  if (!["ok", "insufficient_data", "error"].includes(r.status as string)) e.push("status");
  if (!["bullish", "bearish", "neutral", "no_data"].includes(r.stance as string)) e.push("stance");
  if (typeof r.confidence !== "number" || !(r.confidence >= 0 && r.confidence <= 1)) e.push("confidence");
  if (typeof r.summary !== "string" || !r.summary) e.push("summary");
  for (const k of ["evidence", "warnings", "missingInputs"]) if (!Array.isArray(r[k])) e.push(k);
  if (typeof r.generatedAt !== "string" || Number.isNaN(Date.parse(r.generatedAt))) e.push("generatedAt");
  return e;
}

export type MessageType = "report" | "proposal" | "risk_decision" | "security_alert" | "dispute" | "execution_review" | "final_decision";
export interface AgentMessage { schema: "eti.agent.message/1"; seq: number; at: string; from: AgentId; to: AgentId | "all"; type: MessageType; payload: unknown }
export class MessageBus {
  messages: AgentMessage[] = [];
  seq = 0;
  send(from: AgentId, to: AgentId | "all", type: MessageType, payload: unknown, now = Date.now()): AgentMessage {
    const m: AgentMessage = { schema: "eti.agent.message/1", seq: ++this.seq, at: new Date(now).toISOString(), from, to, type, payload };
    this.messages.push(m);
    return m;
  }
}

export interface OrderFlowContext {
  provider: string; generatedAt: string;
  tape: { trades: number; buyVolume: number; sellVolume: number; delta: number; deltaPct: number; cumulativeDelta: number };
  depth: { spreadBps: number; imbalance: number; microprice: number; bidNotional: number; askNotional: number };
  dataQuality: { tradeAgeMs: number; tradeCount: number; notes?: string[] };
}
export interface MarketInput {
  symbol: string; interval: string; candles: Kline[]; depth: Depth | null; provider: string; fetchedAt: number; lastPrice?: number;
  crossCheck: { provider: string; price: number } | null;
  benchmark: { symbol: string; candles: Kline[] } | null;
  failures: Record<string, string>; orderFlow?: OrderFlowContext | null;
}
/** Caller-supplied research data. The agents never invent any of it; absent data yields insufficient_data. */
export interface SuppliedData { fundamentals?: unknown; macro?: unknown; news?: unknown; onchain?: unknown; orderFlow?: unknown }
export interface AccountState { equityUsd?: number; availableUsd?: number; positionQuantity?: number; dailyPnlPct?: number; drawdownPct?: number; openRiskPct?: number }
export interface Integrity { killSwitch: boolean; liveFlagSet: boolean; auditLogConfigured: boolean }
export interface Ctx { market: MarketInput; supplied: SuppliedData; now: number; integrity: Integrity }

export interface TradeProposal {
  symbol: string; side: "buy" | "sell"; entry: number; stop: number; targets: [number, number, number];
  atr: number; stopDistance: number; basis: string;
}
