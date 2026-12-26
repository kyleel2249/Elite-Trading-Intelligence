import test from "node:test";
import assert from "node:assert/strict";
import { closeDemoPosition, demoState, handleDemo, placeDemoSimulatedOrder, sweepDemoPositions } from "./demo-simulator.ts";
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

const storage = () => ({ ETI_EXECUTION_LOG: kv() } as any);
const price = (value: number) => async () => value;
test("a short closes with profit when price falls, and the account reflects fees", async () => {
  const env = storage();
  await placeDemoSimulatedOrder(env, order({ quantity: 1 }), 1700000000000);
  const res = await closeDemoPosition(env, "XAUUSDT", 1, price(2400), 1700000060000), body: any = await res.json();
  assert.equal(res.status, 200);
  assert.equal(body.trade.net > 90 && body.trade.net < 100, true);
  const state = await demoState(env);
  assert.equal(state.positions.length, 0);
  assert.equal(state.closed.length, 1);
  assert.ok(Math.abs(state.account.equity - (10000 + body.trade.net)) < 1e-9);
});
test("partial close keeps the remainder open and a close order cannot flip the position", async () => {
  const env = storage();
  await placeDemoSimulatedOrder(env, order(), 1700000000000);
  await closeDemoPosition(env, "XAUUSDT", 0.5, price(2500), 1700000001000);
  assert.equal((await demoState(env)).positions[0].quantity, 1);
  const wrongSide = await placeDemoSimulatedOrder(env, order({ clientOrderId: "demo-close-001", side: "sell", reduceOnly: true }), 1700000002000);
  assert.equal(wrongSide.status, 409);
  const close = await placeDemoSimulatedOrder(env, order({ clientOrderId: "demo-close-002", side: "buy", quantity: 50, tradeSide: "close" }), 1700000003000);
  assert.equal(close.status, 201);
  assert.equal((await demoState(env)).positions.length, 0);
});
test("the sweep exits at the stop or take profit and ignores levels on the wrong side", async () => {
  const env = storage();
  await placeDemoSimulatedOrder(env, order({ side: "buy", quantity: 1, plan: { stop: 2450, tp1: 2600 } }), 1700000000000);
  await placeDemoSimulatedOrder(env, order({ symbol: "EURUSDUSDT", referencePrice: 1.1, clientOrderId: "demo-order-eur", quantity: 100, plan: { stop: 1.0, tp1: 1.2 } }), 1700000000000);
  assert.equal((await demoState(env)).positions[1].stop, null); // a short's stop below entry is invalid
  assert.deepEqual(await sweepDemoPositions(env, async (s) => (s === "XAUUSDT" ? 2500 : 1.1), 1700000001000), []);
  assert.deepEqual(await sweepDemoPositions(env, async (s) => (s === "XAUUSDT" ? 2440 : 1.1), 1700000002000), ["XAUUSDT"]);
  assert.equal((await demoState(env)).closed[0].reason, "stop");
});
test("unreached limits and oversized orders are refused", async () => {
  const env = storage();
  assert.equal((await placeDemoSimulatedOrder(env, order({ side: "buy", type: "limit", limitPrice: 2000 }))).status, 409);
  assert.equal((await placeDemoSimulatedOrder(env, order({ quantity: 1000 }))).status, 409);
});
test("demo routes require a session and reset needs confirmation", async () => {
  const env = { ...storage(), ETI_EXECUTION_TOKEN: "t".repeat(32) };
  const post = (path: string, body: unknown, token?: string) => handleDemo(new Request("https://x.test" + path, { method: "POST", headers: token ? { authorization: "Bearer " + token } : {}, body: JSON.stringify(body) }), env, price(2500));
  assert.equal((await post("/api/demo/reset", { confirm: "RESET" })).status, 401);
  assert.equal((await post("/api/demo/reset", {}, env.ETI_EXECUTION_TOKEN)).status, 400);
  assert.equal((await post("/api/demo/reset", { confirm: "RESET" }, env.ETI_EXECUTION_TOKEN)).status, 200);
  assert.equal((await handleDemo(new Request("https://x.test/api/demo/state"), env, price(2500))).status, 200);
});
