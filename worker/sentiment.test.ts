import test from "node:test";
import assert from "node:assert/strict";
import { classify, currenciesIn, pairOrientation, scoreText } from "./analysis/sentiment-model.ts";
import { assessSentiment, polarity, scoreItem, type NewsItem } from "./analysis/sentiment.ts";
import { sentimentOpts, handleAnalysis } from "./analysis/api.ts";
import { DEV, type Row } from "./analysis/bench/sentiment-dev.ts";
import { HELDOUT } from "./analysis/bench/sentiment-heldout.ts";

const NOW = Date.UTC(2026, 10, 9, 12), HR = 3600000, s = (t: string, c: Parameters<typeof scoreText>[1] = {}) => scoreText(t, c).score;
const item = (id: string, title: string, source: string, sourceType: NewsItem["sourceType"], ago: number): NewsItem => ({ id, title, source, sourceType, publishedAt: new Date(NOW - ago * HR).toISOString() });

test("model: negation, intensity, hedging, questions and neutral cues behave", () => {
  assert.ok(s("Company posts strong profit growth") > 0.4); assert.ok(s("Company posts weak results") < -0.2);
  assert.ok(s("Company fails to beat estimates") < s("Company beats estimates"), "negation flips"); assert.ok(s("Shares fall sharply") < s("Shares fall slightly"), "intensifier vs diminisher");
  assert.ok(Math.abs(s("Stock could surge if approval is granted")) < 0.2, "hedged claims are discounted"); assert.ok(Math.abs(s("Will bitcoin crash below $50,000?")) < 0.15, "questions carry no sentiment");
  assert.ok(Math.abs(s("Developers release routine security patch")) < 0.15); assert.ok(Math.abs(s("Network upgrade scheduled for next month")) < 0.15, "'upgrade' is not a rating upgrade here");
  assert.equal(scoreText("Network upgrade scheduled for next month").neutralCue, true);
});
test("model: clause structure and market-reaction cues decide mixed headlines", () => {
  assert.ok(s("Shares rise despite weak earnings as outlook improves") > 0.15, "'despite' clause counts less"); assert.ok(s("Company beats profit forecast but shares sink on cautious outlook") < -0.15, "'but' clause dominates");
  assert.ok(s("Shares fall after company beats earnings estimates on weak guidance") < -0.15, "the market reaction outweighs the news words");
  assert.ok(s("Probe ends with no charges against firm") > 0.15, "resolution phrases beat the scary word");
});
test("model: adverse nouns invert move words (falling unemployment is good news)", () => {
  assert.ok(s("Unemployment falls to lowest since 2019", { cls: "macro" }) > 0.15); assert.ok(s("Jobless claims jump to highest level in a year", { cls: "macro" }) < -0.15);
  assert.ok(s("Bond yields spike, equities sell off", { cls: "macro" }) < -0.15); assert.ok(s("Inflation cools to two-year low, stocks rally", { cls: "macro" }) > 0.15);
});
test("model: the same policy news is read differently for currencies and equities", () => {
  const h = "Fed signals more rate hikes"; assert.ok(s(h, { cls: "fx", ccy: "USD" }) > 0.3, "hikes strengthen the currency"); assert.ok(s(h, { cls: "equity" }) < -0.2, "hikes hurt equities");
  const c = "ECB cuts rates by 25 basis points"; assert.ok(s(c, { cls: "fx", ccy: "EUR" }) < -0.3); assert.ok(s(c, { cls: "equity" }) > 0.2);
});
test("FX pair orientation: a headline about the quote currency counts AGAINST the pair; ambiguous ones are not scored", () => {
  assert.deepEqual(currenciesIn("ECB cuts rates; euro slides"), ["EUR"]); assert.equal(pairOrientation("Euro rallies on strong data", "EUR", "USD").sign, 1); assert.equal(pairOrientation("Dollar rallies on strong payrolls", "EUR", "USD").sign, -1);
  assert.equal(pairOrientation("Euro and dollar both fall", "EUR", "USD").sign, 0); assert.equal(pairOrientation("Oil rises", "EUR", "USD").sign, 0);
  const o = sentimentOpts("EURUSD", "fx"); assert.deepEqual(o.fxPair, { base: "EUR", quote: "USD" });
  const usdUp = scoreItem(item("1", "US payrolls beat forecasts, dollar rallies", "Wire", "wire", 1), o), eurUp = scoreItem(item("2", "Eurozone growth surprises to the upside, euro gains", "Wire", "wire", 1), o);
  assert.ok(usdUp.score < -0.2, "USD strength is bearish EURUSD"); assert.ok(eurUp.score > 0.2, "EUR strength is bullish EURUSD"); assert.equal(scoreItem(item("3", "Oil prices climb", "Wire", "wire", 1), o).score, 0);
  assert.equal(sentimentOpts("AAPL", "stock").cls, "equity"); assert.equal(sentimentOpts("BTCUSDT", "crypto").fxPair, undefined);
});
test("engine uses v2 end to end: FX-pair news nets out correctly and low-confidence items weigh less", () => {
  const a = assessSentiment("EURUSD", [item("1", "US payrolls beat forecasts, dollar rallies", "Fed wire", "wire", 2), item("2", "Fed signals more rate hikes as inflation stays hot", "Reg", "central_bank", 3)], NOW, sentimentOpts("EURUSD", "fx"));
  assert.equal(a.report.stance, "bearish", "USD-positive news is bearish for EURUSD"); assert.equal(a.leads.length, 2);
});

// ---- benchmark regression guards (these are the numbers published in the docs) ----
const acc = (rows: Row[], f: (r: Row) => "p" | "n" | "0") => rows.filter(r => f(r) === r.label).length / rows.length;
const v1 = (r: Row) => classify(polarity(r.text).score), v2 = (r: Row) => classify(scoreText(r.text, { cls: r.cls, ccy: r.ccy }).score);
test("benchmark: v2 decisively beats the legacy lexicon on the FROZEN held-out set (and the dev/held-out gap is reported, not hidden)", () => {
  const dev = acc(DEV, v2), ho = acc(HELDOUT, v2), base = acc(HELDOUT, v1);
  assert.ok(HELDOUT.length >= 70 && DEV.length >= 80); assert.ok(ho >= 0.7, `held-out accuracy ${ho.toFixed(3)} fell below 0.70`); assert.ok(ho - base >= 0.25, `v2 (${ho.toFixed(3)}) must beat v1 (${base.toFixed(3)}) by 25 points`);
  assert.ok(dev - ho > 0.1, "dev accuracy exceeding held-out by >10 points is the documented overfit gap: if this fails, the held-out set was probably tuned on");
});

test("sentiment is deterministic and has no model dependency", () => {
  const news = [item("1", "Exchange hacked, $300 million stolen as token plunges", "Wire", "wire", 2), item("2", "Lender files for Chapter 11 after losses", "Reg", "regulator", 3)];
  const a = assessSentiment("TKN", news, NOW, { cls: "crypto" });
  const b = assessSentiment("TKN", news, NOW, { cls: "crypto" });
  assert.deepEqual(a, b); assert.equal(a.report.stance, "bearish");
  assert.doesNotMatch(a.report.methodology ?? "", /Workers AI|LLM|second opinion/i);
});
test("news analysis API exposes deterministic configuration and never advertises a model binding", async () => {
  const env = { ETI_ANALYSIS_PLAN: "paid" } as any;
  const r = await handleAnalysis(new Request("https://eti.test/api/analysis"), env);
  const j = await r.json() as any;
  assert.equal(r.status, 200); assert.equal(j.configured.SENTIMENT_AI, undefined);
  assert.equal(j.submitsOrder, false);
});
