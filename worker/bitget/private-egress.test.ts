import { test } from "node:test";
import assert from "node:assert/strict";
import { readdirSync, readFileSync, statSync } from "node:fs";
import { bitgetEgress } from "./private-egress.ts";
import { handleMarketGatewayRequest, PRIVATE_GET, PRIVATE_POST } from "../market-gateway.ts";

const TOKEN = "t".repeat(32);
const signed = { "ACCESS-KEY": "k", "ACCESS-SIGN": "s", "ACCESS-TIMESTAMP": "1", "ACCESS-PASSPHRASE": "p", "Content-Type": "application/json" };
const ORDER = "https://api.bitget.com/api/v2/mix/order/place-order";

function setup(upstream: (url: URL, init?: RequestInit) => Response) {
  const calls: { via: string; url: string; init?: RequestInit }[] = [];
  const gatewayUpstream = (async (url: URL, init?: RequestInit) => { calls.push({ via: "gateway", url: String(url), init }); return upstream(url, init); }) as unknown as typeof fetch;
  const direct = (async (url: any) => { calls.push({ via: "direct", url: String(url) }); return new Response("direct"); }) as unknown as typeof fetch;
  const env = { ETI_EXECUTION_TOKEN: TOKEN, MARKET_DATA_GATEWAY: { fetch: (r: Request) => handleMarketGatewayRequest(r, gatewayUpstream, { ETI_EXECUTION_TOKEN: TOKEN }) } };
  return { calls, env, fetcher: bitgetEgress(env, direct) };
}

test("a signed order goes through the gateway with its body and signature intact", async () => {
  const { calls, fetcher } = setup(() => new Response('{"code":"00000"}'));
  await fetcher(ORDER, { method: "POST", headers: signed, body: '{"symbol":"XAUUSDT"}' });
  assert.equal(calls.length, 1);
  assert.equal(calls[0].via, "gateway");
  assert.equal(calls[0].url, ORDER);
  assert.equal(calls[0].init?.body, '{"symbol":"XAUUSDT"}');
  const headers = new Headers(calls[0].init?.headers);
  assert.equal(headers.get("access-sign"), "s");
  assert.equal(headers.get("x-eti-market-gateway-auth"), null, "the execution token never reaches Bitget");
});

test("an upstream rejection or outage is returned as is and never resent", async () => {
  for (const status of [403, 502]) {
    const { calls, fetcher } = setup(() => new Response("{}", { status }));
    const response = await fetcher(ORDER, { method: "POST", headers: signed, body: "{}" });
    assert.equal(response.status, status);
    assert.equal(calls.length, 1);
  }
});

test("if the gateway refuses before forwarding, the call is sent directly once", async () => {
  const { calls, fetcher } = setup(() => new Response("{}"));
  await fetcher("https://api.bitget.com/api/v2/spot/wallet/withdrawal", { method: "POST", headers: signed, body: "{}" });
  assert.deepEqual(calls.map((c) => c.via), ["direct"], "withdrawal is not on the gateway allowlist");
});

test("a write whose gateway call throws is not resent", async () => {
  const fetcher = bitgetEgress({ ETI_EXECUTION_TOKEN: TOKEN, MARKET_DATA_GATEWAY: { fetch: async () => { throw new Error("lost"); } } }, (async () => assert.fail("resent")) as unknown as typeof fetch);
  await assert.rejects(Promise.resolve(fetcher(ORDER, { method: "POST", headers: signed, body: "{}" })), /lost/);
});

test("unsigned and non-Bitget requests are left alone", async () => {
  const { calls, fetcher } = setup(() => new Response("{}"));
  await fetcher("https://api.bitget.com/api/v2/mix/market/contracts");
  await fetcher("https://example.com/", { headers: signed });
  assert.deepEqual(calls.map((c) => c.via), ["direct", "direct"]);
});

test("the gateway still needs its token for private paths", async () => {
  const r = await handleMarketGatewayRequest(new Request("https://g/private/api/v2/mix/order/place-order", { method: "POST" }), fetch, { ETI_EXECUTION_TOKEN: TOKEN });
  assert.equal(r.status, 401);
});

test("every signed Bitget path in the Worker is on the gateway allowlist", () => {
  const files: string[] = [];
  const walk = (dir: URL) => { for (const name of readdirSync(dir)) { const u = new URL(name, dir); if (statSync(u).isDirectory()) walk(new URL(name + "/", dir)); else if (name.endsWith(".ts") && !name.endsWith(".test.ts") && name !== "market-gateway.ts") files.push(readFileSync(u, "utf8")); } };
  walk(new URL("../", import.meta.url));
  const used = new Set(files.join("\n").match(/\/api\/v2\/(?:spot\/(?:account|trade)|mix\/(?:account|order|position)|margin\/(?:crossed|isolated))\/[A-Za-z/-]*[A-Za-z]/g) ?? []);
  assert.ok(used.size > 15);
  for (const path of used) assert.ok(PRIVATE_GET.has(path) || PRIVATE_POST.has(path), path);
});

const RELAY = { ETI_MARKET_GATEWAY_URL: "https://relay.example", ETI_MARKET_GATEWAY_TOKEN: "r".repeat(32), ETI_EXECUTION_TOKEN: TOKEN };

test("with an external relay, a signed order goes there with the relay's own token", async () => {
  const seen: Request[] = [];
  const fetcher = bitgetEgress(RELAY, (async (r: Request) => { seen.push(r); return new Response("{}", { headers: { "x-eti-market-gateway": "relay" } }); }) as unknown as typeof fetch);
  await fetcher(ORDER, { method: "POST", headers: signed, body: "{}" });
  assert.equal(seen.length, 1);
  assert.equal(seen[0].url, "https://relay.example/private/api/v2/mix/order/place-order");
  assert.equal(seen[0].headers.get("x-eti-market-gateway-auth"), RELAY.ETI_MARKET_GATEWAY_TOKEN);
});

test("an order through a failing external relay is never sent a second time", async () => {
  let calls = 0;
  const fetcher = bitgetEgress(RELAY, (async () => { calls++; return new Response("bad gateway", { status: 502 }); }) as unknown as typeof fetch);
  await assert.rejects(Promise.resolve(fetcher(ORDER, { method: "POST", headers: signed, body: "{}" })), /relay_outcome_unknown/);
  assert.equal(calls, 1);
});
