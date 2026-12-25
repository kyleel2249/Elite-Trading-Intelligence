/** Fixed trading universe and the six dedicated portfolio agents. */
export const TRADING_PORTFOLIOS = [
  { id: "gold", label: "Gold", symbol: "XAUUSDT", strategy: "intraday", dayAgent: "gold_day_long", scalpAgent: "gold_scalper_short" },
  { id: "gbp", label: "GBP", symbol: "GBPUSDUSDT", strategy: "swing", dayAgent: "gbp_day_long", scalpAgent: "gbp_scalper_short" },
  { id: "eur", label: "EUR", symbol: "EURUSDUSDT", strategy: "position", dayAgent: "eur_day_long", scalpAgent: "eur_scalper_short" },
] as const;

export type PortfolioSymbol = (typeof TRADING_PORTFOLIOS)[number]["symbol"];
export type TradingStyle = "scalping" | "day_trading";
export const TRADING_SYMBOLS: readonly PortfolioSymbol[] = TRADING_PORTFOLIOS.map((p) => p.symbol);
export const ACTIVE_TRADING_AGENT_IDS = TRADING_PORTFOLIOS.flatMap((p) => [p.dayAgent, p.scalpAgent]);

export function portfolioForSymbol(symbol: string) {
  return TRADING_PORTFOLIOS.find((p) => p.symbol === String(symbol).trim().toUpperCase()) ?? null;
}
export function isAllowedPortfolioSymbol(symbol: string): symbol is PortfolioSymbol {
  return portfolioForSymbol(symbol) !== null;
}
export function tradingAssignment(symbol: string, style: TradingStyle) {
  const portfolio = portfolioForSymbol(symbol);
  if (!portfolio) return null;
  return {
    portfolioId: portfolio.id,
    portfolioLabel: portfolio.label,
    symbol: portfolio.symbol,
    strategy: portfolio.strategy,
    agentId: style === "day_trading" ? portfolio.dayAgent : portfolio.scalpAgent,
    role: style === "day_trading" ? "day_trader" as const : "scalper" as const,
    side: style === "day_trading" ? "BUY" as const : "SELL" as const,
    interval: style === "day_trading" ? "15m" : "1m",
  };
}

export function tradingAssignmentByAgentId(agentId: string) {
  for (const portfolio of TRADING_PORTFOLIOS) {
    const day = tradingAssignment(portfolio.symbol, "day_trading");
    if (day?.agentId === agentId) return day;
    const scalp = tradingAssignment(portfolio.symbol, "scalping");
    if (scalp?.agentId === agentId) return scalp;
  }
  return null;
}
