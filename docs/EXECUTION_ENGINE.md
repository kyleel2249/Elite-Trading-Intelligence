# Legacy Python execution API

The Python account-level autonomous supervisor is retired and is not started by the FastAPI application. The API cannot enable account-level autonomous mode; existing autonomous-mode submissions fail closed. This prevents a separate generic execution actor from trading alongside the six portfolio agents.

## Remaining manual/assisted functionality

- Account creation, credential vaulting and permission verification remain available for operator-managed records.
- `intelligence_only` records signals without creating orders.
- `assisted` mode may create a proposal that requires explicit operator approval; approval re-runs the safety and execution checks.
- Direct operator orders remain API-key protected and are restricted to `XAUUSDT`, `GBPUSDUSDT` and `EURUSDUSDT`.
- Reduce-only closes and reconciliation remain available for existing positions.

The Worker is the active autonomous execution path. It accepts new agent orders only from the six registered portfolio identities, with the fixed portfolio strategy, direction and timeframe. See [Agent autopilot](AGENT_AUTOPILOT.md) and [Live execution](LIVE_TRADING.md).

The Python `execution_supervisor_job` is not scheduled. Its historical implementation and database records are retained for audit/reference; they do not authorize new autonomous orders.
