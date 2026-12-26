// Twelve Data spot candles for the Oracle and Meridian analysts. The key stays on the Worker.
const PAIRS: Record<string, string> = { XAUUSDT: "XAU/USD", GBPUSDUSDT: "GBP/USD", EURUSDUSDT: "EUR/USD" };
const TTL_MS = 600_000; // one batch costs 3 credits; this keeps a day under the 800-credit free allowance per isolate

export type SpotBar = [number, number, number, number, number];
export interface SpotReply { bars: Record<string, SpotBar[]>; errors: Record<string, string> }

let cached: { at: number; value: Promise<SpotReply> } | null = null;

export function parseBatch(body: any): SpotReply {
  const out: SpotReply = { bars: {}, errors: {} };
  for (const [symbol, pair] of Object.entries(PAIRS)) {
    const item = body?.[pair];
    const rows: SpotBar[] = (Array.isArray(item?.values) ? item.values : [])
      .map((v: any): SpotBar => [Date.parse(`${String(v.datetime).replace(" ", "T")}Z`), Number(v.open), Number(v.high), Number(v.low), Number(v.close)])
      .filter((r: SpotBar) => r.every(Number.isFinite))
      .sort((a: SpotBar, b: SpotBar) => a[0] - b[0]);
    if (rows.length) out.bars[symbol] = rows;
    else out.errors[symbol] = String(item?.message ?? body?.message ?? "no candles returned").slice(0, 160);
  }
  return out;
}

export async function spotCandles(key: string | undefined, fetcher: typeof fetch = fetch, now = Date.now()): Promise<SpotReply> {
  if (!key) throw new Error("TWELVEDATA_API_KEY is not set on the Worker");
  if (!cached || now - cached.at >= TTL_MS) {
    const url = `https://api.twelvedata.com/time_series?symbol=${Object.values(PAIRS).join(",")}&interval=15min&outputsize=60&timezone=UTC&apikey=${encodeURIComponent(key)}`;
    // Failures are cached too, so a rate limit is not hammered.
    cached = { at: now, value: fetcher(url, { signal: AbortSignal.timeout(8000) }).then(async (r) => parseBatch(await r.json()))
      .catch(() => ({ bars: {}, errors: { all: "Twelve Data is unreachable" } })) };
  }
  return cached.value;
}

export function resetSpotCache(): void { cached = null; }
