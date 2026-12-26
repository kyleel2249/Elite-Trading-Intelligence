import test from "node:test";
import assert from "node:assert/strict";
import { parseBatch, spotCandles, resetSpotCache } from "./spot.ts";

const body = { "EUR/USD": { values: [{ datetime: "2026-12-24 10:15:00", open: "1.1", high: "1.2", low: "1.0", close: "1.15" }, { datetime: "2026-12-24 10:00:00", open: "1", high: "1", low: "1", close: "1" }] }, "XAU/USD": { status: "error", message: "plan does not include this symbol" } };

test("spot candles are sorted oldest first and errors are per symbol", () => {
  const reply = parseBatch(body);
  assert.equal(reply.bars.EURUSDUSDT.length, 2);
  assert.ok(reply.bars.EURUSDUSDT[0][0] < reply.bars.EURUSDUSDT[1][0]);
  assert.match(reply.errors.XAUUSDT, /plan/);
});

test("spot candles need a key and are cached", async () => {
  resetSpotCache();
  await assert.rejects(spotCandles(undefined), /TWELVEDATA_API_KEY/);
  let calls = 0;
  const fetcher = (async () => { calls++; return new Response(JSON.stringify(body)); }) as typeof fetch;
  await spotCandles("k", fetcher, 1000);
  await spotCandles("k", fetcher, 2000);
  assert.equal(calls, 1);
});
