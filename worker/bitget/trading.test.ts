import test from "node:test";
import assert from "node:assert/strict";
import { placeBitgetLiveOrder } from "./trading.ts";

const baseEnv:any={BITGET_API_KEY:"key",BITGET_API_SECRET:"secret",BITGET_API_PASSPHRASE:"pass",ETI_BITGET_LIVE_ENABLED:"true",ETI_BITGET_EGRESS_VERIFIED:"true",ETI_BITGET_MAX_LEVERAGE:"150",ETI_BITGET_MAX_NOTIONAL_USDT:"10000",ETI_MAX_ORDER_QUANTITY:"100",ETI_EXECUTION_LOG:null};
function store(){const m=new Map<string,string>();return {m,get:async(k:string)=>m.get(k)??null,put:async(k:string,v:string)=>{m.set(k,v)}};}
function ok(){return new Response(JSON.stringify({code:"00000",msg:"success",data:{orderId:"bg-order-1",clientOid:"eti1234567890abcdef"}}),{status:200});}
const orderBody=(overrides:any={})=>({broker:"bitget",bitgetMarket:"spot",symbol:"XAUUSDT",side:"buy",type:"market",quantity:0.01,quoteAmount:100,referencePriceTimestamp:1700000000000,clientOrderId:"eti1234567890abcdef",riskConfirmed:true,executionSource:{actorType:"manual_user",actorId:"operator",sourceName:"ETI Dashboard"},...overrides});

test("Bitget live fails closed until Cloudflare private API egress is verified", async () => {
 const env={...baseEnv,ETI_BITGET_EGRESS_VERIFIED:undefined,ETI_EXECUTION_LOG:store()};let calls=0;
 const r=await placeBitgetLiveOrder(env,orderBody(),{fetchImpl:(async()=>{calls++;return ok();}) as any});
 assert.equal(r.status,423);assert.equal((await r.json() as any).error,"bitget_worker_egress_unverified");assert.equal(calls,0);
});

test("Bitget signed orders retry the official legacy host only after an explicit Cloudflare block", async () => {
 const kv=store(),env={...baseEnv,ETI_EXECUTION_LOG:kv};const hosts:string[]=[];
 const r=await placeBitgetLiveOrder(env,orderBody(),{now:()=>1700000000000,fetchImpl:(async(url:any)=>{hosts.push(new URL(String(url)).hostname);return hosts.length===1?new Response(JSON.stringify({cloudflare:"block"}),{status:403}):ok();}) as any});
 assert.equal(r.status,201);assert.deepEqual(hosts,["api.bitget.com","capi.bitget.com"]);
});

test("Bitget Demo uses isolated credentials, paptrading header and a separate audit namespace", async () => {
 const kv=store(),env:any={...baseEnv,BITGET_DEMO_TRADING:"true",BITGET_DEMO_API_KEY:"demo-key",BITGET_DEMO_API_SECRET:"demo-secret",BITGET_DEMO_API_PASSPHRASE:"demo-pass",ETI_BITGET_DEMO_ENABLED:"true",ETI_BITGET_DEMO_EGRESS_VERIFIED:"true",ETI_EXECUTION_LOG:kv};
 let seen:any;
 const r=await placeBitgetLiveOrder(env,orderBody(),{now:()=>1700000000000,fetchImpl:(async(url:any,init:any)=>{seen={url,headers:init.headers,body:JSON.parse(init.body)};return ok();}) as any});
 assert.equal(r.status,201);
 const result:any=await r.json();
 assert.equal(result.broker,"bitget_demo");assert.equal(result.mode,"demo");assert.equal(result.environment,"bitget_demo");
 assert.equal(seen.headers["ACCESS-KEY"],"demo-key");assert.equal(seen.headers.paptrading,"1");
 assert.equal(kv.m.get("exec:bitget-demo:id:eti1234567890abcdef"),"executed");
 assert.equal(kv.m.has("exec:live:id:eti1234567890abcdef"),false);
});

test("Bitget Demo fails closed when its dedicated credentials or enablement are missing",async()=>{
 const kv=store(),env:any={...baseEnv,BITGET_DEMO_TRADING:"true",ETI_EXECUTION_LOG:kv,ETI_BITGET_DEMO_ENABLED:"true",ETI_BITGET_DEMO_EGRESS_VERIFIED:"true"};
 const r=await placeBitgetLiveOrder(env,orderBody(),{fetchImpl:(async()=>{throw new Error("must not call Bitget");}) as any});
 assert.equal(r.status,503);assert.equal((await r.json() as any).error,"credentials_missing");
});

test("Bitget spot market buy sends quote-denominated size and records live execution",async()=>{
 const kv=store(),env={...baseEnv,ETI_EXECUTION_LOG:kv};let seen:any;
 const r=await placeBitgetLiveOrder(env,orderBody(),{now:()=>1700000000000,fetchImpl:(async(url:any,init:any)=>{seen={url,init};return ok();}) as any});
 assert.equal(r.status,201);const b:any=await r.json();assert.equal(b.broker,"bitget");assert.equal(b.mode,"live");assert.equal(b.exchangeOrderPlaced,true);
 assert.equal(seen.url,"https://api.bitget.com/api/v2/spot/trade/place-order");
 const p=JSON.parse(seen.init.body);assert.equal(p.size,"100");assert.equal(p.orderType,"market");assert.equal(p.clientOid,"eti1234567890abcdef");
 assert.equal(kv.m.get("exec:live:id:eti1234567890abcdef"),"executed");
});

test("automated Bitget entries enforce the exact six-agent portfolio, direction, strategy and timeframe",async()=>{
 const env={...baseEnv,ETI_EXECUTION_LOG:store()};let calls=0;
 const fetchImpl=(async()=>{calls++;return ok();}) as any;
 const valid={bitgetMarket:"usdt-futures",quantity:0.01,referencePrice:100,interval:"15m",plan:{stop:90,tp1:110},executionSource:{actorType:"automation",actorId:"gold_day_long",sourceName:"Gold day trader",strategyId:"intraday"}};
 const wrongDirection=await placeBitgetLiveOrder(env,orderBody({...valid,side:"sell"}),{now:()=>1700000000000,fetchImpl});
 assert.equal(wrongDirection.status,403);assert.equal((await wrongDirection.json() as any).error,"trading_agent_assignment_mismatch");
 const wrongStrategy=await placeBitgetLiveOrder(env,orderBody({...valid,executionSource:{...valid.executionSource,strategyId:"swing"}}),{now:()=>1700000000000,fetchImpl});
 assert.equal(wrongStrategy.status,403);assert.equal((await wrongStrategy.json() as any).error,"trading_agent_assignment_mismatch");
 const wrongTimeframe=await placeBitgetLiveOrder(env,orderBody({...valid,interval:"1m"}),{now:()=>1700000000000,fetchImpl});
 assert.equal(wrongTimeframe.status,403);assert.equal((await wrongTimeframe.json() as any).error,"trading_agent_assignment_mismatch");
 const wrongAgent=await placeBitgetLiveOrder(env,orderBody({...valid,executionSource:{...valid.executionSource,actorId:"gbp_day_long"}}),{now:()=>1700000000000,fetchImpl});
 assert.equal(wrongAgent.status,403);assert.equal((await wrongAgent.json() as any).error,"trading_agent_assignment_mismatch");
 const wrongVenue=await placeBitgetLiveOrder(env,orderBody({...valid,bitgetMarket:"spot"}),{now:()=>1700000000000,fetchImpl});
 assert.equal(wrongVenue.status,400);assert.equal((await wrongVenue.json() as any).error,"portfolio_contract_type_not_enabled");
 assert.equal(calls,0,"invalid automated assignments must be rejected before any exchange request");
});

test("Bitget futures configures isolated margin and leverage before submitting a futures order",async()=>{
 const kv=store(),env={...baseEnv,ETI_EXECUTION_LOG:kv};const calls:any[]=[];
 const r=await placeBitgetLiveOrder(env,orderBody({bitgetMarket:"usdt-futures",side:"sell",quantity:0.02,leverage:25,marginMode:"isolated",marginCoin:"USDT",referencePrice:65000,interval:"1m",executionSource:{actorType:"automation",actorId:"gold_scalper_short",sourceName:"Gold scalper",strategyId:"intraday"},plan:{stop:66000,tp1:63000,tp2:62000,tp3:61000}}),{now:()=>1700000000000,fetchImpl:(async(url:any,init:any)=>{calls.push({url,body:init.body?JSON.parse(init.body):null});return String(url).includes("/mix/account/account?")?new Response(JSON.stringify({code:"00000",data:{marginMode:"isolated"}})):ok();}) as any});
 assert.equal(r.status,201);assert.equal(calls.length,3);
 assert.match(calls[0].url,/mix\/account\/account\?/);assert.equal(calls[0].body,null);
 assert.match(calls[1].url,/set-leverage$/);assert.equal(calls[1].body.leverage,"25");
 assert.match(calls[2].url,/mix\/order\/place-order$/);assert.equal(calls[2].body.productType,"USDT-FUTURES");assert.equal(calls[2].body.marginMode,"isolated");assert.equal(calls[2].body.side,"sell");
});

test("Bitget isolated hedge-mode futures sets equal long and short leverage without changing margin mode",async()=>{
 const kv=store(),env={...baseEnv,ETI_EXECUTION_LOG:kv};const calls:any[]=[];
 const r=await placeBitgetLiveOrder(env,orderBody({bitgetMarket:"usdt-futures",quantity:0.01,leverage:40,marginMode:"isolated",referencePrice:60000,plan:{stop:59000,tp1:62000,tp2:63000,tp3:64000}}),{now:()=>1700000000000,fetchImpl:(async(url:any,init:any)=>{calls.push({url,body:init.body?JSON.parse(init.body):null});return String(url).includes("/mix/account/account?")?new Response(JSON.stringify({code:"00000",data:{marginMode:"isolated",posMode:"hedge_mode"}})):ok();}) as any});
 assert.equal(r.status,201);assert.equal(calls.length,3);
 assert.equal(calls[1].body.longLeverage,"40");assert.equal(calls[1].body.shortLeverage,"40");assert.equal(calls[1].body.leverage,undefined);
});

test("Bitget cross and isolated margin orders use the correct classic V2 endpoint and size units",async()=>{
 for(const market of ["margin-crossed","margin-isolated"]){
  const kv=store(),env={...baseEnv,ETI_EXECUTION_LOG:kv};let seen:any;
  const r=await placeBitgetLiveOrder(env,orderBody({bitgetMarket:market,side:"buy",quoteAmount:45}),{now:()=>1700000000000,fetchImpl:(async(url:any,init:any)=>{seen={url,body:JSON.parse(init.body)};return ok();}) as any});
  assert.equal(r.status,201);assert.ok(seen.url.includes(market==="margin-crossed"?"/margin/crossed/place-order":"/margin/isolated/place-order"));
  assert.equal(seen.body.quoteSize,"45");assert.equal(seen.body.loanType,"normal");
 }
});

test("Bitget futures entries never carry a stop loss, and a take profit only when it is past breakeven and charges",async()=>{
 for(const [plan,tp] of [[undefined,undefined],[{stop:90,tp1:110},"110"],[{tp1:100.1},undefined]] as const){
  const kv=store(),env={...baseEnv,ETI_EXECUTION_LOG:kv};let order:any;
  const r=await placeBitgetLiveOrder(env,orderBody({bitgetMarket:"usdt-futures",referencePrice:100,quantity:1,plan}),{now:()=>1700000000000,fetchImpl:(async(url:any,init:any)=>{if(String(url).includes("place-order"))order=JSON.parse(init.body);return ok();}) as any});
  assert.equal(r.status,201);assert.equal(order.presetStopLossPrice,undefined);assert.equal(order.presetStopSurplusPrice,tp);
 }
});

test("Bitget futures rejects a take profit on the wrong side of entry",async()=>{
 const kv=store(),env={...baseEnv,ETI_EXECUTION_LOG:kv};let calls=0;
 const fetchImpl=(async()=>{calls++;return ok();}) as any;
 for(const [side,tp1] of [["buy",90],["sell",110]] as const){
  const r=await placeBitgetLiveOrder(env,orderBody({bitgetMarket:"usdt-futures",side,referencePrice:100,quantity:1,plan:{tp1}}),{now:()=>1700000000000,fetchImpl});
  assert.equal(r.status,400);assert.equal((await r.json() as any).error,"invalid_take_profit_direction");
 }
 assert.equal(calls,0);
});

test("kill switch, missing explicit confirmation, leverage limits and duplicate ids fail closed",async()=>{
 const kv=store(),env={...baseEnv,ETI_EXECUTION_LOG:kv};
 assert.equal((await placeBitgetLiveOrder({...env,ETI_KILL_SWITCH:"true"},orderBody())).status,423);
 assert.equal((await placeBitgetLiveOrder(env,orderBody({riskConfirmed:false}))).status,400);
 assert.equal((await placeBitgetLiveOrder(env,orderBody({bitgetMarket:"usdt-futures",leverage:151}),{now:()=>1700000000000})).status,400);
 await placeBitgetLiveOrder(env,orderBody(),{now:()=>1700000000000,fetchImpl:(async()=>ok()) as any});
 assert.equal((await placeBitgetLiveOrder(env,orderBody(),{now:()=>1700000000000,fetchImpl:(async()=>ok()) as any})).status,409);
});

test("network uncertainty retains the client order id reservation and never retries implicitly",async()=>{
 const kv=store(),env={...baseEnv,ETI_EXECUTION_LOG:kv};
 const r=await placeBitgetLiveOrder(env,orderBody(),{now:()=>1700000000000,fetchImpl:(async()=>{throw new Error("socket closed");}) as any});
 assert.equal(r.status,502);assert.equal((await r.json() as any).outcome,"unknown");
 assert.equal(kv.m.get("exec:live:id:eti1234567890abcdef"),"unknown");
});

test("Bitget live orders reject missing or stale market timestamps before exchange contact", async () => {
 const env={...baseEnv,ETI_EXECUTION_LOG:store()};let calls=0;
 const fetchImpl=(async()=>{calls++;return ok();}) as any;
 const missing=await placeBitgetLiveOrder(env,orderBody({referencePriceTimestamp:undefined}),{now:()=>1700000000000,fetchImpl});
 assert.equal(missing.status,409);assert.equal((await missing.json() as any).error,"market_data_stale");
 const stale=await placeBitgetLiveOrder(env,orderBody({referencePriceTimestamp:1699999000000}),{now:()=>1700000000000,fetchImpl});
 assert.equal(stale.status,409);assert.equal((await stale.json() as any).brokerContacted,false);
 assert.equal(calls,0);
});
