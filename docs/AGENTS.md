# ETI multi-agent system

Twelve deterministic (non-LLM) specialised agents exchange schema-validated JSON (`eti.agent.report/1`, `eti.agent.message/1`, `eti.risk.decision/1`, `eti.decision/1`). Code: `worker/agents/`. The twelve agents are **deterministic statistical/rule-based modules, not language models**.

| # | Agent | Data it uses |
|---|---|---|
| 1 | ETI Commander | all reports + risk decision |
| 2 | Quantitative Analyst | candles (+ optional benchmark) |
| 3 | Technical Analyst | candles |
| 4 | Fundamental Analyst | provider tokenomics (CoinGecko) or **supplied** valuation / tokenomics |
| 5 | Macro Intelligence | FRED indicators (needs `FRED_API_KEY`) or **supplied** macro indicators |
| 6 | Crypto Intelligence | order book; **supplied** on-chain metrics |
| 7 | News Intelligence | RSS headlines (CoinDesk, Cointelegraph) or **supplied** news items + calendar events |
| 8 | Elite Trader Researcher | candles (simplified public methodologies) |
| 9 | Risk Manager | proposal, raw market data, account state, security severity, event hazards |
| 10 | Execution Specialist | approved proposal, broker, clientOrderId |
| 11 | Performance Auditor | stored decisions + later candles |
| 12 | Fraud & Security Analyst | candles, book, cross-provider price, integration config |

## Guarantees

* **Risk veto is structural.** `riskManager()` sees only the proposal and raw data (never analyst opinions). If it rejects, `finalize()` returns `NO_TRADE` with `vetoedBy: "risk"`, `executionEligible` is false, no order ticket is built, and `/api/agents/execute` returns 409 without contacting any broker.
* **Disagreements are reported.** Opposing confident stances become a `direction` dispute (positions, explanation, resolution); all dissenting agents are listed in `dissent`; agents without data are listed as *abstaining*, never counted as neutral. A risk veto against the consensus is its own `risk_veto` dispute.
* **No fabricated data.** Fundamental, macro, news and on-chain agents return `insufficient_data` unless a provider returned data or the caller supplied inputs (see `docs/AGENT_PROVIDERS.md`). Caller-supplied data overrides provider data.
* **LLM-free by design.** Agents use deterministic rules, indicators, statistics and structured data only; there is no model SDK, prompt runtime or hosted inference call.
* **Paper/testnet only.** The Execution Specialist produces limit-order tickets and forwards them to the existing `/api/orders` gateway (bearer token, kill switch, in-process paper safeguards, KV audit log). The live route is never used.
* Confidence values are heuristic scores, not probabilities. Spot markets cannot be shorted: `SELL` is executable only against an existing `positionQuantity`. Shorting exists only on the Binance USD-M **testnet** futures path (`docs/FUTURES.md`).

## Endpoints

* `GET /agents` – dashboard. `GET /api/agents` – roster, integration status, latest audit summary.
* `GET /api/agents/analyze?symbol=BTCUSDT&interval=1h[&benchmark=ETHUSDT]` – read-only analysis; analysis is read-only by default.
* `POST /api/agents/analyze` – body may include `account`, `fundamentals`, `macro`, `news`, `onchain`, `benchmark`; include `record:true` and the existing bearer token to persist the full snapshot to D1; without authenticated opt-in, analysis remains read-only.
* `POST /api/agents/execute` – bearer token required. Body: `symbol`, `interval`, `account`, supplied data, `execution: { broker, clientOrderId, riskConfirmed: true, executionSource? }`.
* `GET /api/agents/decisions?limit=25[&before=UNIX_MS&beforeId=DECISION_ID][&symbol=BTCUSDT]` – bearer token required; returns full immutable D1 snapshots with reports, evidence, message trail, dissent, risk checks and final decisions. Page size is capped at 100; use the returned `nextBefore` and `nextBeforeId` together for stable pagination when several decisions share the same timestamp; requires `ETI_PORTFOLIO_DB`.
* `GET /api/agents/audit` – bearer token required. Replays recorded decisions against later candles (stop-first, fees ignored), reports win rate with a Wilson interval and per-agent accuracy. Agents with ≥20 resolved trades and accuracy below 50% have their Commander weight reduced (floor 0.5×).

```json
{"symbol":"BTCUSDT","interval":"1h","account":{"equityUsd":10000,"dailyPnlPct":0,"drawdownPct":0,"openRiskPct":0},
 "news":{"events":[{"name":"FOMC","time":"2026-11-10T19:00:00Z","impact":"high"}]},
 "macro":{"expectedRateChangeBps":-25,"dxyChange30dPct":-1.2}}
```

## Default risk limits (`DEFAULT_RISK_PARAMS`)

1% equity risk per trade, 20% max position, -3% daily loss stop, 10% drawdown stop, 6% open-risk budget, 25 bps max spread, 10% max book participation, stop 0.75–4× ATR, ATR ≤ 8% of price, final-target R:R ≥ 2, stale-data and high-impact-event vetoes, kill switch, security severity ≥ high.

## Scheduled integration

The deployed council is deterministic and LLM-free. Its scheduled autopilot is internal-paper-only; it does not submit live Bitget, Alpaca or Binance orders.

The Cloudflare Worker runs the multi-agent autopilot every five minutes (`*/5 * * * *`). Each scheduled symbol is assessed by all twelve agents first; the authenticated analysis request sets `record:true`, so actionable and `NO_TRADE` council snapshots are archived before Omnisignal strategy gates run. Swift + GainzAlgo strategy agreement, Commander confidence, security checks, the Risk Manager veto, position limits, the execution token, KV idempotency and the existing order gateway remain independent requirements. Automatic submission is restricted to ETI INTERNAL PAPER; the controller never submits live Bybit or Bitget orders. `GET /api/agents/autopilot` reports scheduler cadence, readiness blockers, storage availability and the latest cycle. The Agent Intelligence Center refreshes this status every 30 seconds.

## Durable agent audit

Migration `0017_agent_decision_audit.sql` creates an append-only `eti_agent_decisions` table and indexes. The existing `ETI_PORTFOLIO_DB` D1 binding is reused; no new database or external API key is required. Snapshots use `INSERT OR IGNORE` keyed by decision ID, making retries idempotent. Database triggers reject updates and deletes. The existing KV compact decision log remains for compatibility. Audit writes are opt-in for analysis: POST requests require the existing bearer token and `record:true`, preventing unauthenticated callers from filling the D1 archive. The response distinguishes `d1`, `kv_fallback`, `none`, and `not_requested`; it never claims a failed write succeeded.

## Configuration still required

Account state per request (or Binance testnet credentials so it can be read); broker secrets, `ETI_EXECUTION_TOKEN` and the `ETI_EXECUTION_LOG` KV binding for execution; `FRED_API_KEY` for macro data.

## Limits

Researcher methodologies are simplified readings of public descriptions, not the traders' systems. News sentiment in the News agent is a lexicon heuristic. The Fraud & Security agent is an anomaly screen, not forensics. Auditor outcomes ignore fees and slippage. Binance order filters (lot size, tick, minimum notional) are applied by the agent execute route; Alpaca filters are not.

Limits: specialist reports remain deterministic statistical/rule-based modules. Durable D1 snapshots preserve the complete decision evidence and agent message trail. Performance calibration remains governed by the Auditor and its minimum sample-size threshold.
