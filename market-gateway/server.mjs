import { createServer } from "node:http";
import { timingSafeEqual } from "node:crypto";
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

// Signed account calls. Must stay identical to worker/market-gateway.ts (checked by a test). No transfers or withdrawals.
export const PRIVATE_GET = new Set([
  "/api/v2/public/time",
  "/api/v2/spot/account/assets", "/api/v2/spot/trade/fills", "/api/v2/spot/trade/history-orders", "/api/v2/spot/trade/unfilled-orders", "/api/v2/spot/trade/orderInfo",
  "/api/v2/margin/crossed/account/assets", "/api/v2/margin/crossed/fills", "/api/v2/margin/crossed/history-orders", "/api/v2/margin/crossed/open-orders",
  "/api/v2/margin/isolated/account/assets", "/api/v2/margin/isolated/fills", "/api/v2/margin/isolated/history-orders", "/api/v2/margin/isolated/open-orders",
  "/api/v2/mix/account/accounts", "/api/v2/mix/account/account", "/api/v2/mix/order/fills", "/api/v2/mix/order/orders-history", "/api/v2/mix/order/orders-pending",
  "/api/v2/mix/order/detail", "/api/v2/mix/order/orders-plan-pending", "/api/v2/mix/position/all-position", "/api/v2/mix/position/history-position",
  "/api/v3/account/assets", "/api/v3/account/settings", "/api/v3/position/current-position", "/api/v3/position/history-position",
  "/api/v3/trade/unfilled-orders", "/api/v3/trade/history-orders", "/api/v3/trade/fills", "/api/v3/trade/order-info",
  "/api/v3/trade/unfilled-strategy-orders",
]);
export const PRIVATE_POST = new Set([
  "/api/v2/spot/trade/place-order", "/api/v2/spot/trade/cancel-order",
  "/api/v2/margin/crossed/place-order", "/api/v2/margin/isolated/place-order",
  "/api/v2/mix/account/set-margin-mode", "/api/v2/mix/account/set-leverage",
  "/api/v2/mix/order/place-order", "/api/v2/mix/order/place-tpsl-order", "/api/v2/mix/order/cancel-order",
  "/api/v2/mix/order/cancel-plan-order", "/api/v2/mix/order/close-positions",
  "/api/v3/account/set-leverage", "/api/v3/trade/place-order", "/api/v3/trade/cancel-order", "/api/v3/trade/close-positions",
  "/api/v3/trade/place-strategy-order", "/api/v3/trade/modify-strategy-order", "/api/v3/trade/cancel-strategy-order",
]);
const PRIVATE_HEADERS = ["access-key", "access-sign", "access-timestamp", "access-passphrase", "content-type", "locale"];
const MAX_BODY = 16 * 1024;

// No gateway marker on refusals: it tells the Worker that nothing was sent to Bitget.
const refuse = (error, status) => new Response(JSON.stringify({ error }), { status, headers: { "content-type": "application/json", "cache-control": "no-store" } });
const matches = (supplied, expected) => {
  const a = Buffer.from(supplied || ""), b = Buffer.from(expected);
  return a.length === b.length && timingSafeEqual(a, b);
};

/** Forwards one signed call exactly once. It never retries, so an order cannot be sent twice. */
async function relayPrivate(request, url, fetchImpl, token) {
  if (token.length < 16) return refuse("private_relay_needs_a_token", 401);
  if (!matches(request.headers.get("x-eti-market-gateway-auth"), token)) return refuse("gateway_auth_required", 401);
  const path = url.pathname.slice("/private".length);
  const allowed = request.method === "GET" ? PRIVATE_GET : request.method === "POST" ? PRIVATE_POST : null;
  if (!allowed) return refuse("method_not_allowed", 405);
  if (!allowed.has(path)) return refuse("private_path_not_allowed", 404);
  const upstream = UPSTREAMS[request.headers.get("x-eti-market-upstream")];
  if (!upstream) return refuse("invalid_upstream", 404);
  const headers = { accept: "application/json", "user-agent": "Sigmael-Market-Gateway/1.0" };
  for (const name of PRIVATE_HEADERS) { const value = request.headers.get(name); if (value) headers[name] = value; }
  const body = request.method === "POST" ? await request.text() : undefined;
  if (body && body.length > MAX_BODY) return refuse("body_too_large", 405);
  try {
    const response = await fetchImpl(upstream + path + url.search, { method: request.method, headers, body, redirect: "manual", signal: AbortSignal.timeout(12_000) });
    return new Response(await response.text(), { status: response.status, headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store", "x-eti-market-gateway": "relay" } });
  } catch {
    return json({ error: "bitget_upstream_unreachable" }, 502);
  }
}

/** Where this host's outbound requests appear to come from. */
async function egress(fetchImpl) {
  try {
    const text = await (await fetchImpl("https://www.cloudflare.com/cdn-cgi/trace", { signal: AbortSignal.timeout(4_000) })).text();
    return { colo: /^colo=([A-Z]{3})$/m.exec(text)?.[1] ?? null, country: /^loc=([A-Z]{2})$/m.exec(text)?.[1] ?? null };
  } catch {
    return { colo: null, country: null };
  }
}

const json = (body, status = 200, headers = {}) => new Response(JSON.stringify(body), {
  status,
  headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store", "x-eti-market-gateway": "railway", ...headers },
});

export function createGatewayHandler({ fetchImpl = fetch, now = Date.now, maxPerMinute = 240, token = process.env.ETI_MARKET_GATEWAY_TOKEN || "" } = {}) {
  const buckets = new Map();

  return async function handle(request) {
    const url = new URL(request.url);
    if (url.pathname === "/health") return json({ ok: true, service: "sigmael-market-gateway", portfolios: [...SYMBOLS] });
    if (url.pathname.startsWith("/private/")) return relayPrivate(request, url, fetchImpl, token);
    if (request.method !== "GET") return json({ error: "method_not_allowed" }, 405);
    if (url.pathname === "/egress") {
      if (token && !matches(request.headers.get("x-eti-market-gateway-auth"), token)) return refuse("gateway_auth_required", 401);
      return json(await egress(fetchImpl));
    }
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
  const chunks = [];
  let size = 0;
  if (incoming.method === "POST") {
    for await (const chunk of incoming) {
      size += chunk.length;
      if (size > MAX_BODY) { outgoing.writeHead(413); outgoing.end(); return; }
      chunks.push(chunk);
    }
  }
  const request = new Request("http://" + (incoming.headers.host || "localhost") + (incoming.url || "/"), {
    method: incoming.method || "GET",
    headers,
    body: incoming.method === "POST" ? Buffer.concat(chunks) : undefined,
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
