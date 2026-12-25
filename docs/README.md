# Documentation index

## Active production policy

| Topic | Document |
|---|---|
| Three portfolios, six assigned traders and responsibilities | [AGENTS.md](AGENTS.md) |
| Scheduled day-trading and scalping cycles | [AGENT_AUTOPILOT.md](AGENT_AUTOPILOT.md) |
| Production market universe and retired venues | [MARKETS.md](MARKETS.md) |
| Strategy assignment and research-only algorithms | [STRATEGY_LIBRARY.md](STRATEGY_LIBRARY.md) |
| Execution authority, live gates and retired endpoints | [EXECUTION_AUTH.md](EXECUTION_AUTH.md) |
| Worker API contract | [API_INTEGRATION.md](API_INTEGRATION.md) |
| D1 workload separation and write discipline | [D1_ARCHITECTURE.md](D1_ARCHITECTURE.md) |
| Secrets, bindings and runtime configuration | [ENVIRONMENT_VARIABLES.md](ENVIRONMENT_VARIABLES.md) |
| Live Bitget setup | [BITGET.md](BITGET.md), [LIVE_TRADING.md](LIVE_TRADING.md) |
| Risk and incident response | [RISK_ENGINE.md](RISK_ENGINE.md), [SECURITY.md](SECURITY.md) |
| Testing and deployment | [TESTING.md](TESTING.md), [DEPLOYMENT.md](DEPLOYMENT.md) |
| Native Android architecture | [NATIVE_KOTLIN_MIGRATION.md](NATIVE_KOTLIN_MIGRATION.md), [TRADE_MOBILE.md](TRADE_MOBILE.md) |

## Legacy reference material

Documents covering Global Alpha, Binance testnet, Bybit, Alpaca, OANDA, MT5, broad market discovery and prior multi-agent designs are historical or read-only unless a current production document explicitly states otherwise. They do not expand the active trading universe or grant order-submission authority.

Production trading is restricted to Gold (`XAUUSDT`), GBP (`GBPUSDUSDT`) and EUR (`EURUSDUSDT`), with one long-only day trader and one short-only scalper assigned to each portfolio.
