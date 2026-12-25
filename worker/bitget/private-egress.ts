/**
 * Signed Bitget calls leave through the same region-placed gateway as public market data.
 * One interceptor covers every call site (reads, order placement, closes, TPSL), so none can bypass it.
 * No external relay (Railway or other) is involved.
 */
export interface EgressEnv {
  MARKET_DATA_GATEWAY?: { fetch(request: Request): Promise<Response> };
  ETI_EXECUTION_TOKEN?: string;
}

const HOSTS: Record<string, string> = { "api.bitget.com": "api", "capi.bitget.com": "capi" };
const FORWARD = ["access-key", "access-sign", "access-timestamp", "access-passphrase", "content-type", "locale"];

export function bitgetEgress(env: EgressEnv, direct: typeof fetch): typeof fetch {
  return async (input, init) => {
    const binding = env.MARKET_DATA_GATEWAY, token = env.ETI_EXECUTION_TOKEN;
    if (!binding || !token) return direct(input, init);
    const url = new URL(input instanceof Request ? input.url : String(input));
    const upstream = url.protocol === "https:" ? HOSTS[url.hostname] : undefined;
    const source = new Headers(init?.headers ?? (input instanceof Request ? input.headers : undefined));
    // Signed calls, plus the server clock they are signed against. Public market data already has its own route.
    if (!upstream || !(source.has("access-key") || url.pathname === "/api/v2/public/time")) return direct(input, init);

    const headers = new Headers({ "x-eti-market-gateway-auth": token, "x-eti-market-upstream": upstream });
    for (const name of FORWARD) { const value = source.get(name); if (value) headers.set(name, value); }
    const method = (init?.method ?? (input instanceof Request ? input.method : "GET")).toUpperCase();
    const request = new Request("https://market-gateway.internal/private" + url.pathname + url.search, {
      method, headers, body: method === "GET" ? undefined : init?.body, signal: init?.signal,
    });
    let response: Response;
    try { response = await binding.fetch(request); }
    catch (error) {
      // A write may already have reached Bitget, so it is never sent a second time.
      if (method !== "GET") throw error;
      return direct(input, init);
    }
    // Without the marker the gateway refused before contacting Bitget, so sending directly cannot duplicate anything.
    return response.headers.get("x-eti-market-gateway") ? response : direct(input, init);
  };
}

let installed = false;
/** Bindings are the same for the life of an isolate, so the interceptor is installed once. */
export function installBitgetEgress(env: EgressEnv): void {
  if (installed || !env.MARKET_DATA_GATEWAY || !env.ETI_EXECUTION_TOKEN) return;
  installed = true;
  globalThis.fetch = bitgetEgress(env, globalThis.fetch.bind(globalThis));
}
