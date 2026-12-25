/**
 * Signed Bitget calls leave through the same region-placed gateway as public market data.
 * One interceptor covers every call site (reads, order placement, closes, TPSL), so none can bypass it.
 * Bitget refuses Cloudflare's outbound addresses (they appear as US), so when an external relay in a permitted
 * country is configured (ETI_MARKET_GATEWAY_URL + ETI_MARKET_GATEWAY_TOKEN) signed calls go through it instead.
 */
export interface EgressEnv {
  MARKET_DATA_GATEWAY?: { fetch(request: Request): Promise<Response> };
  ETI_EXECUTION_TOKEN?: string;
  ETI_MARKET_GATEWAY_URL?: string;
  ETI_MARKET_GATEWAY_TOKEN?: string;
}

/** The relay only ever receives its own token, over HTTPS. */
function externalRelay(env: EgressEnv): { url: string; token: string } | null {
  const url = env.ETI_MARKET_GATEWAY_URL, token = env.ETI_MARKET_GATEWAY_TOKEN;
  return url && token && url.startsWith("https://") ? { url, token } : null;
}

const HOSTS: Record<string, string> = { "api.bitget.com": "api", "capi.bitget.com": "capi" };
const FORWARD = ["access-key", "access-sign", "access-timestamp", "access-passphrase", "content-type", "locale"];

export function bitgetEgress(env: EgressEnv, direct: typeof fetch): typeof fetch {
  return async (input, init) => {
    const relay = externalRelay(env), binding = env.MARKET_DATA_GATEWAY, token = env.ETI_EXECUTION_TOKEN;
    if (!relay && (!binding || !token)) return direct(input, init);
    const url = new URL(input instanceof Request ? input.url : String(input));
    const upstream = url.protocol === "https:" ? HOSTS[url.hostname] : undefined;
    const source = new Headers(init?.headers ?? (input instanceof Request ? input.headers : undefined));
    // Signed calls, plus the server clock they are signed against. Public market data already has its own route.
    if (!upstream || !(source.has("access-key") || url.pathname === "/api/v2/public/time")) return direct(input, init);

    const headers = new Headers({ "x-eti-market-gateway-auth": relay ? relay.token : token!, "x-eti-market-upstream": upstream });
    for (const name of FORWARD) { const value = source.get(name); if (value) headers.set(name, value); }
    const method = (init?.method ?? (input instanceof Request ? input.method : "GET")).toUpperCase();
    const origin = relay ? relay.url : "https://market-gateway.internal";
    const request = new Request(new URL("/private" + url.pathname + url.search, origin), {
      method, headers, body: method === "GET" ? undefined : init?.body, signal: init?.signal,
    });
    let response: Response;
    try { response = relay ? await direct(request) : await binding!.fetch(request); }
    catch (error) {
      // A write may already have reached Bitget, so it is never sent a second time.
      if (method !== "GET") throw error;
      return direct(input, init);
    }
    // Without the marker the gateway refused before contacting Bitget, so sending directly cannot duplicate anything.
    if (response.headers.get("x-eti-market-gateway")) return response;
    // An unmarked server error from an internet relay says nothing about whether Bitget got the order.
    if (relay && method !== "GET") {
      if (response.status >= 500) throw new Error("relay_outcome_unknown");
      return response;
    }
    return direct(input, init);
  };
}

let installed = false;
/** Bindings are the same for the life of an isolate, so the interceptor is installed once. */
export function installBitgetEgress(env: EgressEnv): void {
  if (installed || !(externalRelay(env) || (env.MARKET_DATA_GATEWAY && env.ETI_EXECUTION_TOKEN))) return;
  installed = true;
  globalThis.fetch = bitgetEgress(env, globalThis.fetch.bind(globalThis));
}
