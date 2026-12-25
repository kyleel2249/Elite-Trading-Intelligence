/** Durable, append-only D1 persistence for the six portfolio-bound trading agents. */
import { isAllowedPortfolioSymbol, TRADING_SYMBOLS } from "./portfolio-config.ts";
export interface AgentDecisionSnapshot {
  schema: "eti.analysis/1"; id: string; symbol: string; interval: string; generatedAt: string;
  decision: { action: "BUY" | "SELL" | "NO_TRADE"; confidence: number };
  dataQuality: Record<string, unknown>;
}
export interface AgentAuditDb {
  prepare(sql: string): {
    bind(...values: unknown[]): {
      run(): Promise<{ meta?: { changes?: number } }>;
      all(): Promise<{ results?: Record<string, unknown>[] }>;
    };
  };
}
export interface PersistResult { status: "stored" | "duplicate"; id: string }
function safeConfidence(value: unknown): number {
  return typeof value === "number" && Number.isFinite(value) ? Math.max(0, Math.min(1, value)) : 0;
}
/** INSERT OR IGNORE makes retries idempotent. Existing decision IDs have no update path. */
export async function persistAgentDecision(db: AgentAuditDb, snapshot: AgentDecisionSnapshot, executed = false): Promise<PersistResult> {
  const createdAt = Date.parse(snapshot.generatedAt);
  if (!snapshot.id || snapshot.id.length > 128 || !Number.isFinite(createdAt)) throw new Error("invalid_decision_identity");
  if (!isAllowedPortfolioSymbol(snapshot.symbol) || !snapshot.interval) throw new Error("invalid_decision_market");
  if (!["BUY", "SELL", "NO_TRADE"].includes(snapshot.decision?.action)) throw new Error("invalid_decision_action");
  const payload = JSON.stringify({ ...snapshot, audit: { executed: executed === true, persistedAt: new Date().toISOString() } });
  if (payload.length > 750_000) throw new Error("decision_snapshot_too_large");
  const result = await db.prepare("INSERT OR IGNORE INTO eti_agent_decisions (id, created_at, symbol, interval, provider, action, confidence, executed, payload_json) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")
    .bind(snapshot.id, createdAt, snapshot.symbol, snapshot.interval, typeof snapshot.dataQuality?.provider === "string" ? snapshot.dataQuality.provider.slice(0, 80) : "unknown", snapshot.decision.action, safeConfidence(snapshot.decision.confidence), executed ? 1 : 0, payload).run();
  return { status: (result.meta?.changes ?? 0) > 0 ? "stored" : "duplicate", id: snapshot.id };
}
export async function listAgentDecisions(db: AgentAuditDb, options: { limit?: number; before?: number; beforeId?: string; symbol?: string; actionableOnly?: boolean } = {}): Promise<{ records: AgentDecisionSnapshot[]; nextBefore: number | null; nextBeforeId: string | null }> {
  const limit = Math.max(1, Math.min(100, Math.floor(options.limit ?? 25)));
  const before = Number.isFinite(options.before) ? Number(options.before) : null;
  const beforeId = options.beforeId;
  if (beforeId !== undefined && (!beforeId || before === null || beforeId.length > 128)) throw new Error("invalid_pagination_cursor");
  const symbol = options.symbol && isAllowedPortfolioSymbol(options.symbol) ? options.symbol : null;
  if (options.symbol && !symbol) throw new Error("invalid_decision_market");
  const clauses: string[] = ["symbol IN (?, ?, ?)"], values: unknown[] = [...TRADING_SYMBOLS];
  if (before !== null && beforeId !== undefined) {
    clauses.push("(created_at < ? OR (created_at = ? AND id < ?))");
    values.push(before, before, beforeId);
  } else if (before !== null) {
    clauses.push("created_at < ?");
    values.push(before);
  }
  if (symbol) { clauses.push("symbol = ?"); values.push(symbol); }
  if (options.actionableOnly) clauses.push("action IN ('BUY', 'SELL')");
  const where = clauses.join(" AND ") || "1=1";
  const result = await db.prepare(`SELECT payload_json, created_at, id FROM eti_agent_decisions WHERE ${where} ORDER BY created_at DESC, id DESC LIMIT ?`).bind(...values, limit + 1).all();
  const rows = result.results ?? [], page = rows.slice(0, limit);
  const records = page.flatMap((row) => {
    if (typeof row.payload_json !== "string") return [];
    try { const parsed = JSON.parse(row.payload_json); return parsed && parsed.schema === "eti.analysis/1" ? [parsed as AgentDecisionSnapshot] : []; }
    catch { return []; }
  });
  const last = page[page.length - 1];
  const hasMore = rows.length > limit;
  return {
    records,
    nextBefore: hasMore && typeof last?.created_at === "number" ? last.created_at : null,
    nextBeforeId: hasMore && typeof last?.id === "string" ? last.id : null,
  };
}


export interface AgentMemorySummary {
  total: number;
  buy: number;
  sell: number;
  noTrade: number;
  executedPaper: number;
  averageConfidence: number;
  latestAt: number | null;
  windowStart: number;
  symbol: string | null;
}

/** Public-safe aggregate only: never returns decision payloads, agent messages or account fields. */
export async function summarizeAgentMemory(
  db: AgentAuditDb,
  options: { since?: number; symbol?: string } = {},
): Promise<AgentMemorySummary> {
  const windowStart = Number.isFinite(options.since) ? Number(options.since) : Date.now() - 30 * 24 * 60 * 60 * 1000;
  const symbol = options.symbol && isAllowedPortfolioSymbol(options.symbol) ? options.symbol : null;
  if (options.symbol && !symbol) throw new Error("invalid_decision_market");
  const where = symbol ? "created_at >= ? AND symbol IN (?, ?, ?) AND symbol = ?" : "created_at >= ? AND symbol IN (?, ?, ?)";
  const values = symbol ? [windowStart, ...TRADING_SYMBOLS, symbol] : [windowStart, ...TRADING_SYMBOLS];
  const result = await db.prepare(
    `SELECT COUNT(*) AS total,
      SUM(CASE WHEN action = 'BUY' THEN 1 ELSE 0 END) AS buy,
      SUM(CASE WHEN action = 'SELL' THEN 1 ELSE 0 END) AS sell,
      SUM(CASE WHEN action = 'NO_TRADE' THEN 1 ELSE 0 END) AS no_trade,
      SUM(CASE WHEN executed = 1 THEN 1 ELSE 0 END) AS executed_paper,
      AVG(confidence) AS average_confidence,
      MAX(created_at) AS latest_at
     FROM eti_agent_decisions WHERE ${where}`
  ).bind(...values).all();
  const row = result.results?.[0] ?? {};
  const number = (key: string) => {
    const value = Number(row[key] ?? 0);
    return Number.isFinite(value) ? value : 0;
  };
  const latest = Number(row.latest_at);
  return {
    total: number("total"),
    buy: number("buy"),
    sell: number("sell"),
    noTrade: number("no_trade"),
    executedPaper: number("executed_paper"),
    averageConfidence: Math.max(0, Math.min(1, number("average_confidence"))),
    latestAt: Number.isFinite(latest) && latest > 0 ? latest : null,
    windowStart,
    symbol,
  };
}

export type AgentOutcomeStatus = "submitted" | "partially_filled" | "filled" | "closed" | "cancelled" | "rejected" | "unknown";
export interface AgentOutcomeEvent {
  eventId: string; decisionId: string; occurredAt: string; symbol: string;
  venue: "paper" | "bitget"; status: AgentOutcomeStatus; orderId?: string;
  quantity?: number; averageFillPrice?: number; netPnl?: number; fees?: number;
  funding?: number; slippageBps?: number; metadata?: Record<string, unknown>;
}
const OUTCOME_STATUSES = new Set<AgentOutcomeStatus>(["submitted","partially_filled","filled","closed","cancelled","rejected","unknown"]);
function optionalFinite(value: unknown, field: string): number | null {
  if (value === undefined || value === null) return null;
  if (typeof value !== "number" || !Number.isFinite(value)) throw new Error("invalid_" + field);
  return value;
}
/** Append an idempotent execution/fill/close event. Events never overwrite earlier lifecycle evidence. */
export async function persistAgentOutcome(db: AgentAuditDb, event: AgentOutcomeEvent, now = Date.now()): Promise<PersistResult> {
  const occurredAt = Date.parse(event.occurredAt);
  if (!/^[a-zA-Z0-9_-]{8,128}$/.test(event.eventId) || !/^[a-zA-Z0-9_-]{8,128}$/.test(event.decisionId) || !Number.isFinite(occurredAt) || occurredAt > now + 60_000)
    throw new Error("invalid_outcome_identity");
  if (!isAllowedPortfolioSymbol(event.symbol) || !["paper","bitget"].includes(event.venue) || !OUTCOME_STATUSES.has(event.status))
    throw new Error("invalid_outcome_market_or_status");
  const quantity = optionalFinite(event.quantity, "quantity");
  const averageFillPrice = optionalFinite(event.averageFillPrice, "average_fill_price");
  const netPnl = optionalFinite(event.netPnl, "net_pnl");
  const fees = optionalFinite(event.fees, "fees");
  const funding = optionalFinite(event.funding, "funding");
  const slippageBps = optionalFinite(event.slippageBps, "slippage_bps");
  if ((quantity !== null && quantity < 0) || (averageFillPrice !== null && averageFillPrice < 0) || (fees !== null && fees < 0))
    throw new Error("negative_execution_measure");
  const payload = JSON.stringify({ ...event, metadata: event.metadata ?? {}, recordedAt: new Date(now).toISOString() });
  if (payload.length > 32_000) throw new Error("outcome_payload_too_large");
  const result = await db.prepare("INSERT OR IGNORE INTO eti_agent_outcomes (event_id, decision_id, occurred_at, recorded_at, symbol, venue, status, order_id, quantity, average_fill_price, net_pnl, fees, funding, slippage_bps, payload_json) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
    .bind(event.eventId, event.decisionId, occurredAt, now, event.symbol, event.venue, event.status, event.orderId ?? null, quantity, averageFillPrice, netPnl, fees, funding, slippageBps, payload).run();
  return { status: (result.meta?.changes ?? 0) > 0 ? "stored" : "duplicate", id: event.eventId };
}
