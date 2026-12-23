# ETI Multi-Agent Runtime

## Existing council

ETI already contains twelve structured specialist modules: Commander, Quantitative,
Technical, Fundamental, Macro, Crypto, News, Researcher, Risk, Execution, Auditor,
and Security. They exchange schema-validated reports through the council message bus.
The Commander consolidates directional evidence; the Risk Manager has a binding veto.
Decision snapshots are persisted to D1, with a compact KV fallback where configured. The public `GET /api/agents/insights` endpoint exposes only 30-day aggregate counts and average confidence; it never returns raw snapshots or agent messages.

The specialist modules are deterministic statistical and rule-based components. They
are not language models, and the Worker makes no language-model calls. The runtime
inventory explicitly reports `llmEnabled: false` and `externalModelCalls: false`.
No LLM SDK, model-provider secret, prompt chain, or inference endpoint is part of
the active agent runtime. Classical indicators, statistical forecasts and bounded
numerical models are not LLMs and remain available where covered by tests.

## Execution boundaries

The scheduled agent autopilot is restricted to ETI INTERNAL PAPER. It runs every five
minutes, applies council confidence and agreement gates, evaluates the FVG and strategy
consensus gates, and submits only through the existing order gateway. It does not submit
Bitget live orders.

The scheduled agent controller is production-deployed automation, but its order
destination is simulated internal paper trading only. It does not place real-money
orders. The independently implemented Bitget gateway is not yet connected to the
agent council; therefore this repository must not be described as live autonomous
agent execution until that integration is completed and verified end-to-end.

The Bitget order gateway is a separate, fail-closed integration. It requires explicit
live enablement, verified Worker egress, server-side API credentials, an audit KV
binding, and an inactive kill switch. The agent council is not yet wired to that
gateway; the runtime endpoint reports this rather than implying that live agent
execution is active.

## Bitget data path

Bitget public market data is browser-direct because Bitget may block Cloudflare Worker
egress. The scheduled server-side autopilot cannot consume a browser-only feed. Its
market analysis uses the Worker provider order configured in wrangler.jsonc
(currently Bybit). Changing the Worker priority to Bitget without verified egress
would make scheduled analysis unreliable, so the configuration must remain honest.

## Runtime diagnostics

- GET /api/agents/runtime reports agent registration, deterministic mode,
  persistence bindings, market-data transport, autopilot mode and Bitget readiness.
- GET /api/agents includes the same runtime inventory for dashboard clients.
- No credentials, raw secret values, account balances or private exchange responses
  are returned by the runtime inventory.

## Safe progression to live Bitget execution

Before connecting the council to live Bitget orders, implement and verify a signed
server-side account/equity/positions loader, contract-specific quantity/price filters,
position-mode and margin-mode validation, idempotent order submission, order/fill
reconciliation, and protective-order verification. The agent route must pass its
own approved decision and the independent risk gate before calling the Bitget
gateway. If any of these checks fail, it must abstain. Live execution must remain
disabled until the complete path is tested against a non-live environment and
production egress is verified.


## LLM removal and deterministic operation

LLM use is disabled by architecture, not by a runtime toggle. Agents calculate
signals from validated market/provider inputs, exchange structured reports over
the message bus, and use the Commander plus binding Risk Manager veto. A CI policy
test rejects adding common hosted-LLM SDKs or inference endpoints to the Worker
agent/analysis runtime. No model API key is required.

## Production status

The Cloudflare Worker, deterministic analysis council, durable decision archive,
scheduled internal-paper autopilot and separate Bitget gateway are deployable
components. Live autonomous agent execution remains **not production-enabled**:
the council-to-Bitget live route, signed account/equity/position loading,
contract-specific filters, order/fill reconciliation and protective-order
verification must be completed and tested before the agent controller may submit
real exchange orders. A successful Worker deployment does not prove live trading
readiness.