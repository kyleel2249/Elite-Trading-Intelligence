-- Agent/legacy KV compatibility data is isolated from the authoritative portfolio ledger.
CREATE TABLE IF NOT EXISTS eti_kv (
  key TEXT PRIMARY KEY,
  value TEXT NOT NULL,
  expires_at INTEGER
);
