-- Market catalogue is isolated from the authoritative portfolio/trading ledger.
CREATE TABLE IF NOT EXISTS eti_bitget_catalogue (
  category TEXT PRIMARY KEY CHECK(category IN ('SPOT','USDT-FUTURES','USDC-FUTURES','COIN-FUTURES','MARGIN')),
  rows_json TEXT NOT NULL,
  pair_count INTEGER NOT NULL CHECK(pair_count >= 0),
  content_hash TEXT NOT NULL,
  fetched_at INTEGER NOT NULL,
  changed_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS eti_bitget_catalogue_events (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  at INTEGER NOT NULL,
  category TEXT NOT NULL CHECK(category IN ('SPOT','USDT-FUTURES','USDC-FUTURES','COIN-FUTURES','MARGIN')),
  change TEXT NOT NULL CHECK(change IN ('listed','delisted')),
  symbol TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_eti_bitget_catalogue_events_at ON eti_bitget_catalogue_events(at);
CREATE TABLE IF NOT EXISTS eti_bitget_catalogue_meta (
  k TEXT PRIMARY KEY,
  v TEXT NOT NULL,
  updated_at INTEGER NOT NULL
);
