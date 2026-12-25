/**
 * Credential-free Demo venue.
 * Uses public market prices supplied by the deterministic agent pipeline and persists
 * simulated futures orders/positions in the execution KV. It never contacts a broker.
 */
type KV = { get(k:string):Promise<string|null>; put(k:string,v:string,o?:any):Promise<void> };
const json=(v:unknown)=>JSON.stringify(v);
const reply=(v:unknown,status=200)=>new Response(json(v),{status,headers:{"content-type":"application/json; charset=utf-8","cache-control":"no-store"}});
const n=(v:unknown)=>Number.isFinite(Number(v))?Number(v):NaN;
const feeRate=0.0006, slippageBps=2;
export async function placeDemoSimulatedOrder(env:{ETI_EXECUTION_LOG?:KV;ETI_KILL_SWITCH?:string}, body:any, now=Date.now()) {
 const kv=env.ETI_EXECUTION_LOG;
 if(!kv)return reply({error:"demo_storage_unavailable",broker_contacted:false},503);
 if(env.ETI_KILL_SWITCH==="true")return reply({error:"execution_disabled",broker_contacted:false},423);
 const symbol=String(body?.symbol??"").toUpperCase(), side=String(body?.side??"").toLowerCase();
 const qty=n(body?.quantity), ref=n(body?.referencePrice), oid=String(body?.clientOrderId??"");
 if(!/^[A-Z0-9._-]{2,24}$/.test(symbol)||!["buy","sell"].includes(side)||!(qty>0)||!(ref>0)||!/^[A-Za-z0-9_-]{8,36}$/.test(oid))
  return reply({error:"invalid_demo_order",broker_contacted:false},400);
 const key="demo-sim:order:"+oid;
 if(await kv.get(key))return reply({error:"duplicate_client_order_id",broker_contacted:false},409);
 const posKey="demo-sim:position:"+symbol;
 let pos:any=null;try{pos=JSON.parse((await kv.get(posKey))||"null")}catch{}
 if(pos)return reply({error:"demo_position_already_open",symbol,broker_contacted:false},409);
 const fillPrice=ref*(side==="buy"?1+slippageBps/10000:1-slippageBps/10000);
 const notional=fillPrice*qty, fee=notional*feeRate;
 const direction=side==="buy"?"long":"short";
 const fill={id:"sim-"+oid,orderId:"sim-"+oid,symbol,side,quantity:qty,price:fillPrice,notional,fee,feeRate,slippageBps,filledAt:new Date(now).toISOString()};
 const position={symbol,direction,quantity:qty,entryPrice:fillPrice,markPrice:ref,unrealizedPnl:(direction==="long"?ref-fillPrice:fillPrice-ref)*qty,entryFee:fee,openedAt:fill.filledAt,agentId:String(body?.executionSource?.actorId??"manual"),strategyId:String(body?.executionSource?.strategyId??"demo")};
 const record={ok:true,outcome:"filled",broker:"eti_demo_simulator",mode:"demo",environment:"demo_simulator",simulated:true,exchangeOrderPlaced:false,brokerContacted:false,order:fill,fill,position,executionSource:body?.executionSource??null,executedAt:fill.filledAt};
 await kv.put(key,json(record),{expirationTtl:60*60*24*180});
 await kv.put("exec:demo:id:"+oid,"executed",{expirationTtl:60*60*24*180});
 await kv.put("order:demo:"+now+":"+oid,json(record),{expirationTtl:60*60*24*180});
 await kv.put(posKey,json(position),{expirationTtl:60*60*24*180});
 await kv.put("demo-sim:fill:"+now+":"+oid,json(fill),{expirationTtl:60*60*24*180});
 return reply(record,201);
}
