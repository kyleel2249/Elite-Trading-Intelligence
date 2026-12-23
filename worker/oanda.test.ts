import test from "node:test";
import assert from "node:assert/strict";
import { oandaBase, placeOandaLiveOrder } from "./oanda.ts";

function kv(){const data=new Map<string,string>();return {data,async get(k:string){return data.get(k)??null;},async put(k:string,v:string){data.set(k,v);}};}
test("OANDA selects production host by default and practice only when explicitly configured",()=>{
 assert.equal(oandaBase({}),"https://api-fxtrade.oanda.com");
 assert.equal(oandaBase({OANDA_ENVIRONMENT:"practice"}),"https://api-fxpractice.oanda.com");
});
test("OANDA live order is fail-closed unless live flags and account secrets are configured",async()=>{
 const res=await placeOandaLiveOrder({OANDA_API_TOKEN:"token",OANDA_ACCOUNT_ID:"acct",ETI_EXECUTION_LOG:kv()},{symbol:"EUR_USD",side:"buy",type:"market",quantity:1000,referencePrice:1.1,referencePriceTimestamp:Date.now(),clientOrderId:"etiabcdef12345678",riskConfirmed:true,executionSource:{actorType:"manual_user",actorId:"test",sourceName:"test"}});
 assert.equal(res.status,423);
 const b:any=await res.json();assert.equal(b.error,"oanda_live_not_ready");assert.equal(b.broker_contacted,false);
});
test("OANDA rejects non-USD-quoted instruments before contacting the broker",async()=>{
 const store=kv();
 const res=await placeOandaLiveOrder({OANDA_API_TOKEN:"token",OANDA_ACCOUNT_ID:"acct",OANDA_LIVE_ENABLED:"true",OANDA_EGRESS_VERIFIED:"true",ETI_EXECUTION_LOG:store},{symbol:"USD_JPY",side:"buy",type:"market",quantity:1000,referencePrice:150,referencePriceTimestamp:Date.now(),clientOrderId:"etiabcdef12345678",riskConfirmed:true,executionSource:{actorType:"manual_user",actorId:"test",sourceName:"test"}});
 assert.equal(res.status,400);
 assert.equal((await res.json() as any).error,"invalid_oanda_order");
 assert.equal(store.data.size,0);
});
