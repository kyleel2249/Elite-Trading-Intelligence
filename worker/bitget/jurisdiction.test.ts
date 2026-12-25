import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { ACCOUNT_REGION, PROHIBITED_COUNTRIES, readEgress } from "./jurisdiction.ts";
import { handleMarketGatewayRequest } from "../market-gateway.ts";

const trace = (loc: string) => (async () => new Response("fl=1\ncolo=CPT\nloc=" + loc + "\n")) as unknown as typeof fetch;

test("Ghana is served and the gateway is placed in a country Bitget serves", () => {
  assert.equal(PROHIBITED_COUNTRIES.has(ACCOUNT_REGION), false);
  const countries: Record<string, string> = { "aws:af-south-1": "ZA", "aws:ap-northeast-1": "JP" };
  const region = /"region":\s*"([^"]+)"/.exec(readFileSync("wrangler-market-gateway.jsonc", "utf8"))![1];
  assert.ok(countries[region], "add the country for " + region);
  assert.equal(PROHIBITED_COUNTRIES.has(countries[region]), false);
});

test("egress reports permitted, prohibited and unknown", async () => {
  assert.deepEqual(await readEgress(trace("ZA")), { colo: "CPT", country: "ZA", permitted: true });
  assert.equal((await readEgress(trace("JP"))).permitted, false);
  const down = (async () => { throw new Error("offline"); }) as unknown as typeof fetch;
  assert.deepEqual(await readEgress(down), { colo: null, country: null, permitted: null });
});

test("the gateway only reports its egress to an authenticated caller", async () => {
  const env = { ETI_EXECUTION_TOKEN: "secret" }, url = "https://market-gateway.internal/egress";
  assert.equal((await handleMarketGatewayRequest(new Request(url), trace("ZA"), env)).status, 401);
  const ok = await handleMarketGatewayRequest(new Request(url, { headers: { "x-eti-market-gateway-auth": "secret" } }), trace("ZA"), env);
  assert.equal(((await ok.json()) as { country: string }).country, "ZA");
});
