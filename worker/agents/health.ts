/**
 * Truthful runtime inventory for ETI's multi-agent stack.
 * Distinguishes deterministic specialist agents, scheduled live/paper trading profiles, and broker-specific execution gates.
 */
import { AGENT_ROSTER } from "./types.ts";

type RuntimeEnv = {
  ETI_AGENT_AUTOPILOT_ENABLED?: string;
  ETI_AGENT_AUTOPILOT_EXECUTION_MODE?: string;
  OANDA_API_TOKEN?: string;
  OANDA_ACCOUNT_ID?: string;
  OANDA_LIVE_ENABLED?: string;
  OANDA_EGRESS_VERIFIED?: string;
  OANDA_ENVIRONMENT?: string;
  ETI_EXECUTION_TOKEN?: string;
  ETI_EXECUTION_LOG?: unknown;
  ETI_PORTFOLIO_DB?: unknown;
  ETI_AGENT_DB?: unknown;
  ETI_KILL_SWITCH?: string;
  ETI_BITGET_LIVE_ENABLED?: string;
  ETI_BITGET_EGRESS_VERIFIED?: string;
  BITGET_API_KEY?: string;
  BITGET_API_SECRET?: string;
  BITGET_API_PASSPHRASE?: string;
  BITGET_DEMO_API_KEY?: string;
  BITGET_DEMO_API_SECRET?: string;
  BITGET_DEMO_API_PASSPHRASE?: string;
  ETI_BITGET_DEMO_ENABLED?: string;
  ETI_BITGET_DEMO_EGRESS_VERIFIED?: string;
  MARKET_PROVIDER_ORDER?: string;
};

export function agentRuntimeStatus(env: RuntimeEnv) {
  const killSwitch = env.ETI_KILL_SWITCH === "true";
  const bitgetCredentialsConfigured = !!((env.BITGET_API_KEY || (env as any).BITGET_KEY || (env as any).BITGET_ACCESS_KEY) && (env.BITGET_API_SECRET || (env as any).BITGET_SECRET_KEY || (env as any).BITGET_SECRET) && (env.BITGET_API_PASSPHRASE || (env as any).BITGET_PASSPHRASE));
  const bitgetGatewayConfigured = env.ETI_BITGET_LIVE_ENABLED === "true"
    && env.ETI_BITGET_EGRESS_VERIFIED === "true"
    && bitgetCredentialsConfigured
    && !!env.ETI_EXECUTION_LOG
    && !killSwitch;
  const autopilotEnabled = env.ETI_AGENT_AUTOPILOT_ENABLED === "true";
  const autopilotLiveRequested = env.ETI_AGENT_AUTOPILOT_EXECUTION_MODE === "bitget_live";
  const autopilotDemoRequested = env.ETI_AGENT_AUTOPILOT_EXECUTION_MODE === "bitget_demo";
  const bitgetDemoCredentialsConfigured = !!(env.BITGET_DEMO_API_KEY && env.BITGET_DEMO_API_SECRET && env.BITGET_DEMO_API_PASSPHRASE);
  const bitgetDemoReady = autopilotEnabled && autopilotDemoRequested && env.ETI_BITGET_DEMO_ENABLED === "true" && env.ETI_BITGET_DEMO_EGRESS_VERIFIED === "true" && bitgetDemoCredentialsConfigured && !!env.ETI_AGENT_DB && !!env.ETI_EXECUTION_LOG && !killSwitch;
  const autopilotLiveReady = autopilotEnabled && autopilotLiveRequested && bitgetGatewayConfigured && !!env.ETI_AGENT_DB && !!env.ETI_EXECUTION_LOG && !killSwitch;
  const oandaCredentialsConfigured = !!(env.OANDA_API_TOKEN && env.OANDA_ACCOUNT_ID);
  const oandaLiveAvailable = env.OANDA_LIVE_ENABLED === "true" && env.OANDA_EGRESS_VERIFIED === "true" && env.OANDA_ENVIRONMENT !== "practice" && oandaCredentialsConfigured && !!env.ETI_EXECUTION_LOG && !killSwitch;
  const marketProviderOrder = String(env.MARKET_PROVIDER_ORDER || "bybit")
    .split(",").map((value) => value.trim().toLowerCase()).filter(Boolean);

  return {
    schema: "eti.agent.runtime/1",
    generatedAt: new Date().toISOString(),
    orchestration: {
      status: "available",
      agentCount: AGENT_ROSTER.length,
      decisionModel: "deterministic_specialist_modules",
      llmEnabled: false,
      externalModelCalls: false,
      note: "Only the six registered Gold/GBP/EUR agents may submit orders. Internal evidence modules are deterministic analysis components, not additional traders; no LLM provider, SDK, prompt runtime or external model inference is used.",
    },
    agents: AGENT_ROSTER.map((agent) => ({
      id: agent.id,
      name: agent.name,
      status: "registered",
      mode: "deterministic",
      mandate: agent.mandate,
      externalDataRequired: agent.externalDataRequired,
    })),
    persistence: {
      durableD1: !!env.ETI_AGENT_DB,
      executionKv: !!env.ETI_EXECUTION_LOG,
    },
    marketData: {
      workerProviderOrder: marketProviderOrder,
      bitgetPublicTransport: "browser_direct_uta_v3_v2_demo_and_sbe_websockets",
      bitgetPrivateWebSocket: "worker_relay_uta_v3_demo_and_classic_v2",
      bitgetWebSocketMatrix: { productionUtaV3: true, productionUtaSbePublic: true, demoUtaV3: true, productionClassicV2: true, demoClassicV2: false },
      bitgetServerSideScheduledAnalysis: true,
      note: "Scheduled scalp and intraday analysis uses the Bitget perpetual-futures REST market feed. Public WebSocket transports and authenticated private account/order routes remain Worker-gated; this reports implemented transports, not a promise that credentials or exchange connectivity are available.",
    },
    autopilot: {
      enabled: autopilotEnabled,
      executionModeRequested: autopilotDemoRequested ? "bitget_demo" : autopilotLiveRequested ? "bitget_live" : "internal_paper",
      mode: autopilotDemoRequested ? "bitget_demo" : autopilotLiveRequested ? "bitget_live" : "internal_paper_only",
      liveOrdersAllowed: autopilotDemoRequested ? bitgetDemoReady : autopilotLiveReady,
      blockers: [
        ...(!autopilotEnabled ? ["autopilot_disabled"] : []),
        ...(killSwitch ? ["kill_switch_active"] : []),
        ...(!env.ETI_EXECUTION_LOG ? ["execution_audit_log_missing"] : []),
        ...(!env.ETI_AGENT_DB ? ["agent_audit_database_missing"] : []),
        ...(!env.ETI_PORTFOLIO_DB && !env.ETI_EXECUTION_LOG ? ["portfolio_storage_missing"] : []),
        ...(autopilotDemoRequested && !bitgetDemoReady ? ["bitget_demo_gates_not_ready"] : []),
        ...(autopilotLiveRequested && !autopilotLiveReady ? ["bitget_live_gates_not_ready"] : []),
      ],
    },
    bitget: {
      credentialsConfigured: bitgetCredentialsConfigured,
      demoCredentialsConfigured: bitgetDemoCredentialsConfigured,
      demoEnabled: env.ETI_BITGET_DEMO_ENABLED === "true",
      demoEgressVerified: env.ETI_BITGET_DEMO_EGRESS_VERIFIED === "true",
      demoAutopilotReady: bitgetDemoReady,
      liveEnabled: env.ETI_BITGET_LIVE_ENABLED === "true",
      workerEgressVerified: env.ETI_BITGET_EGRESS_VERIFIED === "true",
      gatewayPreflightReady: bitgetGatewayConfigured,
      agentCouncilExecutionIntegrated: true,
      agentCouncilExecutionStatus: autopilotLiveReady ? "gated_live_ready" : "integrated_fail_closed",
      liveOrdersAllowedFromAgentAutopilot: autopilotLiveReady,
      blockers: [
        ...(env.ETI_BITGET_LIVE_ENABLED !== "true" ? ["bitget_live_disabled"] : []),
        ...(env.ETI_BITGET_EGRESS_VERIFIED !== "true" ? ["bitget_worker_egress_unverified"] : []),
        ...(!bitgetCredentialsConfigured ? ["bitget_credentials_missing"] : []),
        ...(!env.ETI_EXECUTION_LOG ? ["execution_audit_log_missing"] : []),
        ...(killSwitch ? ["kill_switch_active"] : []),
        ...(!autopilotLiveReady ? ["agent_autopilot_live_gate_not_ready"] : []),
      ],
    },
    oanda: {
      credentialsConfigured: oandaCredentialsConfigured,
      liveEnabled: env.OANDA_LIVE_ENABLED === "true",
      workerEgressVerified: env.OANDA_EGRESS_VERIFIED === "true",
      environment: env.OANDA_ENVIRONMENT || "live",
      liveAvailable: oandaLiveAvailable,
      instrumentScope: "account-listed USD-quoted FX/CFDs only",
    },
    safety: {
      riskManagerVetoIsBinding: true,
      killSwitchActive: killSwitch,
      missingMarketOrAccountDataFailsClosed: true,
      noAutomaticCredentialOrRiskLimitChanges: true,
    },
  };
}
