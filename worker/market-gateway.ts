import { TRADING_SYMBOLS } from "./agents/portfolio-config.ts";

export interface MarketGatewayEnv { ETI_EXECUTION_TOKEN?: string; }

const UPSTREAMS = {
  api: "https://api.bitget.com",
  capi: "https://capi.bitget.com",
} as const;
const ALLOWED_PATHS = new Set([
  "/api/v3/market/candles",
  "/api/v3/market/tickers",
  "/api/v3/market/orderbook",
  "/api/v3/market/fills",
  "/api/v2/mix/market/candles",
  "/api/v2/mix/market/history-candles",
  "/api/v2/mix/market/ticker",
  "/api/v2/mix/market/merge-depth",
  "/api/v2/mix/market/fills",
  "/api/v2/spot/market/candles",
  "/api/v2/spot/market/tickers",
  "/api/v2/spot/market/orderbook",
  "/api/v2/spot/market/fills",
]);
const UA = "Mozilla/5.0 (compatible; Sigmael-Market-Gateway/1.0)";

function reject(error: string, status = 403): Response {
  return new Response(JSON.stringify({ error }), {
    status,
    headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" },
  });
}

/** Private service-binding-only relay. It cannot proxy arbitrary hosts, paths, or instruments. */
export async function handleMarketGatewayRequest(request: Request, fetchImpl: typeof fetch = fetch, env: MarketGatewayEnv = {}): Promise<Response> {
  const expected = env.ETI_EXECUTION_TOKEN ?? "";
  const supplied = request.headers.get("x-eti-market-gateway-auth") ?? "";
  if (!expected || !supplied || expected.length !== supplied.length) return reject("gateway_auth_required", 401);
  let mismatch = 0;
  for (let i = 0; i < expected.length; i++) mismatch |= expected.charCodeAt(i) ^ supplied.charCodeAt(i);
  if (mismatch !== 0) return reject("gateway_auth_required", 401);
  if (request.method !== "GET") return reject("method_not_allowed", 405);
  const incoming = new URL(request.url);
  if (!incoming.pathname.startsWith("/proxy/")) return reject("not_found", 404);
  const path = incoming.pathname.slice("/proxy".length);
  if (!ALLOWED_PATHS.has(path)) return reject("market_path_not_allowed", 404);

  const upstreamKey = request.headers.get("x-eti-market-upstream");
  if (upstreamKey !== "api" && upstreamKey !== "capi") return reject("invalid_upstream");
  const symbol = (incoming.searchParams.get("symbol") || "").toUpperCase();
  if (!TRADING_SYMBOLS.includes(symbol as (typeof TRADING_SYMBOLS)[number])) return reject("portfolio_symbol_not_allowed");
  const isSpotV2 = path.startsWith("/api/v2/spot/");
  const product = path.startsWith("/api/v3/")
    ? incoming.searchParams.get("category")
    : incoming.searchParams.get("productType");
  if (isSpotV2 ? product !== null : product !== "USDT-FUTURES") return reject("market_category_not_allowed");

  const target = new URL(path + incoming.search, UPSTREAMS[upstreamKey]);
  const headers = new Headers(request.headers);
  headers.delete("x-eti-market-upstream");
  headers.delete("x-eti-market-gateway-auth");
  headers.delete("origin");
  headers.delete("referer");
  headers.set("accept", "application/json");
  headers.set("user-agent", UA);
  try {
    const upstream = await fetchImpl(target, {
      method: "GET",
      headers,
      signal: AbortSignal.timeout(12_000),
      cf: { cacheTtl: 0 },
    } as RequestInit);
    const responseHeaders = new Headers(upstream.headers);
    responseHeaders.set("cache-control", "no-store");
    responseHeaders.set("x-eti-market-gateway", "sigmael-market-gateway");
    responseHeaders.set("x-eti-upstream-host", new URL(UPSTREAMS[upstreamKey]).host);
    return new Response(upstream.body, { status: upstream.status, statusText: upstream.statusText, headers: responseHeaders });
  } catch (error) {
    return new Response(JSON.stringify({
      error: "market_upstream_unreachable",
      upstream: new URL(UPSTREAMS[upstreamKey]).host,
      cause: error instanceof Error ? error.name : "unknown",
    }), {
      status: 502,
      headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store", "x-eti-market-gateway": "sigmael-market-gateway" },
    });
  }
}

export default {
  fetch(request: Request, env: MarketGatewayEnv): Promise<Response> {
    return handleMarketGatewayRequest(request, fetch, env);
  },
};
