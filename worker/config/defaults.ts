/**
 * Version-controlled, non-secret Worker settings.
 *
 * Workers Free allows 64 variables and secrets per Worker, so these are NOT declared as wrangler `vars`.
 * They are merged under the real bindings at runtime: a Cloudflare dashboard variable or secret with the
 * same name always wins, which is how to override one (for example ETI_KILL_SWITCH=true) without a deploy.
 * Never put a key, token or secret here.
 */
export const DEFAULT_VARS: Readonly<Record<string, string>> = Object.freeze({
  "APP_ENV": "production",
  "BITGET_REGION": "sa-east-1",
  "BITGET_BASE_URL": "https://api.bitget.com",
  "BITGET_ACCOUNT_MODE": "uta",
  // Demo futures simulation: Bitget prices and standard USDT-M fees.
  "ETI_PAPER_VENUE": "bitget",
  "ETI_PERP_FEE_TAKER_BPS": "6",
  "ETI_PERP_FEE_MAKER_BPS": "2",
  "ETI_EDGE": "native",
  "ETI_EVENT_FEED_URL": "https://finnhub.io/api/v1/calendar/economic",
  "ETI_FX_CANDLES_URL": "https://api.twelvedata.com/time_series",
  "ETI_KILL_SWITCH": "false",
  "ETI_AGENT_AUTOPILOT_ENABLED": "false",
  "ETI_AGENT_AUTOPILOT_EXECUTION_MODE": "internal_paper",
  "ETI_AGENT_AUTOPILOT_LEVERAGE": "1",
  "ETI_AGENT_AUTOPILOT_MARGIN_MODE": "isolated",
  "OANDA_ENVIRONMENT": "live",
  "OANDA_LIVE_ENABLED": "false",
  "ETI_OPEN_TRADING": "true",
  // Owner's decision: execution is open on demo and live. To close live, set a dashboard variable of the same name to "false".
  "ETI_BITGET_LIVE_ENABLED": "true",
  "ETI_BITGET_EGRESS_VERIFIED": "true",
  "OANDA_EGRESS_VERIFIED": "false",
  "ETI_OANDA_MAX_UNITS": "100000",
  "ETI_AGENT_AUTOPILOT_CONFIG": "{\"minConfidence\":0.65,\"minAgreement\":0.65,\"maxPositions\":3,\"minOmniConfidence\":60}",
  "ETI_RISK_PER_TRADE": "0.005",
  "ETI_RISK_MAX_NOTIONAL": "0.5",
  "ETI_RISK_MAX_POSITIONS": "3",
  "ETI_RISK_MAX_DAILY_LOSS": "0.02",
  "ETI_RISK_MAX_CONSECUTIVE_LOSSES": "3",
  "ETI_RISK_MIN_REWARD_RISK": "1.5",
  "ETI_RISK_MAX_LEVERAGE": "1",
  "ETI_RISK_MIN_CASH_RESERVE": "0.5",
  "ETI_RISK_MAX_DRAWDOWN": "0.1",
  "MTM_INTERVAL_SECONDS": "60",
  "MARKET_PROVIDER_ORDER": "bybit",
  "SEC_USER_AGENT": "Sigmael Auto Trade ( contact: davinatirzah@gmail.com)",
});

/** Overlay the real bindings on the defaults. Every binding that exists (even an empty string) wins. */
export function withDefaultVars<T extends object>(env: T): T {
  const merged: any = { ...DEFAULT_VARS };
  for (const [key, value] of Object.entries(env)) if (value !== undefined) merged[key] = value;
  return merged as T;
}
