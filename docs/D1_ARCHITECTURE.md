# Sigmael D1 workload separation

The authoritative `ETI_PORTFOLIO_DB` remains the source of truth for portfolio ledger, orders, fills, positions, balances and reconciliation. It is not replaced or copied during this rollout.

Provisioned workload databases:
- `ETI_AGENT_DB` / `sigmael-agent-db`: agent state, heartbeats, short-lived execution coordination and agent activity KV.
- `ETI_MARKET_DB` / `sigmael-market-db`: market catalogue snapshots and listing/delisting observations.
- `ETI_EXECUTION_DB` / `sigmael-execution-db`: reserved for execution evidence projections; authoritative orders/fills remain in core.
- `ETI_RESEARCH_DB` / `sigmael-research-db`: reserved for strategy research and backtest datasets.
- `ETI_OPS_DB` / `sigmael-ops-db`: reserved for operational monitoring and diagnostics.
- `ETI_FINANCE_DB` / `sigmael-finance-db`: reserved for financial reporting projections; authoritative ledger remains core.
- `ETI_GOVERNANCE_DB` / `sigmael-governance-db`: reserved for policy versions and governance audit projections.

The deployment workflow idempotently provisions the workload databases and creates a generated Wrangler configuration containing their real IDs. No database IDs are hard-coded into source control. The market catalogue is migrated independently. The D1-backed KV compatibility adapter routes to the agent database; the Bitget catalogue routes to the market database. During local development or before bindings are available, both retain the core D1 fallback.

Cross-database transactions and joins are not available. Any future movement of authoritative trading records must use an idempotent outbox/event flow, reconciliation, and fail-closed execution semantics. The reserved databases are deliberately not used as alternate sources of truth yet.

D1 quotas and account storage quotas are account-level: splitting databases isolates per-database contention and gives workload boundaries, but does not multiply account-level row-read/write allowances. Database provisioning may be rejected if the Cloudflare account is at its database-count limit.
