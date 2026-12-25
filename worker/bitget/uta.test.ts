import test from "node:test";
import assert from "node:assert/strict";
import { bitgetGetSigned, getFills, getPositions } from "./api.ts";
import { bitgetPost } from "./trading.ts";
import { utaWrite, bitgetBase } from "./uta.ts";
import { enforceLiveTpsl } from "../trade-desk/tpsl-live.ts";

const env = { BITGET_ACCOUNT_MODE: "uta", BITGET_API_KEY: "k", BITGET_API_SECRET: "s", BITGET_API_PASSPHRASE: "p", ETI_BITGET_LIVE_ENABLED: "true", ETI_BITGET_EGRESS_VERIFIED: "true" };
const ok = (data: unknown) => new Response(JSON.stringify({ code: "00000", data }));
const position = { symbol: "XAUUSDT", posSide: "long", total: "1", avgPrice: "2000", markPrice: "2100", holdMode: "hedge_mode", marginMode: "crossed", leverage: "10" };

function fake(stops: any[] = []) {
  const calls: { url: URL; body: any }[] = [];
  const fetchImpl = (async (input: any, init?: any) => {
    const url = new URL(String(input));
    calls.push({ url, body: init?.body ? JSON.parse(init.body) : null });
    if (url.pathname === "/api/v3/position/current-position") return ok({ list: url.searchParams.get("category") === "USDT-FUTURES" ? [position] : [] });
    if (url.pathname === "/api/v3/account/settings") return ok({ holdMode: "hedge_mode", symbolConfigList: [] });
    if (url.pathname === "/api/v3/trade/unfilled-strategy-orders") return ok(stops);
    if (url.pathname === "/api/v2/mix/market/contracts") return ok([{ pricePlace: "2", priceEndStep: "1" }]);
    if (url.pathname === "/api/v3/trade/fills") return ok({ list: [{ execId: "1", symbol: "XAUUSDT", execPrice: "2000", execQty: "1", createdTime: "5", side: "buy" }, { execId: "2", symbol: "BTCUSDT" }] });
    return ok({ orderId: "9" });
  }) as typeof fetch;
  return { calls, fetchImpl };
}

test("UTA reads use /api/v3 and answer in the Classic shape", async () => {
  const f = fake();
  const [p] = await getPositions(env, "usdt-futures", { fetchImpl: f.fetchImpl });
  assert.equal(p.holdSide, "long"); assert.equal(p.openPriceAvg, "2000"); assert.equal(p.posMode, "hedge_mode");
  assert.equal(f.calls[0].url.pathname, "/api/v3/position/current-position");
  const fills = await getFills(env, "usdt-futures", { symbol: "XAUUSDT" }, { fetchImpl: f.fetchImpl });
  assert.deepEqual(fills.map((x) => x.id), ["1"]);
});

test("Classic accounts are unchanged", async () => {
  const f = fake();
  await bitgetGetSigned({ ...env, BITGET_ACCOUNT_MODE: "classic" }, "/api/v2/mix/position/all-position", { productType: "USDT-FUTURES" }, { fetchImpl: f.fetchImpl });
  assert.equal(f.calls[0].url.pathname, "/api/v2/mix/position/all-position");
});

test("hedge-mode close sells the long; one-way close is reduce-only", async () => {
  const classic = { symbol: "XAUUSDT", productType: "USDT-FUTURES", side: "buy", tradeSide: "close", size: "1", orderType: "market" };
  const hedge = await utaWrite("/api/v2/mix/order/place-order", classic, async () => "hedge_mode");
  assert.equal(hedge.payload.side, "sell"); assert.equal(hedge.payload.posSide, "long"); assert.equal(hedge.payload.qty, "1");
  const oneWay = await utaWrite("/api/v2/mix/order/place-order", { ...classic, side: "sell" }, async () => "one_way_mode");
  assert.equal(oneWay.payload.reduceOnly, "yes"); assert.equal(oneWay.payload.posSide, undefined);
});

test("an order is not sent when the hold mode cannot be read", async () => {
  const f = (async () => new Response(JSON.stringify({ code: "40014", msg: "no permission" }))) as typeof fetch;
  const sent = await bitgetPost(env, "/api/v2/mix/order/place-order", { symbol: "XAUUSDT", productType: "USDT-FUTURES", side: "buy" }, { fetchImpl: f });
  assert.equal(sent.ok, false); assert.equal((sent as any).definite, true);
});

test("an armed position gets a profit stop, and a stop loss is moved onto it", async () => {
  for (const stops of [[], [{ orderId: "5", symbol: "XAUUSDT", posSide: "long", stopLoss: "1900" }]]) {
    const f = fake(stops);
    const out = await enforceLiveTpsl(env, { fetchImpl: f.fetchImpl });
    assert.equal(out[0]?.action, "trailing_placed");
    const write = f.calls.find((c) => c.body)!;
    assert.equal(write.url.pathname, stops.length ? "/api/v3/trade/modify-strategy-order" : "/api/v3/trade/place-strategy-order");
    assert.equal(write.body.stopLoss, "2089.50");
    assert.equal(f.calls.filter((c) => c.body).length, 1);
  }
});

test("only Bitget hosts are accepted as the base URL", () => {
  assert.equal(bitgetBase({ BITGET_BASE_URL: "https://evil.example" }), "https://api.bitget.com");
});
