/** Per-contract leverage and size limits, read from Bitget's public contract list so the app always matches the exchange. */
export interface ContractLimits {
  symbol: string; minLever: number; maxLever: number; marginModes: ["isolated", "crossed"];
  minTradeNum: number; minTradeUSDT: number;
}

const TTL = 5 * 60_000;
const cache = new Map<string, { at: number; value: ContractLimits }>();

export async function bitgetLimits(symbol: string, productType = "USDT-FUTURES", fetchImpl: typeof fetch = fetch): Promise<ContractLimits | null> {
  const key = productType + ":" + symbol, hit = cache.get(key);
  if (hit && Date.now() - hit.at < TTL) return hit.value;
  try {
    const url = "https://api.bitget.com/api/v2/mix/market/contracts?productType=" + productType.toLowerCase() + "&symbol=" + encodeURIComponent(symbol);
    const res = await fetchImpl(url, { signal: AbortSignal.timeout(8000) });
    const json: any = await res.json();
    const row = json?.code === "00000" && Array.isArray(json.data) ? json.data.find((r: any) => r?.symbol === symbol) : null;
    const maxLever = Number(row?.maxLever);
    if (!(maxLever >= 1)) return null;
    const value: ContractLimits = {
      symbol, minLever: Math.max(1, Number(row.minLever) || 1), maxLever, marginModes: ["isolated", "crossed"],
      minTradeNum: Number(row.minTradeNum) || 0, minTradeUSDT: Number(row.minTradeUSDT) || 0,
    };
    cache.set(key, { at: Date.now(), value });
    return value;
  } catch { return null; }
}

/** Fits a wanted leverage into the contract's range. Unknown limits leave it unchanged: Bitget then accepts or rejects it. */
export const clampLeverage = (wanted: number, limits: ContractLimits | null): number =>
  limits ? Math.min(limits.maxLever, Math.max(limits.minLever, wanted)) : wanted;
