import test from "node:test";
import assert from "node:assert/strict";
import { isOandaInstrumentCode, loadOandaMarket, oandaBase, placeOandaLiveOrder } from "./oanda.ts";

function kv(){const data=new Map<string,string>();return {data,async get(k:string){return data.get(k)??null;},async put(k:string,v:string){data.set(k,v);}};}
test("OANDA accepts account-style FX crosses, metals and CFD index codes",()=>{
 assert.equal(isOandaInstrumentCode("EUR_USD"),true);
 assert.equal(isOandaInstrumentCode("EUR_GBP"),true);
 assert.equal(isOandaInstrumentCode("XAU_USD"),true);
 assert.equal(isOandaInstrumentCode("NAS100_USD"),true);
 assert.equal(isOandaInstrumentCode("UK100_GBP"),true);
 assert.equal(isOandaInstrumentCode("EURUSD"),false);
});
test("OANDA selects production host by default and practice only when explicitly configured",()=>{
 assert.equal(oandaBase({}),"https://api-fxtrade.oanda.com");
 assert.equal(oandaBase({OANDA_ENVIRONMENT:"practice"}),"https://api-fxpractice.oanda.com");
});
test("OANDA live order is fail-closed unless live flags and account secrets are configured",async()=>{
 const res=await placeOandaLiveOrder({OANDA_API_TOKEN:"token",OANDA_ACCOUNT_ID:"acct",ETI_EXECUTION_LOG:kv()},{symbol:"EUR_USD",side:"buy",type:"market",quantity:1000,plan:{stop:1.09},referencePrice:1.1,referencePriceTimestamp:Date.now(),clientOrderId:"etiabcdef12345678",riskConfirmed:true,executionSource:{actorType:"manual_user",actorId:"test",sourceName:"test"}});
 assert.equal(res.status,423);
 const b:any=await res.json();assert.equal(b.error,"oanda_live_not_ready");assert.equal(b.broker_contacted,false);
});
test("OANDA rejects malformed instrument codes before contacting the broker",async()=>{
 const store=kv();
 const res=await placeOandaLiveOrder({OANDA_API_TOKEN:"token",OANDA_ACCOUNT_ID:"acct",OANDA_LIVE_ENABLED:"true",OANDA_EGRESS_VERIFIED:"true",ETI_EXECUTION_LOG:store},{symbol:"USDJPY",side:"buy",type:"market",quantity:1000,plan:{stop:149},referencePrice:150,referencePriceTimestamp:Date.now(),clientOrderId:"etiabcdef12345678",riskConfirmed:true,executionSource:{actorType:"manual_user",actorId:"test",sourceName:"test"}});
 assert.equal(res.status,400);
 assert.equal((await res.json() as any).error,"invalid_oanda_order");
 assert.equal(store.data.size,0);
});

test("OANDA market loader uses fresh executable bid/ask liquidity and completed candles",async()=>{
 const now=1_700_000_000_000;
 const candles=Array.from({length:60},(_,i)=>({complete:true,time:new Date(now-(60-i)*60_000).toISOString(),mid:{o:"1.10",h:"1.12",l:"1.09",c:"1.11"},volume:100}));
 const fetchImpl=(async(url:string)=>{
  if(url.includes("/candles?"))return Response.json({candles});
  return Response.json({prices:[{instrument:"EUR_USD",status:"tradeable",time:new Date(now).toISOString(),bids:[{price:"1.1099",liquidity:"50000"}],asks:[{price:"1.1101",liquidity:"50000"}]}]});
 }) as any;
 const market=await loadOandaMarket({OANDA_API_TOKEN:"token",OANDA_ACCOUNT_ID:"account"},"EUR_USD","1m",{fetchImpl,now:()=>now});
 assert.equal(market.provider,"oanda");assert.equal(market.candles.length,60);assert.ok(Math.abs((market.lastPrice??0)-1.11)<1e-8);
 assert.equal(market.depth?.bids[0][1],50000);assert.equal(market.fetchedAt,now);
});
test("OANDA refuses a second live order when the account already has the instrument open",async()=>{
 const now=1_700_000_000_000,store=kv();let orderPosts=0;
 const fetchImpl=(async(url:string,init:any)=>{
  if(url.endsWith("/openPositions"))return Response.json({positions:[{instrument:"EUR_USD",long:{units:"1000"},short:{units:"0"}}]});
  if(url.endsWith("/openOrders"))return Response.json({orders:[]});
  if(url.includes("/instruments")&&!url.includes("/candles"))return Response.json({instruments:[{name:"EUR_USD",tradeUnitsPrecision:0,minimumTradeSize:"1",maximumOrderUnits:"100000"}]});
  orderPosts++;return Response.json({orderCreateTransaction:{id:"should-not-submit"}});
 }) as any;
 const res=await placeOandaLiveOrder({OANDA_API_TOKEN:"token",OANDA_ACCOUNT_ID:"account",OANDA_ENVIRONMENT:"live",OANDA_LIVE_ENABLED:"true",OANDA_EGRESS_VERIFIED:"true",ETI_EXECUTION_LOG:store},{symbol:"EUR_USD",side:"buy",type:"limit",quantity:1000,limitPrice:1.11,referencePrice:1.11,referencePriceTimestamp:now,clientOrderId:"etiabcdef12345679",riskConfirmed:true,executionSource:{actorType:"manual_user",actorId:"operator",sourceName:"Agent dashboard"},plan:{stop:1.10,tp1:1.13,tp2:1.14,tp3:1.15}},{fetchImpl,now:()=>now});
 assert.equal(res.status,409);assert.equal((await res.json() as any).error,"oanda_position_already_open");assert.equal(orderPosts,0);
});
test("OANDA closes an existing long position through the reduce-only position-close endpoint",async()=>{
 const now=1_700_000_000_000,store=kv();let closeRequest:any=null;
 const fetchImpl=(async(url:string,init:any={})=>{
  if(url.includes("/instruments")&&!url.includes("/candles"))return Response.json({instruments:[{name:"EUR_USD",tradeUnitsPrecision:0,minimumTradeSize:"1",maximumOrderUnits:"100000"}]});
  if(url.endsWith("/openPositions"))return Response.json({positions:[{instrument:"EUR_USD",long:{units:"1000"},short:{units:"0"}}]});
  if(url.endsWith("/openOrders"))return Response.json({orders:[]});
  if(url.endsWith("/positions/EUR_USD/close")){closeRequest={method:init.method,body:JSON.parse(init.body)};return Response.json({longOrderFillTransaction:{id:"close-fill-1"}});}
  throw new Error("unexpected OANDA endpoint "+url);
 }) as any;
 const res=await placeOandaLiveOrder({OANDA_API_TOKEN:"token",OANDA_ACCOUNT_ID:"account",OANDA_ENVIRONMENT:"live",OANDA_LIVE_ENABLED:"true",OANDA_EGRESS_VERIFIED:"true",ETI_EXECUTION_LOG:store},{symbol:"EUR_USD",side:"sell",type:"market",quantity:500,referencePrice:1.11,referencePriceTimestamp:now,clientOrderId:"etiabcdef12345670",riskConfirmed:true,tradeSide:"close",reduceOnly:true,executionSource:{actorType:"manual_user",actorId:"operator",sourceName:"Agent dashboard"}},{fetchImpl,now:()=>now});
 assert.equal(res.status,201);assert.equal(closeRequest.method,"PUT");assert.equal(closeRequest.body.longUnits,"500");assert.equal(closeRequest.body.longClientExtensions.id,"etiabcdef12345670");
 const body:any=await res.json();assert.equal(body.tradeSide,"close");assert.equal(body.outcome,"filled");
});
test("OANDA accepted limit orders carry attached stop-loss and take-profit",async()=>{
 const now=1_700_000_000_000,store=kv();let order:any;
 const fetchImpl=(async(url:string,init:any)=>{
  if(url.endsWith("/openPositions"))return Response.json({positions:[]});
  if(url.endsWith("/openOrders"))return Response.json({orders:[]});
  if(url.includes("/instruments")&&!url.includes("/candles"))return Response.json({instruments:[{name:"EUR_USD",tradeUnitsPrecision:0,minimumTradeSize:"1",maximumOrderUnits:"100000"}]});
  order=JSON.parse(init.body).order;return Response.json({orderCreateTransaction:{id:"oanda-order-1"}});
 }) as any;
 const res=await placeOandaLiveOrder({OANDA_API_TOKEN:"token",OANDA_ACCOUNT_ID:"account",OANDA_ENVIRONMENT:"live",OANDA_LIVE_ENABLED:"true",OANDA_EGRESS_VERIFIED:"true",ETI_OANDA_MAX_UNITS:"100000",ETI_EXECUTION_LOG:store},{symbol:"EUR_USD",side:"buy",type:"limit",quantity:1000,limitPrice:1.11,referencePrice:1.11,referencePriceTimestamp:now,clientOrderId:"etiabcdef12345678",riskConfirmed:true,executionSource:{actorType:"manual_user",actorId:"operator",sourceName:"Agent dashboard"},plan:{stop:1.10,tp1:1.13,tp2:1.14,tp3:1.15}},{fetchImpl,now:()=>now});
 assert.equal(res.status,201);assert.equal((await res.json() as any).outcome,"accepted");
 assert.equal(order.units,"1000");assert.equal(order.stopLossOnFill.price,"1.1");assert.equal(order.takeProfitOnFill.price,"1.13");
 assert.equal(order.timeInForce,"GTC");
});
