-- Idempotency markers for one-time migration of existing catalogue history.
CREATE TABLE IF NOT EXISTS eti_market_migration_state (
  key TEXT PRIMARY KEY,
  value TEXT NOT NULL,
  updated_at INTEGER NOT NULL
);
