import test from "node:test";
import assert from "node:assert/strict";
import { placeDemoSimulatedOrder } from "./demo-simulator.ts";
function kv(){const m=new Map<string,string>();return {m,get:async(k:string)=>m.get(k)??null,put:async(k:string,v:string)=>{m.set(k,v)}};}
const order=(over:any={})=>({symbol:"XAUUSDT",side:"sell",quantity:2,referencePrice:2500,clientOrderId:"demo-order-001",executionSource:{actorId:"gold_scalper_short",strategyId:"gold_scalp"},...over});
test("Demo fills simulated futures orders with no exchange credentials or network",async()=>{
 const store=kv(),env:any={ETI_EXECUTION_LOG:store};
 const r=await placeDemoSimulatedOrder(env,order(),1700000000000),b:any=await r.json();
 assert.equal(r.status,201);assert.equal(b.broker,"eti_demo_simulator");assert.equal(b.simulated,true);assert.equal(b.exchangeOrderPlaced,false);assert.equal(b.brokerContacted,false);
 assert.equal(b.position.direction,"short");assert.equal(b.fill.quantity,2);assert.equal(b.fill.fee>0,true);
 assert.equal(store.m.has("demo-sim:position:XAUUSDT"),true);
});
test("Demo simulator is idempotent and blocks duplicate positions",async()=>{
 const store=kv(),env:any={ETI_EXECUTION_LOG:store};
 await placeDemoSimulatedOrder(env,order(),1700000000000);
 const duplicate=await placeDemoSimulatedOrder(env,order(),1700000001000);
 assert.equal(duplicate.status,409);
 const second=await placeDemoSimulatedOrder(env,order({clientOrderId:"demo-order-002"}),1700000002000);
 assert.equal(second.status,409);
});
test("Demo simulator kill switch and missing storage fail closed",async()=>{
 assert.equal((await placeDemoSimulatedOrder({ETI_KILL_SWITCH:"true",ETI_EXECUTION_LOG:kv()} as any,order())).status,423);
 assert.equal((await placeDemoSimulatedOrder({} as any,order())).status,503);
});
