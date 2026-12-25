-- Durable idempotency markers for one-time cross-database data migrations.
CREATE TABLE IF NOT EXISTS eti_migration_state (
  key TEXT PRIMARY KEY,
  value TEXT NOT NULL,
  updated_at INTEGER NOT NULL
);
