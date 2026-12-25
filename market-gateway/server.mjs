import { createServer } from "node:http";
import { pathToFileURL } from "node:url";

const SYMBOLS = new Set(["XAUUSDT", "GBPUSDUSDT", "EURUSDUSDT"]);
const PATHS = new Set([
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
const UPSTREAMS = { api: "https://api.bitget.com", capi: "https://capi.bitget.com" };

const json = (body, status = 200, headers = {}) => new Response(JSON.stringify(body), {
  status,
  headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store", "x-eti-market-gateway": "railway", ...headers },
});

export function createGatewayHandler({ fetchImpl = fetch, now = Date.now, maxPerMinute = 240, token = process.env.ETI_MARKET_GATEWAY_TOKEN || "" } = {}) {
  const buckets = new Map();

  return async function handle(request) {
    const url = new URL(request.url);
    if (url.pathname === "/health") return json({ ok: true, service: "sigmael-market-gateway", portfolios: [...SYMBOLS] });
    if (request.method !== "GET") return json({ error: "method_not_allowed" }, 405);
    if (!url.pathname.startsWith("/proxy/")) return json({ error: "not_found" }, 404);

    if (token && request.headers.get("x-eti-market-gateway-auth") !== token) {
      return json({ error: "gateway_auth_required" }, 401);
    }

    const path = url.pathname.slice("/proxy".length);
    if (!PATHS.has(path)) return json({ error: "market_path_not_allowed" }, 404);
    const symbol = (url.searchParams.get("symbol") || "").toUpperCase();
    if (!SYMBOLS.has(symbol)) return json({ error: "portfolio_symbol_not_allowed" }, 403);

    if (path.startsWith("/api/v3/") && url.searchParams.get("category") !== "USDT-FUTURES") {
      return json({ error: "market_category_not_allowed" }, 403);
    }
    if (path.startsWith("/api/v2/mix/") && (url.searchParams.get("productType") || "").toUpperCase() !== "USDT-FUTURES") {
      return json({ error: "market_product_not_allowed" }, 403);
    }

    const client = request.headers.get("cf-connecting-ip") ||
      (request.headers.get("x-forwarded-for") || "").split(",")[0].trim() ||
      "shared-worker-egress";
    const minute = Math.floor(now() / 60_000);
    const key = client + ":" + minute;
    const count = (buckets.get(key) || 0) + 1;
    buckets.set(key, count);
    for (const existing of buckets.keys()) if (!existing.endsWith(":" + minute)) buckets.delete(existing);
    if (count > maxPerMinute) return json({ error: "market_gateway_rate_limited" }, 429, { "retry-after": "60" });

    const preferred = request.headers.get("x-eti-market-upstream") === "capi" ? "capi" : "api";
    const order = preferred === "api" ? ["api", "capi"] : ["capi", "api"];
    const headers = { accept: "application/json", "user-agent": "Sigmael-Market-Gateway/1.0" };
    let lastStatus = 502;
    let lastBody = JSON.stringify({ error: "bitget_upstream_unavailable" });

    for (const upstream of order) {
      try {
        const response = await fetchImpl(UPSTREAMS[upstream] + path + url.search, {
          method: "GET",
          headers,
          signal: AbortSignal.timeout(10_000),
        });
        const body = await response.text();
        const parsed = (() => { try { return JSON.parse(body); } catch { return null; } })();
        if (response.ok && parsed?.code === "00000") {
          return new Response(body, {
            status: 200,
            headers: {
              "content-type": "application/json; charset=utf-8",
              "cache-control": "no-store",
              "x-eti-market-gateway": "railway",
              "x-eti-upstream-host": new URL(UPSTREAMS[upstream]).host,
            },
          });
        }
        lastStatus = response.status || 502;
        lastBody = body || JSON.stringify({ error: "empty_bitget_response" });
      } catch (error) {
        lastStatus = 502;
        lastBody = JSON.stringify({ error: "bitget_upstream_unavailable", reason: error instanceof Error ? error.name : "network_error" });
      }
    }

    return new Response(lastBody, {
      status: lastStatus >= 400 && lastStatus < 600 ? lastStatus : 502,
      headers: {
        "content-type": "application/json; charset=utf-8",
        "cache-control": "no-store",
        "x-eti-market-gateway": "railway",
      },
    });
  };
}

const handler = createGatewayHandler();
const server = createServer(async (incoming, outgoing) => {
  const headers = new Headers();
  for (const [key, value] of Object.entries(incoming.headers)) {
    if (typeof value === "string") headers.set(key, value);
  }
  const request = new Request("http://" + (incoming.headers.host || "localhost") + (incoming.url || "/"), {
    method: incoming.method || "GET",
    headers,
  });
  try {
    const response = await handler(request);
    outgoing.writeHead(response.status, Object.fromEntries(response.headers.entries()));
    outgoing.end(Buffer.from(await response.arrayBuffer()));
  } catch {
    outgoing.writeHead(500, { "content-type": "application/json" });
    outgoing.end(JSON.stringify({ error: "gateway_internal_error" }));
  }
});
if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  server.listen(Number(process.env.PORT || 8080), "0.0.0.0");
}
