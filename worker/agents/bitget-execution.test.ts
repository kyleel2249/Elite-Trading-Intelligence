import test from "node:test";
import assert from "node:assert/strict";
import { prepareTicket } from "./controls.ts";

const proposal:any={symbol:"XAUUSDT",side:"buy",entry:100,stop:95,targets:[105,110,115]};
const risk:any={approved:true,sizing:{quantity:0.1,notionalUsd:10,riskUsd:0.5,riskPctOfEquity:0.5}};
const integrity:any={killSwitch:false,liveFlagSet:true,auditLogConfigured:true};

test("Bitget is a first-class agent execution ticket and is explicitly labelled live",()=>{
 const r=prepareTicket({request:{broker:"bitget",clientOrderId:"agent-order-0001",riskConfirmed:true},action:"BUY",proposal,risk,account:{equityUsd:1000,availableUsd:500,positionQuantity:0,dailyPnlPct:0,drawdownPct:0},integrity,maxOrderQuantity:1,decisionId:"decision-0001"});
 assert.equal(r.eligible,true);
 assert.equal(r.mode,"bitget_live");
 assert.equal(r.ticket?.broker,"bitget");
 assert.equal(r.ticket?.bitgetMarket,"usdt-futures");
 assert.equal(r.ticket?.quantity,0.1);
 assert.equal(r.ticket?.type,"limit");
});

test("Bitget agent execution remains blocked without risk approval, account sizing or master prerequisites",()=>{
 const r=prepareTicket({request:{broker:"bitget",clientOrderId:"agent-order-0002",riskConfirmed:true},action:"BUY",proposal,risk:{...risk,approved:false},integrity:{...integrity,auditLogConfigured:false},decisionId:"decision-0002"});
 assert.equal(r.eligible,false);
 assert.ok(r.blockers.includes("risk_not_approved"));
 assert.ok(r.blockers.includes("audit_log_not_configured"));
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
test("only Bitget USDT futures are eligible for the three active portfolios",()=>{
 const spot=prepareTicket({request:{broker:"bitget",bitgetMarket:"spot",clientOrderId:"agent-order-0006",riskConfirmed:true} as any,action:"SELL",proposal:{...proposal,side:"sell"},risk,account:{equityUsd:1000,availableUsd:500,positionQuantity:0},integrity,decisionId:"decision-0006"});
 assert.ok(spot.blockers.includes("portfolio_contract_type_not_enabled"));
 const futures=prepareTicket({request:{broker:"bitget",bitgetMarket:"usdt-futures",clientOrderId:"agent-order-0007",riskConfirmed:true},action:"SELL",proposal:{...proposal,side:"sell"},risk,account:{equityUsd:1000,availableUsd:500,positionQuantity:0},integrity,decisionId:"decision-0007"});
 assert.equal(futures.eligible,true);
});

import { normalizeBitgetAgentAccount } from "./route.ts";
test("Bitget live account normalizer requires exchange equity and uses futures positions for direction",()=>{
 const account=normalizeBitgetAgentAccount("usdt-futures","XAUUSDT",[{marginCoin:"USDT",accountEquity:"1250",available:"900"}],[{symbol:"XAUUSDT",holdSide:"short",total:"0.02"}],50000);
 assert.deepEqual(account,{equityUsd:1250,availableUsd:900,positionQuantity:-0.02});
 assert.equal(normalizeBitgetAgentAccount("usdt-futures","XAUUSDT",[{marginCoin:"USDT",available:"900"}],[]),undefined);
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

test("retired Binance, Alpaca and OANDA brokers cannot create agent tickets",()=>{
 for (const broker of ["binance","alpaca","oanda"]) {
  const r=prepareTicket({request:{broker,clientOrderId:"agent-retired-001",riskConfirmed:true},action:"BUY",proposal,risk,account:{equityUsd:1000,availableUsd:500,positionQuantity:0},integrity,decisionId:"retired-"+broker});
  assert.equal(r.eligible,false,broker);
  assert.ok(r.blockers.includes("unsupported_broker"),broker);
 }
});
