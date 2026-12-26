import test from "node:test";
import assert from "node:assert/strict";
import { createHmac } from "node:crypto";
import { BITGET_MARKETS, BitgetError, bitgetCreds, bitgetGetSigned, bitgetSign, getFills, handleBitget, normalizeFills, syncAll, listMarginSymbolsForMarket } from "./api.ts";
import { _resetSymbolCache } from "../market.ts";

const ENV = { BITGET_API_KEY: "k", BITGET_API_SECRET: "s3cret", BITGET_API_PASSPHRASE: "pp", ETI_EXECUTION_TOKEN: "tok" };
const kvStore = () => { const m = new Map<string, string>(); return { m, get: async (k: string) => m.get(k) ?? null, put: async (k: string, v: string) => { m.set(k, v); } }; };
const ok = (data: unknown) => new Response(JSON.stringify({ code: "00000", msg: "success", data }));

test("signature matches Bitget's scheme: base64(HMAC-SHA256(ts + METHOD + path + ?query + body))", async () => {
  const got = await bitgetSign("s3cret", "1700000000000", "get", "/api/v2/spot/trade/fills", "limit=100&symbol=BTCUSDT");
  const want = createHmac("sha256", "s3cret").update("1700000000000GET/api/v2/spot/trade/fills?limit=100&symbol=BTCUSDT").digest("base64");
  assert.equal(got, want);
});

test("credentials are found under alternative names and only names are ever reported", () => {
  const c = bitgetCreds({ BITGET_KEY: "a", BITGET_SECRET_KEY: "b", BITGET_PASSPHRASE: "c" });
  assert.equal(c.complete, true);
  assert.deepEqual(c.found, { key: "BITGET_KEY", secret: "BITGET_SECRET_KEY", passphrase: "BITGET_PASSPHRASE" });
  assert.deepEqual(bitgetCreds({ BITGET_API_KEY: "a" }).missing, ["BITGET_API_SECRET", "BITGET_API_PASSPHRASE"]);
});

test("only allowlisted GET endpoints can be signed (no order, transfer or withdrawal path exists)", async () => {
  for (const p of ["/api/v2/spot/trade/place-order", "/api/v2/spot/wallet/withdrawal", "/api/v2/spot/wallet/transfer", "/api/v2/mix/order/place-order"]) {
    await assert.rejects(bitgetGetSigned(ENV, p, {}, { fetchImpl: (async () => { throw new Error("must not be called"); }) as any }), (e: any) => e instanceof BitgetError && e.code === "path_not_allowed");
  }
});

test("a signed request carries the four ACCESS headers and a sorted, encoded query", async () => {
  let seen: any = null;
  await bitgetGetSigned(ENV, "/api/v2/spot/trade/fills", { symbol: "BTCUSDT", limit: 5 }, { now: () => 1700000000000, fetchImpl: (async (u: string, init: any) => { seen = { u, init }; return ok([]); }) as any });
  assert.equal(seen.u, "https://api.bitget.com/api/v2/spot/trade/fills?limit=5&symbol=BTCUSDT");
  assert.equal(seen.init.method, "GET");
  assert.equal(seen.init.headers["ACCESS-KEY"], "k");
  assert.equal(seen.init.headers["ACCESS-TIMESTAMP"], "1700000000000");
  assert.equal(seen.init.headers["ACCESS-PASSPHRASE"], "pp");
  assert.equal(seen.init.headers["ACCESS-SIGN"], createHmac("sha256", "s3cret").update("1700000000000GET/api/v2/spot/trade/fills?limit=5&symbol=BTCUSDT").digest("base64"));
});

test("Demo verification uses dedicated credentials and paptrading header, then records verification", async () => {
  const kv = kvStore();
  const env = { ...ENV, BITGET_DEMO_API_KEY: "demo-k", BITGET_DEMO_API_SECRET: "demo-s", BITGET_DEMO_API_PASSPHRASE: "demo-pp", ETI_EXECUTION_LOG: kv };
  const seen: any[] = [];
  const response = await handleBitget(new Request("https://eti.test/api/bitget/verify?environment=demo", { headers: { authorization: "Bearer tok" } }), env, {
    now: () => 1700000000000,
    fetchImpl: (async (url: string, init: any) => { seen.push({ url, headers: init.headers }); return ok([]); }) as any,
  });
  assert.equal(response.status, 200);
  const body: any = await response.json();
  assert.equal(body.environment, "demo");
  assert.equal(body.demoHeaderApplied, true);
  assert.equal(body.ok, true);
  assert.equal(seen.length, 3);
  assert.ok(seen.every(x => x.headers["ACCESS-KEY"] === "demo-k" && x.headers.paptrading === "1"));
  assert.ok(kv.m.has("bitget:demo:verified"));
});

test("Demo verification never falls back to configured live credentials", async () => {
  const response = await handleBitget(new Request("https://eti.test/api/bitget/verify?environment=demo", { headers: { authorization: "Bearer tok" } }), ENV);
  assert.equal(response.status, 503);
  assert.equal((await response.json() as any).error, "credentials_missing");
});

test("Bitget error codes and non-JSON responses are surfaced, never turned into empty success", async () => {
  await assert.rejects(bitgetGetSigned(ENV, "/api/v2/spot/account/assets", {}, { fetchImpl: (async () => new Response(JSON.stringify({ code: "40018", msg: "Invalid IP" }))) as any }), (e: any) => e.code === "bitget_40018");
  await assert.rejects(bitgetGetSigned(ENV, "/api/v2/spot/account/assets", {}, { fetchImpl: (async () => new Response("blocked", { status: 403 })) as any }), (e: any) => e.code === "geo_or_ip_blocked");
  await assert.rejects(bitgetGetSigned({}, "/api/v2/spot/account/assets", {}), (e: any) => e.code === "credentials_missing");
});

test("fills from spot, futures and margin normalise to one shape", () => {
  const spot = normalizeFills("spot", [{ tradeId: "1", symbol: "BTCUSDT", orderId: "9", side: "Buy", priceAvg: "100", size: "2", amount: "200", feeDetail: { feeCoin: "USDT", totalFee: "-0.2" }, tradeScope: "taker", cTime: "1700000000000" }]);
  assert.deepEqual(spot[0], { id: "1", market: "spot", symbol: "BTCUSDT", orderId: "9", side: "buy", price: 100, qty: 2, quoteQty: 200, fee: 0.2, feeCoin: "USDT", role: "taker", ts: 1700000000000, realizedPnl: null, tradeSide: null });
  const mix = normalizeFills("usdt-futures", { fillList: [{ tradeId: "7", symbol: "ETHUSDT", orderId: "8", side: "sell", price: "50", baseVolume: "3", quoteVolume: "150", profit: "-1.5", tradeSide: "close", feeDetail: [{ feeCoin: "USDT", totalFee: "-0.09" }], cTime: "1700000001000" }], endId: "x" });
  assert.equal(mix[0].realizedPnl, -1.5); assert.equal(mix[0].qty, 3); assert.equal(mix[0].tradeSide, "close");
  const mg = normalizeFills("margin-crossed", { fills: [{ tradeId: "5", symbol: "BTCUSDT", orderId: "1", side: "sell", priceAvg: "10", size: "1", amount: "10", feeDetail: [{ feeCoin: "USDT", totalFee: "0.01" }], cTime: "1700000002000" }] });
  assert.equal(mg[0].market, "margin-crossed");
  assert.deepEqual(normalizeFills("spot", [{ tradeId: "", cTime: "1" }, { tradeId: "2", priceAvg: "0", size: "1", cTime: "1" }]), []);
});

test("margin needs a symbol; futures use productType; positions only for futures", async () => {
  await assert.rejects(getFills(ENV, "margin-isolated", {}), (e: any) => e.code === "symbol_required");
  let u = "";
  await getFills(ENV, "coin-futures", {}, { fetchImpl: (async (x: string) => { u = x; return ok({ fillList: [] }); }) as any });
  assert.match(u, /mix\/order\/fills\?.*productType=COIN-FUTURES/);
});

test("trade-history sync is bounded to the three active USDT-futures contracts and is idempotent", async () => {
  const kv = kvStore();
  const env = { ...ENV, ETI_EXECUTION_LOG: kv };
  const calls: string[] = [];
  const fetchImpl = (async (u: string) => {
    calls.push(u);
    const symbol = new URL(u).searchParams.get("symbol") || "";
    return ok({ fillList: [{ tradeId: "fill-" + symbol, symbol, orderId: "o-" + symbol, side: "buy", price: "1", baseVolume: "1", quoteVolume: "1", cTime: String(Date.now() - 1000) }] });
  }) as any;
  const r1: any = await syncAll(env, { fetchImpl });
  assert.equal(r1.ok, true);
  assert.deepEqual(r1.results.map((x: any) => [x.market, x.added]), [["usdt-futures", 3]]);
  assert.deepEqual(calls.map(u => new URL(u).searchParams.get("symbol")).sort(), ["EURUSDUSDT", "GBPUSDUSDT", "XAUUSDT"]);
  calls.length = 0;
  const r2: any = await syncAll(env, { fetchImpl });
  assert.equal(r2.results[0].added, 0);
  assert.equal(calls.length, 3);
  const res = await handleBitget(new Request("https://eti.test/api/bitget/trades?market=usdt-futures", { headers: { authorization: "Bearer tok" } }), env);
  assert.equal(res.status, 200);
  assert.equal((await res.json() as any).fills.length, 3);
  const blocked = await syncAll(env, { fetchImpl }, ["spot" as any]);
  assert.equal((blocked as any).error, "market_not_enabled");
});

test("margin symbol discovery is automatic and no manual symbol variable is required", async () => {
  _resetSymbolCache();
  const symbols = await listMarginSymbolsForMarket("margin-crossed", {fetchImpl:(async()=>ok([
    {symbol:"BTCUSDT",baseCoin:"BTC",quoteCoin:"USDT",status:"online",isCrossBorrowable:true},
    {symbol:"ETHUSDT",baseCoin:"ETH",quoteCoin:"USDT",status:"online",isCrossBorrowable:true},
    {symbol:"XRPUSDT",baseCoin:"XRP",quoteCoin:"USDT",status:"online",isCrossBorrowable:false}
  ])) as any});
  assert.deepEqual(symbols,["BTCUSDT","ETHUSDT"]);
  assert.equal(((await syncAll({ ETI_EXECUTION_LOG: kvStore() })) as any).error, "credentials_missing");
});

test("HTTP: private routes need the bearer token, status never reveals values, margin pairs are public", async () => {
  const noAuth = await handleBitget(new Request("https://eti.test/api/bitget/status"), ENV);
  assert.equal(noAuth.status, 401);
  const st = await handleBitget(new Request("https://eti.test/api/bitget/status", { headers: { authorization: "Bearer tok" } }), ENV);
  const body = JSON.stringify(await st.json());
  assert.equal(st.status, 200); assert.doesNotMatch(body, /s3cret|"pp"/); assert.match(body, /BITGET_API_KEY/); assert.match(body, /"readOnly":false/);
  _resetSymbolCache();
  const pairs = await handleBitget(new Request("https://eti.test/api/bitget/margin-pairs"), {}, { fetchImpl: (async(url:any,init:any) => {
    const u = new URL(String(url)); assert.equal(init.method,undefined);
    if (u.hostname === "api.bitget.com") { assert.equal(u.pathname,"/api/v3/market/instruments"); assert.equal(u.searchParams.get("category"),"MARGIN"); return new Response(JSON.stringify({cloudflare:"block"}),{status:403}); }
    assert.equal(u.hostname,"capi.bitget.com"); assert.equal(u.pathname,"/api/v2/margin/currencies");
    return ok([{ symbol: "BTCUSDT", baseCoin: "BTC", quoteCoin: "USDT", status: "1", maxCrossedLeverage: "3", maxIsolatedLeverage: "10", isCrossBorrowable: true, isIsolatedBaseBorrowable: true, isIsolatedQuoteBorrowable: false }, { symbol: "x" }]);
  }) as any });
  assert.equal(pairs.status, 200);
  const pj: any = await pairs.json();
  assert.equal(pj.count, 1); assert.equal(pj.pairs[0].crossed, true); assert.equal(pj.pairs[0].isolated, true);
  assert.equal(pj.pairs[0].isCrossBorrowable, true); assert.equal(pj.pairs[0].isIsolatedBaseBorrowable, true);
  const bad = await handleBitget(new Request("https://eti.test/api/bitget/fills?market=nope", { headers: { authorization: "Bearer tok" } }), ENV);
  assert.equal(bad.status, 400);
  assert.equal(BITGET_MARKETS.length, 6);
});

test("open orders cover spot, futures and symbol-scoped margin with remaining quantities",async()=>{
 const {getOpenOrders}=await import("./api.ts");const urls:string[]=[];
 const fetchImpl=(async(u:string)=>{urls.push(u);const path=new URL(u).pathname;const row=path.includes("/margin/")?{orderId:"m1",symbol:"BTCUSDT",baseSize:"2",size:"0.5",side:"buy",status:"live"}:{orderId:"o1",symbol:"BTCUSDT",qty:"1",cumExecQty:"0.25",side:"buy",orderStatus:"live"};return ok({orderList:[row]});}) as any;
 const spot=await getOpenOrders(ENV,"spot",[],{fetchImpl,now:()=>1700000000000});
 const fut=await getOpenOrders(ENV,"usdt-futures",[],{fetchImpl,now:()=>1700000000000});
 const margin=await getOpenOrders(ENV,"margin-crossed",["BTCUSDT"],{fetchImpl,now:()=>1700000000000});
 assert.equal(spot[0].leavesQty,0.75);assert.equal(fut[0].leavesQty,0.75);assert.equal(margin[0].qty,2);assert.equal(margin[0].leavesQty,1.5);
 assert.match(urls[0],/spot\/trade\/unfilled-orders/);assert.match(urls[1],/mix\/order\/orders-pending/);assert.match(urls[2],/margin\/crossed\/open-orders/);assert.match(urls[2],/startTime=1699395200000/);
});

test("margin open-order monitoring has no fixed 20-symbol truncation",async()=>{
 const {getOpenOrders}=await import("./api.ts");const requested:string[]=[];
 const symbols=Array.from({length:27},(_,i)=>"PAIR"+String(i).padStart(2,"0")+"USDT");
 const fetchImpl=(async(u:string)=>{requested.push(new URL(u).searchParams.get("symbol")||"");return ok({orderList:[]});}) as any;
 const result=await getOpenOrders(ENV,"margin-crossed",symbols,{fetchImpl,now:()=>1700000000000});
 assert.equal(result.length,0);assert.equal(requested.length,27);assert.deepEqual(requested,symbols);
});

test("futures open-order snapshots paginate beyond the first 100 orders",async()=>{
 const {getOpenOrders}=await import("./api.ts");const cursors:string[]=[];let call=0;
 const fetchImpl=(async(u:string)=>{const cursor=new URL(u).searchParams.get("idLessThan")||"";cursors.push(cursor);call++;
  const rows=Array.from({length:call===1?100:1},(_,i)=>({orderId:"id-"+call+"-"+i,symbol:"BTCUSDT",size:"1",baseVolume:"0",price:"10",side:"buy",status:"live"}));
  return ok({entrustedList:rows,...(call===1?{endId:"page-2"}:{endId:"page-2"})});
 }) as any;
 const orders=await getOpenOrders(ENV,"usdt-futures",[],{fetchImpl});
 assert.equal(orders.length,101);assert.deepEqual(cursors,["","page-2"]);assert.equal((orders as any).truncated,false);
});


test("production connectivity verification checks spot and USDT futures using signed REST without exposing account data", async () => {
  const calls: string[] = [];
  const { verifyBitgetConnectivity } = await import("./api.ts");
  const result = await verifyBitgetConnectivity(ENV, { now: () => 1700000000000, fetchImpl: (async (url: string) => {
    calls.push(new URL(url).pathname);
    return ok([]);
  }) as any });
  assert.equal(result.ok, true);
  assert.deepEqual(result.checks.map(x => x.name), ["spot_account", "usdt_futures_account", "usdt_futures_positions"]);
  assert.equal(calls.length, 3);
  assert.equal("assets" in (result as any), false);
});

test("connectivity verification reports upstream failure without exposing response payloads", async () => {
  const { verifyBitgetConnectivity } = await import("./api.ts");
  const result = await verifyBitgetConnectivity(ENV, { fetchImpl: (async () => new Response(JSON.stringify({ code: "40019", msg: "IP not whitelisted" }), { status: 400 })) as any });
  assert.equal(result.ok, false);
  assert.equal(result.checks.every(x => x.error === "bitget_40019"), true);
});
