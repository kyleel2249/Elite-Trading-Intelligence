/**
 * Bitget USDT-margined forex and commodity perpetual futures, and the names people type for them.
 * Shared by price routing, the saved auto-trade switch and the trade page. The Android copy is in TradeDesk.kt.
 */
export const FX_CODES = "EUR|GBP|USD|JPY|AUD|NZD|CAD|CHF|SGD|HKD|CNH|SEK|NOK|MXN|ZAR|TRY|PLN|BRL";
const FX_PERP = new RegExp("^(" + FX_CODES + ")(?!\\1)(" + FX_CODES + ")USDT$");

export interface Instrument { symbol: string; label: string; aliases: string[]; /** true: priced from Bitget futures even on a spot request. */ exclusive: boolean }

export const FOREX_FUTURES: Instrument[] = [["EURUSD", "EUR/USD"], ["GBPUSD", "GBP/USD"], ["USDJPY", "USD/JPY"], ["USDBRL", "USD/BRL"]]
  .map(([pair, label]) => ({ symbol: pair + "USDT", label, aliases: [pair], exclusive: true }));

const commodity = (symbol: string, label: string, aliases: string[], exclusive: boolean): Instrument => ({ symbol, label, aliases, exclusive });
export const COMMODITY_FUTURES: Instrument[] = [
  commodity("XAUUSDT", "Gold", ["XAU", "XAUUSD", "GOLD"], false),
  commodity("XAGUSDT", "Silver", ["XAG", "XAGUSD", "SILVER"], false),
  commodity("XPTUSDT", "Platinum", ["XPT", "XPTUSD", "PLATINUM"], false),
  commodity("XPDUSDT", "Palladium", ["XPD", "XPDUSD", "PALLADIUM"], false),
  commodity("COPPERUSDT", "Copper", ["COPPER", "XCU", "XCUUSD", "HG"], true),
  commodity("CLUSDT", "WTI crude", ["CL", "WTI", "USOIL", "CRUDE", "OIL"], true),
  commodity("BZUSDT", "Brent crude", ["BZ", "BRENT", "UKOIL"], true),
  commodity("NATGASUSDT", "Natural gas", ["NATGAS", "NG", "NGAS", "GAS"], true),
];

export const ALIASES: Record<string, string> = Object.fromEntries([...FOREX_FUTURES, ...COMMODITY_FUTURES].flatMap((i) => i.aliases.map((a) => [a, i.symbol])));

export const isFxPerp = (symbol: string): boolean => FX_PERP.test(symbol);
export const isCommodityPerp = (symbol: string): boolean => COMMODITY_FUTURES.some((i) => i.symbol === symbol);
/** Metals also trade on other venues' futures, so an explicit futures request keeps its chosen venue. */
export const bitgetOnly = (symbol: string, market?: string): boolean =>
  isFxPerp(symbol) || COMMODITY_FUTURES.some((i) => i.symbol === symbol && (i.exclusive || market !== "futures"));

/** "eur/usd", "XAUUSD", "CL" or "btc-usdt" to the contract symbol, or null when it cannot be one. */
export function normalizePair(input: string): string | null {
  let p = String(input).toUpperCase().replace(/[^A-Z0-9]/g, "");
  if (Object.prototype.hasOwnProperty.call(ALIASES, p)) p = ALIASES[p];
  else if (isFxPerp(p + "USDT")) p += "USDT";
  return /^[A-Z0-9]{5,20}$/.test(p) ? p : null;
}
