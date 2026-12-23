import test from "node:test";
import assert from "node:assert/strict";
import { prepareTicket } from "./controls.ts";

const proposal:any={symbol:"BTCUSDT",side:"buy",entry:100,stop:95,targets:[105,110,115]};
const risk:any={approved:true,sizing:{quantity:0.1,notionalUsd:10,riskUsd:0.5,riskPctOfEquity:0.5}};
const integrity:any={killSwitch:false,liveFlagSet:true,executionTokenConfigured:true,auditLogConfigured:true};

test("Bitget is a first-class agent execution ticket and is explicitly labelled live",()=>{
 const r=prepareTicket({request:{broker:"bitget",clientOrderId:"agent-order-0001",riskConfirmed:true},action:"BUY",proposal,risk,account:{equityUsd:1000,availableUsd:500,positionQuantity:0,dailyPnlPct:0,drawdownPct:0},integrity,maxOrderQuantity:1,decisionId:"decision-0001"});
 assert.equal(r.eligible,true);
 assert.equal(r.mode,"bitget_live");
 assert.equal(r.ticket?.broker,"bitget");
 assert.equal(r.ticket?.quantity,0.1);
 assert.equal(r.ticket?.type,"limit");
});

test("Bitget agent execution remains blocked without risk approval, account sizing or master prerequisites",()=>{
 const r=prepareTicket({request:{broker:"bitget",clientOrderId:"agent-order-0002",riskConfirmed:true},action:"BUY",proposal,risk:{...risk,approved:false},integrity:{...integrity,executionTokenConfigured:false},decisionId:"decision-0002"});
 assert.equal(r.eligible,false);
 assert.ok(r.blockers.includes("risk_not_approved"));
 assert.ok(r.blockers.includes("execution_token_not_configured"));
});

test("Bitget ticket rejects unconfirmed and malformed client order identities",()=>{
 const unconfirmed=prepareTicket({request:{broker:"bitget",clientOrderId:"agent-order-0003",riskConfirmed:false},action:"BUY",proposal,risk,integrity,decisionId:"decision-0003"});
 assert.ok(unconfirmed.blockers.includes("risk_confirmation_required"));
 const malformed=prepareTicket({request:{broker:"bitget",clientOrderId:"x",riskConfirmed:true},action:"BUY",proposal,risk,integrity,decisionId:"decision-0004"});
 assert.ok(malformed.blockers.includes("client_order_id_required"));
});

test("Bitget USDT futures tickets preserve short-side, leverage, margin and protective plan",()=>{
 const r=prepareTicket({request:{broker:"bitget",bitgetMarket:"usdt-futures",leverage:5,marginMode:"isolated",tradeSide:"open",riskConfirmed:true,clientOrderId:"agent-order-0005"},action:"SELL",proposal:{...proposal,side:"sell"},risk,account:{equityUsd:1000,availableUsd:500,positionQuantity:0},integrity,maxOrderQuantity:1,decisionId:"decision-0005"});
 assert.equal(r.eligible,true);
 assert.equal(r.ticket?.bitgetMarket,"usdt-futures");
 assert.equal(r.ticket?.side,"sell");
 assert.equal(r.ticket?.tradeSide,"open");
 assert.equal(r.ticket?.leverage,5);
 assert.equal(r.ticket?.plan?.stop,95);
});
test("Bitget spot sells still require existing inventory; futures sells can open shorts",()=>{
 const spot=prepareTicket({request:{broker:"bitget",bitgetMarket:"spot",clientOrderId:"agent-order-0006",riskConfirmed:true},action:"SELL",proposal:{...proposal,side:"sell"},risk,account:{equityUsd:1000,availableUsd:500,positionQuantity:0},integrity,decisionId:"decision-0006"});
 assert.ok(spot.blockers.includes("spot_short_not_supported"));
 const futures=prepareTicket({request:{broker:"bitget",bitgetMarket:"coin-futures",clientOrderId:"agent-order-0007",riskConfirmed:true},action:"SELL",proposal:{...proposal,side:"sell"},risk,account:{equityUsd:1000,availableUsd:500,positionQuantity:0},integrity,decisionId:"decision-0007"});
 assert.equal(futures.eligible,true);
});

import { normalizeBitgetAgentAccount } from "./route.ts";
test("Bitget live account normalizer requires exchange equity and uses futures positions for direction",()=>{
 const account=normalizeBitgetAgentAccount("usdt-futures","BTCUSDT",[{marginCoin:"USDT",accountEquity:"1250",available:"900"}],[{symbol:"BTCUSDT",holdSide:"short",total:"0.02"}],50000);
 assert.deepEqual(account,{equityUsd:1250,availableUsd:900,positionQuantity:-0.02});
 assert.equal(normalizeBitgetAgentAccount("usdt-futures","BTCUSDT",[{marginCoin:"USDT",available:"900"}],[]),undefined);
});

test("Bitget futures entries do not pyramid into an existing position",()=>{
 const existing=prepareTicket({request:{broker:"bitget",bitgetMarket:"usdt-futures",tradeSide:"open",clientOrderId:"agent-order-0010",riskConfirmed:true},action:"BUY",proposal,risk,account:{equityUsd:1000,availableUsd:500,positionQuantity:0.02},integrity,decisionId:"decision-0010"});
 assert.ok(existing.blockers.includes("futures_position_already_open"));
});
test("Bitget futures closes require a matching live position and reduce-only",()=>{
 const closeShort=prepareTicket({request:{broker:"bitget",bitgetMarket:"usdt-futures",tradeSide:"close",reduceOnly:true,clientOrderId:"agent-order-0008",riskConfirmed:true},action:"BUY",proposal:{...proposal,side:"buy"},risk,account:{equityUsd:1000,availableUsd:500,positionQuantity:-0.05},integrity,decisionId:"decision-0008"});
 assert.equal(closeShort.eligible,true);
 assert.equal(closeShort.ticket?.quantity,0.05);
 const noPosition=prepareTicket({request:{broker:"bitget",bitgetMarket:"usdt-futures",tradeSide:"close",reduceOnly:true,clientOrderId:"agent-order-0009",riskConfirmed:true},action:"BUY",proposal:{...proposal,side:"buy"},risk,account:{equityUsd:1000,availableUsd:500,positionQuantity:0},integrity,decisionId:"decision-0009"});
 assert.ok(noPosition.blockers.includes("no_matching_futures_position_to_close"));
});

test("Bitget coin-margined futures balances are converted to USD before risk sizing",()=>{
 const account=normalizeBitgetAgentAccount("coin-futures","BTCUSD",[{marginCoin:"BTC",accountEquity:"0.02",available:"0.015"}],[],50000);
 assert.deepEqual(account,{equityUsd:1000,availableUsd:750,positionQuantity:0});
});

test("OANDA closes only the matching live long or short position with reduce-only intent",()=>{
 const long=prepareTicket({request:{broker:"oanda",tradeSide:"close",reduceOnly:true,clientOrderId:"agent-oanda-close1",riskConfirmed:true},action:"SELL",proposal:{...proposal,symbol:"EUR_USD",side:"sell"},risk,account:{equityUsd:1000,availableUsd:500,positionQuantity:0.05},integrity,decisionId:"decision-oanda-close1"});
 assert.equal(long.eligible,true);assert.equal(long.ticket?.quantity,0.05);assert.equal(long.ticket?.tradeSide,"close");assert.equal(long.ticket?.plan,undefined);
 const short=prepareTicket({request:{broker:"oanda",tradeSide:"close",reduceOnly:true,clientOrderId:"agent-oanda-close2",riskConfirmed:true},action:"BUY",proposal:{...proposal,symbol:"EUR_USD",side:"buy"},risk,account:{equityUsd:1000,availableUsd:500,positionQuantity:-0.08},integrity,decisionId:"decision-oanda-close2"});
 assert.equal(short.eligible,true);assert.equal(short.ticket?.quantity,0.08);
});
test("OANDA close rejects missing opposite position and non-reduce-only requests",()=>{
 const noPosition=prepareTicket({request:{broker:"oanda",tradeSide:"close",reduceOnly:true,clientOrderId:"agent-oanda-close3",riskConfirmed:true},action:"SELL",proposal:{...proposal,side:"sell"},risk,account:{equityUsd:1000,availableUsd:500,positionQuantity:0},integrity,decisionId:"decision-oanda-close3"});
 assert.ok(noPosition.blockers.includes("no_matching_oanda_position_to_close"));
 const unsafe=prepareTicket({request:{broker:"oanda",tradeSide:"close",reduceOnly:false,clientOrderId:"agent-oanda-close4",riskConfirmed:true},action:"SELL",proposal:{...proposal,side:"sell"},risk,account:{equityUsd:1000,availableUsd:500,positionQuantity:0.1},integrity,decisionId:"decision-oanda-close4"});
 assert.ok(unsafe.blockers.includes("oanda_close_requires_reduce_only"));
});
test("OANDA execution reviews are classified as live and carry protective levels",()=>{
 const r=prepareTicket({request:{broker:"oanda",clientOrderId:"agent-oanda-001",riskConfirmed:true},action:"BUY",proposal,risk,account:{equityUsd:1000,availableUsd:500,positionQuantity:0},integrity,decisionId:"decision-oanda-001"});
 assert.equal(r.eligible,true);assert.equal(r.mode,"oanda_live");assert.equal(r.ticket?.plan?.stop,95);assert.equal(r.ticket?.plan?.tp1,105);
});
