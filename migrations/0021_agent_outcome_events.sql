-- Append-only lifecycle events linking deterministic agent decisions to execution and realized outcomes.
CREATE TABLE IF NOT EXISTS eti_agent_outcomes (
  event_id TEXT PRIMARY KEY,
  decision_id TEXT NOT NULL,
  occurred_at INTEGER NOT NULL,
  recorded_at INTEGER NOT NULL,
  symbol TEXT NOT NULL,
  venue TEXT NOT NULL CHECK(venue IN ('paper','bitget')),
  status TEXT NOT NULL CHECK(status IN ('submitted','partially_filled','filled','closed','cancelled','rejected','unknown')),
  order_id TEXT,
  quantity REAL,
  average_fill_price REAL,
  net_pnl REAL,
  fees REAL,
  funding REAL,
  slippage_bps REAL,
  payload_json TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_eti_agent_outcomes_decision
  ON eti_agent_outcomes(decision_id, occurred_at, event_id);
CREATE INDEX IF NOT EXISTS idx_eti_agent_outcomes_symbol_time
  ON eti_agent_outcomes(symbol, occurred_at DESC);
CREATE TRIGGER IF NOT EXISTS eti_agent_outcomes_no_update
BEFORE UPDATE ON eti_agent_outcomes
BEGIN SELECT RAISE(ABORT, 'agent outcome events are immutable'); END;
CREATE TRIGGER IF NOT EXISTS eti_agent_outcomes_no_delete
BEFORE DELETE ON eti_agent_outcomes
BEGIN SELECT RAISE(ABORT, 'agent outcome events are immutable'); END;
