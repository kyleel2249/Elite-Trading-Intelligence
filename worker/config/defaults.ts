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
  "ETI_EDGE": "native",
  "ETI_EVENT_FEED_URL": "https://finnhub.io/api/v1/calendar/economic",
  "ETI_FX_CANDLES_URL": "https://api.twelvedata.com/time_series",
  "ETI_KILL_SWITCH": "false",
  "ETI_AGENT_AUTOPILOT_ENABLED": "true",
  "ETI_AGENT_AUTOPILOT_SCALP_INTERVAL": "1m",
  "ETI_AGENT_AUTOPILOT_DAY_INTERVAL": "15m",
  "ETI_AGENT_AUTOPILOT_EXECUTION_MODE": "bitget_live",
  "ETI_AGENT_AUTOPILOT_BITGET_MARKET": "usdt-futures",
  "ETI_AGENT_AUTOPILOT_LEVERAGE": "1",
  "ETI_AGENT_AUTOPILOT_MARGIN_MODE": "isolated",
  "OANDA_ENVIRONMENT": "live",
  "OANDA_LIVE_ENABLED": "false",
  "ETI_OPEN_TRADING": "true",
  "OANDA_EGRESS_VERIFIED": "false",
  "ETI_OANDA_MAX_UNITS": "100000",
  "ETI_AGENT_AUTOPILOT_CONFIG": "{\"symbols\":\"BTCUSDT,ETHUSDT,SOLUSDT\",\"interval\":\"15m\",\"maxPerCycle\":2,\"minConfidence\":0.65,\"minAgreement\":0.65,\"maxPositions\":3,\"strategies\":\"scalp,intraday,swing,position\",\"minStrategyAgreement\":3,\"minOmniConfidence\":60}",
  "ETI_PAPER_SYMBOLS": "ALL",
  "ETI_PAPER_STRATEGY": "intraday",
  "ETI_PAPER_AUTOEXECUTE": "true",
  "ETI_AUTO_ROLLBACK": "true",
  "ETI_UNIVERSE_ENABLED": "true",
  "ETI_UNIVERSE_STRATEGY": "intraday",
  "ETI_UNIVERSE_MAX_SYMBOLS": "300",
  "ETI_UNIVERSE_MIN_QUOTE_VOLUME": "1000000",
  "ETI_UNIVERSE_MAX_SPREAD_BPS": "50",
  "ETI_UNIVERSE_BATCH": "3",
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
