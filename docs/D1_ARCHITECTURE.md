# Sigmael D1 workload separation

## Active database topology

The production Worker uses three D1 databases, each with a clear ownership boundary:

- `ETI_PORTFOLIO_DB` / `eti-portfolio-db`: authoritative trading and portfolio ledger, orders, fills, positions, balances, and reconciliation. It remains the source of truth.
- `ETI_AGENT_DB` / `sigmael-agent-db`: agent state, heartbeats, durable decision snapshots, execution outcome events, short-lived execution coordination, and legacy KV-compatible agent activity. Its schema is installed by `migrations-agent/`; request handling does not issue runtime DDL. Agent decision/outcome reads and writes are isolated from the portfolio ledger.
- `ETI_MARKET_DB` / `sigmael-market-db`: Bitget instrument catalogue snapshots, listing/delisting observations, and catalogue status metadata. Its schema is installed by `migrations-market/`. Market catalogue reads and writes do not fall back to the portfolio database; an absent market binding is reported as unavailable rather than issuing writes to the trading ledger.

The deployment workflow idempotently provisions only the two active workload databases, generates Wrangler configuration with their real IDs, and applies their migrations before deploying. A retry-safe migration copies active legacy agent KV keys into the agent database using insert-only batches, verifies each key, and records its completion marker separately from application KV data. A separate idempotent migration copies legacy agent decision snapshots and outcome events into agent D1, preserving their immutable IDs. A separate migration copies legacy catalogue snapshots, listing/delisting history, and run metadata into market D1 before market reads/writes are routed exclusively there. Legacy catalogue tables in the portfolio database are retained as a rollback/archive source and are no longer accessed by runtime market code. The portfolio database is retained as the core ledger and is not copied or replaced. Migration 0022 also preserves the KV adapter fallback schema in the portfolio database.

## D1 operation discipline

- No runtime `CREATE TABLE` calls: schema changes are versioned migrations.
- Expired KV-style values are treated as absent on reads; reads do not issue cleanup deletes.
- Agent KV prefix listing uses bounded key ranges and keyset pagination rather than offset scans.
- Catalogue event inserts are batched. Retention pruning runs at most once per UTC day, not on every catalogue refresh.
- Unchanged catalogue snapshots update only their confirmation timestamp; large JSON payloads are rewritten only when the content hash changes.
- Broad Bitget catalogue refresh is no longer scheduled. Trading uses the fixed three-contract portfolio universe, so market-catalogue polling does not consume routine D1 writes.
- The authoritative portfolio ledger stays in its existing database. No high-risk cross-database move is performed without an idempotent outbox, reconciliation, and fail-closed execution semantics.

## Scaling policy

Do not provision empty workload databases pre-emptively. A new D1 database is added only when a concrete workload is migrated, has its own migration set and tests, and its data ownership is documented. This keeps the active topology understandable and avoids unnecessary database administration.

D1 database separation isolates per-database contention; it does not multiply account-level read, write, or storage quotas. Cross-database joins and atomic transactions are unavailable, so projections across databases must use idempotent events and reconciliation.
