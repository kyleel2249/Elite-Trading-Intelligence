import { beyondFloor, tpslConfig } from "./trade-desk/tpsl.ts";
import { unresolvedUnknown, unknownMessage } from "./trade-desk/unknown.ts";
/**
 * OANDA v20 live adapter for account-listed FX and CFD instruments (metals, energy and indices).
 * The account's own instrument catalogue is authoritative; unsupported regional products are rejected.
 * No withdrawals, transfers or funding endpoints are exposed.
 */
import type { Depth, Kline } from "./market.ts";
import type { MarketInput } from "./agents/types.ts";

export interface OandaEnv {
  OANDA_API_TOKEN?: string;
  OANDA_ACCOUNT_ID?: string;
  OANDA_ENVIRONMENT?: "live" | "practice";
  OANDA_LIVE_ENABLED?: string;
  OANDA_EGRESS_VERIFIED?: string;
  ETI_KILL_SWITCH?: string;
  ETI_EXECUTION_LOG?: { get(k:string):Promise<string|null>; put(k:string,v:string,o?:any):Promise<void> };
  ETI_OANDA_MAX_UNITS?: string;
}
export interface OandaDeps { fetchImpl?: typeof fetch; now?: () => number }
const json=(x:unknown)=>JSON.stringify(x);
const num=(x:unknown)=>{const n=Number(x);return Number.isFinite(n)?n:NaN;};
export function oandaBase(env:OandaEnv){return env.OANDA_ENVIRONMENT==="practice"?"https://api-fxpractice.oanda.com":"https://api-fxtrade.oanda.com";}
export function isOandaInstrumentCode(s:string){return /^[A-Z0-9]{2,20}_[A-Z0-9]{2,12}$/.test(s);}
function granularity(interval:string):string|undefined{return ({"1m":"M1","5m":"M5","15m":"M15","30m":"M30","1h":"H1","4h":"H4","1d":"D"} as Record<string,string>)[interval];}
function authHeaders(env:OandaEnv){return {authorization:"Bearer "+env.OANDA_API_TOKEN,accept:"application/json","content-type":"application/json"};}
async function request(env:OandaEnv,path:string,init:RequestInit={},deps:OandaDeps={}){
 if(!env.OANDA_API_TOKEN||!env.OANDA_ACCOUNT_ID)throw new Error("oanda_credentials_missing");
 const r=await (deps.fetchImpl??fetch)(oandaBase(env)+path,{...init,headers:{...authHeaders(env),...(init.headers as any??{})},signal:init.signal??AbortSignal.timeout(12000)});
 const body:any=await r.json().catch(()=>null);
 if(!r.ok||!body)throw new Error("oanda_http_"+r.status+":"+(body?.errorMessage??"invalid_response"));
 return body;
}
export async function loadOandaMarket(env:OandaEnv,symbol:string,interval:string,deps:OandaDeps={}):Promise<MarketInput>{
 if(!isOandaInstrumentCode(symbol))throw new Error("oanda_instrument_format_unsupported");
 const g=granularity(interval);if(!g)throw new Error("oanda_interval_unsupported");
 const account=encodeURIComponent(env.OANDA_ACCOUNT_ID??"");
 const [candleBody,priceBody]=await Promise.all([
  request(env,`/v3/accounts/${account}/instruments/${encodeURIComponent(symbol)}/candles?granularity=${g}&count=300&price=M&smooth=false`,{},deps),
  request(env,`/v3/accounts/${account}/pricing?instruments=${encodeURIComponent(symbol)}`,{},deps)
 ]);
 const candles:Kline[]=(candleBody.candles??[]).filter((x:any)=>x.complete===true&&x.mid).map((x:any)=>[
  Date.parse(x.time),num(x.mid.o),num(x.mid.h),num(x.mid.l),num(x.mid.c),num(x.volume)
 ] as Kline).filter((x:Kline)=>x.every(Number.isFinite)&&x[0]>0&&x.slice(1,5).every(v=>Number(v)>0)&&x[5]>=0).sort((a:Kline,b:Kline)=>a[0]-b[0]).slice(-300);
 if(candles.length<60)throw new Error("oanda_insufficient_candles");
 const p=(priceBody.prices??[]).find((x:any)=>x.instrument===symbol);
 if(!p||p.status!=="tradeable"||p.tradeable===false)throw new Error("oanda_instrument_not_tradeable");
 const quoteTime=Date.parse(String(p.time??""));const now=(deps.now??Date.now)();if(!Number.isFinite(quoteTime)||quoteTime>now+1000||now-quoteTime>30000)throw new Error("oanda_quote_stale");
 const levels=(items:any[])=>Array.isArray(items)?items.map(x=>[num(x.price),num(x.liquidity)] as [number,number]).filter(x=>x[0]>0&&x[1]>0):[];
 const bids=levels(p.bids),asks=levels(p.asks);
 let depth:Depth|null=null;
 if(bids.length&&asks.length){bids.sort((a,b)=>b[0]-a[0]);asks.sort((a,b)=>a[0]-b[0]);if(bids[0][0]<asks[0][0])depth={bids,asks};}
 if(!depth)throw new Error("oanda_executable_quote_unavailable");
 const lastPrice=(bids[0][0]+asks[0][0])/2;
 return {symbol,interval,candles,depth,provider:"oanda",fetchedAt:quoteTime,lastPrice,crossCheck:null,benchmark:null,failures:{}};
}
export const oandaConfigured=(env:OandaEnv)=>!!(env.OANDA_API_TOKEN&&env.OANDA_ACCOUNT_ID);
/** Every open trade with its attached take-profit, stop-loss and trailing orders, plus a mid price per instrument. */
export async function oandaOpenTrades(env:OandaEnv,deps:OandaDeps={}):Promise<{trades:any[];prices:Record<string,number>}>{
 const id=encodeURIComponent(env.OANDA_ACCOUNT_ID??""),trades:any[]=(await request(env,`/v3/accounts/${id}/openTrades`,{},deps)).trades??[],prices:Record<string,number>={};
 if(trades.length){
  const names=[...new Set(trades.map((t:any)=>String(t.instrument)))].join(",");
  const quoted=await request(env,`/v3/accounts/${id}/pricing?instruments=${encodeURIComponent(names)}`,{},deps).catch(()=>({prices:[]}));
  for(const p of quoted.prices??[]){const mid=(num(p.bids?.[0]?.price)+num(p.asks?.[0]?.price))/2;if(mid>0)prices[p.instrument]=mid;}
 }
 return {trades,prices};
}
export const oandaApi=(env:OandaEnv,path:string,init:RequestInit={},deps:OandaDeps={}):Promise<any>=>request(env,path,init,deps);
/** Reduce or close one trade. Its take-profit and stop-loss orders stay attached to what remains. */
/** Attach a trailing stop, or cancel a stop loss (`stopLoss: null`), on one open trade. */
export async function setOandaTradeOrders(env:OandaEnv,tradeId:string,patch:Record<string,unknown>,deps:OandaDeps={}):Promise<boolean>{
 const id=encodeURIComponent(env.OANDA_ACCOUNT_ID??"");
 await request(env,`/v3/accounts/${id}/trades/${encodeURIComponent(tradeId)}/orders`,{method:"PUT",body:JSON.stringify(patch)},deps);
 return true;
}
export async function closeOandaTrade(env:OandaEnv,tradeId:string,fraction:number,deps:OandaDeps={}){
 const id=encodeURIComponent(env.OANDA_ACCOUNT_ID??""),path=`/v3/accounts/${id}/trades/${encodeURIComponent(tradeId)}`;
 let units="ALL";
 if(fraction<1){
  const held=Math.abs(num((await request(env,path,{},deps)).trade?.currentUnits)),part=Math.floor(held*fraction);
  if(!(part>0))throw new Error("oanda_partial_size_below_one_unit");
  units=String(part);
 }
 await request(env,path+"/close",{method:"PUT",body:json({units})},deps);
}
export async function loadOandaAccount(env:OandaEnv,symbol?:string,deps:OandaDeps={}){
 const id=encodeURIComponent(env.OANDA_ACCOUNT_ID??"");
 const [body,positions]=await Promise.all([
  request(env,`/v3/accounts/${id}/summary`,{},deps),
  symbol ? request(env,`/v3/accounts/${id}/openPositions`,{},deps) : Promise.resolve({positions:[]}),
 ]);
 const a=body.account??{},currency=String(a.currency??"").toUpperCase();
 if(currency!=="USD")throw new Error("oanda_usd_account_required_for_current_risk_conversion");
 const equity=num(a.NAV??a.balance),available=num(a.marginAvailable);
 if(!(equity>0&&available>=0))throw new Error("oanda_account_values_unavailable");
 const p=(positions.positions??[]).find((x:any)=>x.instrument===symbol);
 const long=num(p?.long?.units??0),short=num(p?.short?.units??0);
 return {equityUsd:equity,availableUsd:available,positionQuantity:long>0?long:short<0?short:0};
}
export async function placeOandaLiveOrder(env:OandaEnv,body:any,deps:OandaDeps={}):Promise<Response>{
 const now=(deps.now??Date.now)(),at=new Date(now).toISOString(),kv=env.ETI_EXECUTION_LOG;
 const respond=(x:unknown,status=200)=>new Response(json(x),{status,headers:{"content-type":"application/json; charset=utf-8","cache-control":"no-store"}});
 if(body?.tradeSide!=="close"||body?.reduceOnly!==true)return respond({ok:false,error:"legacy_broker_entries_retired",broker_contacted:false},410);
 const instrument=String(body?.symbol??"").toUpperCase(),side=String(body?.side??"").toLowerCase(),type=String(body?.type??"limit").toLowerCase();
 const qty=num(body?.quantity),price=num(body?.limitPrice),reference=num(body?.referencePrice),oid=String(body?.clientOrderId??"");
 if(env.ETI_KILL_SWITCH==="true")return respond({ok:false,error:"execution_disabled",broker_contacted:false},423);
 if(env.OANDA_LIVE_ENABLED!=="true"||env.OANDA_EGRESS_VERIFIED!=="true"||env.OANDA_ENVIRONMENT==="practice")return respond({ok:false,error:env.OANDA_ENVIRONMENT==="practice"?"oanda_practice_account_not_live":"oanda_live_not_ready",broker_contacted:false},423);
 if(!env.OANDA_API_TOKEN||!env.OANDA_ACCOUNT_ID||!kv)return respond({ok:false,error:"oanda_credentials_or_audit_missing",broker_contacted:false},503);
 if(!isOandaInstrumentCode(instrument)||!["buy","sell"].includes(side)||!["limit","market"].includes(type)||!(qty>0)||!/^eti[a-f0-9]{8,32}$/i.test(oid)||body?.riskConfirmed!==true||!(reference>0))return respond({ok:false,error:"invalid_oanda_order"},400);
 if(type==="limit"&&!(price>0))return respond({ok:false,error:"invalid_limit_price"},400);
 const source=body?.executionSource;if(!source||!["manual_user","strategy","system","automation"].includes(source.actorType)||typeof source.actorId!=="string"||!source.actorId.trim()||typeof source.sourceName!=="string"||!source.sourceName.trim())return respond({ok:false,error:"execution_source_required"},400);
 const stamp=num(body?.referencePriceTimestamp),stampMs=stamp<1e12?stamp*1000:stamp;
 if(!(stampMs>0&&stampMs<=now&&now-stampMs<=30000))return respond({ok:false,error:"market_data_stale",broker_contacted:false},409);
 const max=num(env.ETI_OANDA_MAX_UNITS??"100000");if(!(max>0)||qty>max)return respond({ok:false,error:"oanda_units_limit",maxUnits:max},400);
 const account=encodeURIComponent(env.OANDA_ACCOUNT_ID);
 // Confirm the account actually lists this instrument before reserving an order identity.
 let spec:any;
 try{
  const catalogue=await request(env,`/v3/accounts/${account}/instruments`,{},deps);
  spec=(catalogue.instruments??[]).find((x:any)=>x.name===instrument);
 }catch(e){return respond({ok:false,error:"oanda_instrument_catalogue_unavailable",message:e instanceof Error?e.message:"catalogue unavailable",broker_contacted:false},503);}
 if(!spec)return respond({ok:false,error:"instrument_not_available_on_account",broker_contacted:false},422);
 const precision=Math.max(0,Math.min(8,Number(spec.tradeUnitsPrecision??0)));
 const units=Math.floor(qty*Math.pow(10,precision))/Math.pow(10,precision);
 if(!(units>=num(spec.minimumTradeSize??0))||units<=0)return respond({ok:false,error:"below_instrument_minimum",minimum:num(spec.minimumTradeSize??0)},422);
 if(Number.isFinite(num(spec.maximumOrderUnits))&&units>num(spec.maximumOrderUnits))return respond({ok:false,error:"instrument_maximum_units_exceeded",maximum:num(spec.maximumOrderUnits)},422);
 // Never add a second same-instrument exposure or duplicate pending order from a repeated dashboard submission.
 try{
  const [positionState,orderState]=await Promise.all([
   request(env,`/v3/accounts/${account}/openPositions`,{},deps),
   request(env,`/v3/accounts/${account}/openOrders`,{},deps),
  ]);
  const current=(positionState.positions??[]).find((p:any)=>p.instrument===instrument);
  const longUnits=num(current?.long?.units??0),shortUnits=num(current?.short?.units??0);
  const openPosition=longUnits!==0||shortUnits!==0;
  const pendingOrder=(orderState.orders??[]).some((o:any)=>o.instrument===instrument);
  if(pendingOrder || (openPosition && body?.tradeSide!=="close") || (!openPosition && body?.tradeSide==="close")){
   const reason=pendingOrder?"oanda_order_already_open":openPosition?"oanda_position_already_open":"no_matching_oanda_position_to_close";
   await kv.put("exec:live:blocked:"+at+":"+oid,json({outcome:"blocked",broker:"oanda",symbol:instrument,reason,at,executionSource:source}),{expirationTtl:90*86400});
   return respond({ok:false,error:reason,broker_contacted:false},409);
  }
  if(body?.tradeSide==="close"){
   if(body?.reduceOnly!==true)return respond({ok:false,error:"oanda_close_requires_reduce_only",broker_contacted:false},400);
   const closingLong=side==="sell",held=closingLong?longUnits:Math.abs(shortUnits);
   if(!(held>0))return respond({ok:false,error:"no_matching_oanda_position_to_close",broker_contacted:false},409);
   if(units>held)return respond({ok:false,error:"oanda_close_quantity_exceeds_position",heldUnits:held,broker_contacted:false},400);
  }
 }catch(e){return respond({ok:false,error:"oanda_open_exposure_check_failed",message:e instanceof Error?e.message:"open exposure check failed",broker_contacted:false},503);}
 const closing=body?.tradeSide==="close";
 // TPSL only: no stop loss is attached. A take profit is optional and sent only when it is past breakeven plus charges.
 const target=num(body?.plan?.tp1);
 if(!closing&&target>0&&(side==="buy"?target<=reference:target>=reference))return respond({ok:false,error:"invalid_take_profit_direction",broker_contacted:false},400);
 if(await kv.get("exec:live:id:"+oid))return respond({ok:false,error:"duplicate_client_order_id"},409);
 if(!closing){const stuck=await unresolvedUnknown(kv,"oanda");if(stuck)return respond({ok:false,error:"execution_unknown_pending",message:unknownMessage(stuck)},409);}
 await kv.put("exec:live:id:"+oid,"pending",{expirationTtl:90*86400});
 const recKey="exec:live:rec:"+at+":"+oid;
 const record=async(outcome:string,extra:Record<string,unknown>)=>{const row={outcome,broker:"oanda",environment:"live",mode:"live",symbol:instrument,side,quantity:units,clientOrderId:oid,at,executionSource:source,...extra};await kv.put(recKey,json(row),{expirationTtl:90*86400});await kv.put("exec:live:id:"+oid,outcome,{expirationTtl:90*86400});return row;};
 await record("unknown",{stage:"submitting"});
 const signedUnits=(side==="buy"?units:-units).toFixed(precision);
 try{
  let sent:any,fill:any=null,created:any=null;
  if(closing){
   const closeUnits=units.toFixed(precision);
   const closeBody:any=side==="sell"?{longUnits:closeUnits,longClientExtensions:{id:oid}}:{shortUnits:closeUnits,shortClientExtensions:{id:oid}};
   sent=await request(env,`/v3/accounts/${account}/positions/${encodeURIComponent(instrument)}/close`,{method:"PUT",body:json(closeBody)},deps);
   fill=sent.longOrderFillTransaction??sent.shortOrderFillTransaction??null;
   created=sent.longOrderCreateTransaction??sent.shortOrderCreateTransaction??null;
  }else{
   const order:any={type:type==="market"?"MARKET":"LIMIT",instrument,units:signedUnits,timeInForce:type==="market"?"FOK":"GTC",positionFill:"DEFAULT",clientExtensions:{id:oid},...(target>0&&beyondFloor(target,reference,side==="buy"?"long":"short",tpslConfig(env))?{takeProfitOnFill:{price:String(target),timeInForce:"GTC"}}:{})};
   if(type==="limit")order.price=String(price);
   sent=await request(env,`/v3/accounts/${account}/orders`,{method:"POST",body:json({order})},deps);
   fill=sent.orderFillTransaction??null;created=sent.orderCreateTransaction??null;
  }
  await record(fill?"filled":"accepted",{tradeSide:closing?"close":"open",brokerOrderId:created?.id??fill?.id??null,brokerStatus:fill?"FILLED":"ACCEPTED",brokerResponse:sent});
  return respond({ok:true,outcome:fill?"filled":"accepted",broker:"oanda",mode:"live",environment:"live",simulated:false,exchangeOrderPlaced:true,tradeSide:closing?"close":"open",brokerOrderId:created?.id??fill?.id??null,order:sent,symbol:instrument,side,quantity:units,executedAt:at,audit_recorded:true,notice:fill?(closing?"OANDA reported the position close fill.":"OANDA reported a fill."):"OANDA accepted the request; confirm final transaction status in account history."},201);
 }catch(e){
  const message=e instanceof Error?e.message:"oanda_request_failed";
  const definite=/oanda_http_4\d\d/.test(message);
  const result=await record(definite?"broker_rejected":"unknown",{stage:"order",error:message});
  return respond({ok:false,outcome:result.outcome,error:definite?"oanda_order_rejected":"oanda_order_outcome_unknown",message:definite?"OANDA rejected the order.":"Check OANDA order/transaction history before retrying; the client order ID remains reserved.",audit_recorded:true},502);
 }
}
