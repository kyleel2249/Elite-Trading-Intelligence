import test from "node:test";
import assert from "node:assert/strict";
import { agentRuntimeStatus } from "./health.ts";

test("runtime inventory reports deterministic agents and no language-model dependency", () => {
  const status = agentRuntimeStatus({});
  assert.equal(status.orchestration.agentCount, 12);
  assert.equal(status.orchestration.decisionModel, "deterministic_specialist_modules");
  assert.equal(status.orchestration.llmEnabled, false);
  assert.equal(status.orchestration.externalModelCalls, false);
  assert.equal(status.autopilot.liveOrdersAllowed, false);
  assert.equal(status.bitget.agentCouncilExecutionIntegrated, true);
});

test("Bitget gateway readiness requires all independent safety prerequisites", () => {
  const base = {
    ETI_BITGET_LIVE_ENABLED: "true",
    ETI_BITGET_EGRESS_VERIFIED: "true",
    BITGET_API_KEY: "key",
    BITGET_API_SECRET: "secret",
    BITGET_API_PASSPHRASE: "passphrase",
    ETI_EXECUTION_LOG: {},
  };
  assert.equal(agentRuntimeStatus(base).bitget.gatewayPreflightReady, true);
  assert.equal(agentRuntimeStatus({ ...base, ETI_KILL_SWITCH: "true" }).bitget.gatewayPreflightReady, false);
  assert.equal(agentRuntimeStatus({ ...base, ETI_BITGET_EGRESS_VERIFIED: "false" }).bitget.gatewayPreflightReady, false);
  assert.equal(agentRuntimeStatus({ ...base, BITGET_API_SECRET: "" }).bitget.gatewayPreflightReady, false);
});

test("runtime status identifies the Worker provider order and requested live futures autopilot mode", () => {
  const status = agentRuntimeStatus({
    MARKET_PROVIDER_ORDER: "bybit,bitget",
    ETI_AGENT_AUTOPILOT_ENABLED: "true",
    ETI_AGENT_AUTOPILOT_EXECUTION_MODE: "bitget_live",
    ETI_EXECUTION_TOKEN: "configured",
    ETI_EXECUTION_LOG: {},
    ETI_PORTFOLIO_DB: {},
  });
  assert.deepEqual(status.marketData.workerProviderOrder, ["bybit", "bitget"]);
  assert.equal(status.marketData.bitgetServerSideScheduledAnalysis, true);
  assert.equal(status.autopilot.enabled, true);
  assert.equal(status.autopilot.mode, "bitget_live");
  assert.equal(status.autopilot.liveOrdersAllowed, false);
});
