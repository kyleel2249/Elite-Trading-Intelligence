/**
 * The only enabled trading instruments: Gold, GBP/USD and EUR/USD.
 * Shared by price routing, auto-trade controls and the Worker execution gateway.
 */
export interface Instrument { symbol: string; label: string; aliases: string[]; exclusive: boolean }

export const FOREX_FUTURES: Instrument[] = [
  { symbol: "EURUSDUSDT", label: "EUR/USD", aliases: ["EURUSD", "EUR/USD"], exclusive: true },
  { symbol: "GBPUSDUSDT", label: "GBP/USD", aliases: ["GBPUSD", "GBP/USD"], exclusive: true },
];

export const COMMODITY_FUTURES: Instrument[] = [
  { symbol: "XAUUSDT", label: "Gold", aliases: ["XAU", "XAUUSD", "GOLD"], exclusive: false },
];

export const TRADING_INSTRUMENTS: Instrument[] = [...COMMODITY_FUTURES, ...FOREX_FUTURES];
export const TRADING_SYMBOLS = TRADING_INSTRUMENTS.map((i) => i.symbol);
export const ALIASES: Record<string, string> = Object.fromEntries(TRADING_INSTRUMENTS.flatMap((i) => i.aliases.map((a) => [a.replace(/[^A-Z0-9]/gi, "").toUpperCase(), i.symbol])));

export const isFxPerp = (symbol: string): boolean => symbol === "EURUSDUSDT" || symbol === "GBPUSDUSDT";
export const isCommodityPerp = (symbol: string): boolean => symbol === "XAUUSDT";
export const isAllowedTradingInstrument = (symbol: string): boolean => TRADING_SYMBOLS.includes(String(symbol).trim().toUpperCase());
export const bitgetOnly = (symbol: string, market?: string): boolean =>
  isFxPerp(symbol) || (isCommodityPerp(symbol) && market !== "futures");

/** Normalizes only Gold, GBP/USD and EUR/USD; all other symbols return null. */
export function normalizePair(input: string): string | null {
  const p = String(input).toUpperCase().replace(/[^A-Z0-9]/g, "");
  const symbol = ALIASES[p] ?? p;
  return isAllowedTradingInstrument(symbol) ? symbol : null;
}
