-- Keep the compatibility adapter's fallback path functional without runtime DDL.
CREATE TABLE IF NOT EXISTS eti_kv (
  key TEXT PRIMARY KEY,
  value TEXT NOT NULL,
  expires_at INTEGER
);
