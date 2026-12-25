/**
 * Request-scoped market data supplied by the phone. Bitget refuses Cloudflare's addresses, so the phone fetches the
 * public responses and the unchanged agent gates read them from here. Scoped with AsyncLocalStorage, so one
 * request's data is never visible to another.
 */
import { AsyncLocalStorage } from "node:async_hooks";

export interface PhoneFeed { responses: Record<string, string>; missing: Set<string> }

export const phoneFeed = new AsyncLocalStorage<PhoneFeed>();

/** Public market reads only. No contract lists (they are cached across requests) and nothing signed. */
export const FEED_PATH = /^\/api\/(v3\/market\/(candles|tickers|orderbook|fills)|v2\/(mix|spot)\/market\/(candles|history-candles|ticker|tickers|merge-depth|orderbook|fills))\?[A-Za-z0-9=&_.%-]{1,300}$/;

/** The phone's copy of a Bitget response, or null when this request is not running on a phone feed. */
export function fromPhoneFeed(source: string): Response | null {
  const feed = phoneFeed.getStore();
  if (!feed) return null;
  let url: URL;
  try { url = new URL(source); } catch { return null; }
  if (url.hostname !== "api.bitget.com" && url.hostname !== "capi.bitget.com") return null;
  const key = url.pathname + url.search;
  if (!FEED_PATH.test(key)) return null;
  const body = feed.responses[key];
  if (body === undefined) {
    feed.missing.add(key);
    return new Response('{"error":"awaiting_phone_data"}', { status: 404, headers: { "content-type": "application/json" } });
  }
  return new Response(body, { status: 200, headers: { "content-type": "application/json", "x-eti-upstream-host": "phone" } });
}
