import test from "node:test";
import assert from "node:assert/strict";
import { ACTIVE_TRADING_AGENT_IDS, TRADING_PORTFOLIOS, TRADING_SYMBOLS, isAllowedPortfolioSymbol, portfolioForSymbol, tradingAssignment } from "./portfolio-config.ts";
import { AGENT_ROSTER } from "./types.ts";

test("the production trading universe contains exactly Gold, GBP and EUR", () => {
  assert.deepEqual(TRADING_SYMBOLS, ["XAUUSDT", "GBPUSDUSDT", "EURUSDUSDT"]);
  assert.equal(isAllowedPortfolioSymbol("XAUUSDT"), true);
  assert.equal(isAllowedPortfolioSymbol("GBPUSDUSDT"), true);
  assert.equal(isAllowedPortfolioSymbol("EURUSDUSDT"), true);
  for (const symbol of ["BTCUSDT", "ETHUSDT", "SOLUSDT", "USDJPYUSDT", "XAGUSDT"]) {
    assert.equal(isAllowedPortfolioSymbol(symbol), false);
  }
});

test("each portfolio has one pair-specific strategy and exactly two dedicated directional agents", () => {
  assert.equal(ACTIVE_TRADING_AGENT_IDS.length, 6);
  assert.equal(AGENT_ROSTER.length, 6);
  assert.deepEqual(AGENT_ROSTER.map((a) => a.id), ACTIVE_TRADING_AGENT_IDS);
  assert.equal(new Set(ACTIVE_TRADING_AGENT_IDS).size, 6);
  for (const p of TRADING_PORTFOLIOS) {
    const day = tradingAssignment(p.symbol, "day_trading");
    const scalp = tradingAssignment(p.symbol, "scalping");
    assert.equal(day?.strategy, p.strategy);
    assert.equal(scalp?.strategy, p.strategy);
    assert.equal(day?.interval, "15m");
    assert.equal(scalp?.interval, "1m");
    assert.equal(day?.side, "BUY");
    assert.equal(day?.role, "day_trader");
    assert.equal(scalp?.side, "SELL");
    assert.equal(scalp?.role, "scalper");
    assert.notEqual(day?.agentId, scalp?.agentId);
  }
});

test("unknown symbols cannot resolve to a trading portfolio", () => {
  assert.equal(portfolioForSymbol("BTCUSDT"), null);
  assert.equal(tradingAssignment("BTCUSDT", "day_trading"), null);
});
