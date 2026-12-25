import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { build } from "../scripts/build-demo.mjs";
import { DEMO_HTML, DEMO_CSP } from "./demo-page.ts";
import worker from "./root.ts";

const file = (p: string) => readFileSync(new URL("../" + p, import.meta.url), "utf8");
const E = new Function(file("demo/src/engine.js") + "return DemoEngine;")();
const XAU = E.FALLBACK_SPECS.XAUUSDT;
const q = (price: number, at = 1000) => ({ bid: price, ask: price, at });
const tick = (price: number, at = 2000) => ({ lo: price, hi: price, open: price, bid: price, ask: price, mlo: price, mhi: price, at });
const order = (o: object = {}) => ({ sym: "XAUUSDT", side: "long", type: "market", qty: 1, lev: 5, ...o });

test("demo: generated files match demo/src", () => {
  const out = build();
  assert.equal(file("demo/sigmael-demo.html"), out.html, "run npm run build:demo");
  assert.equal(file("worker/demo-page.ts"), out.module, "run npm run build:demo");
});

test("demo: /demo is served without any binding or secret", async () => {
  const res = await worker.fetch(new Request("https://x.test/demo"), {});
  assert.equal(res.status, 200);
  assert.equal(res.headers.get("content-security-policy"), DEMO_CSP);
  assert.equal(await res.text(), DEMO_HTML);
  assert.doesNotMatch(DEMO_HTML, /ACCESS-(KEY|SIGN|PASSPHRASE)|\/api\/v2\/mix\/order|innerHTML/);
});

test("demo: market order, fees, stop loss and take profit", () => {
  const S = E.fresh();
  assert.equal(E.place(S, XAU, order({ sl: 3900, tp: 4200 }), q(4000), 1000).ok, true);
  assert.ok(Math.abs(S.cash - (10000 - 800 - 2.4)) < 1e-9);
  E.step(S, XAU, "XAUUSDT", tick(3890));
  assert.equal(S.pos.length, 0);
  assert.equal(S.hist[0].why, "Stop loss");
  assert.ok(Math.abs(S.cash - (10000 + S.hist[0].net)) < 1e-9);
  E.place(S, XAU, order({ side: "short", tp: 3900 }), q(4000), 1000);
  E.step(S, XAU, "XAUUSDT", tick(3880));
  assert.equal(S.hist[0].why, "Take profit");
  assert.ok(S.hist[0].net > 0);
});

test("demo: limit orders hold funds, fill and cancel without losing money", () => {
  const S = E.fresh();
  E.place(S, XAU, order({ type: "limit", limit: 3900 }), q(4000), 1000);
  assert.equal(S.ord.length, 1);
  assert.ok(Math.abs(E.account(S, {}).equity - 10000) < 1e-9);
  E.cancel(S, S.ord[0]);
  assert.equal(S.cash, 10000);
  E.place(S, XAU, order({ type: "limit", limit: 3900 }), q(4000), 1000);
  E.step(S, XAU, "XAUUSDT", tick(3899));
  assert.equal(S.pos[0].entry, 3900);
});

test("demo: liquidation loses only the isolated margin", () => {
  const S = E.fresh();
  E.place(S, XAU, order({ lev: 50 }), q(4000), 1000);
  E.step(S, XAU, "XAUUSDT", tick(3800));
  assert.equal(S.hist[0].why, "Liquidated");
  assert.ok(Math.abs(S.cash - (10000 - 80 - 2.4)) < 1e-9);
});

test("demo: partial close keeps the books balanced", () => {
  const S = E.fresh();
  E.place(S, XAU, order(), q(4000), 1000);
  E.close(S, XAU, S.pos[0], 4100, "Partial close", false, 0.5);
  E.close(S, XAU, S.pos[0], 4100, "Closed");
  const net = E.stats(S).net;
  assert.ok(Math.abs(S.cash - (10000 + net)) < 1e-9);
  assert.equal(E.stats(S).trades, 2);
  assert.equal(E.stats(S).winRate, 100);
});

test("demo: invalid orders and protection are refused", () => {
  const S = E.fresh();
  for (const bad of [{ qty: 0.001 }, { lev: 1000 }, { lev: 1.5 }, { sl: 4100 }, { tp: 3900 }, { qty: 1000 }, { type: "limit" }])
    assert.equal(E.place(S, XAU, order(bad), q(4000), 1000).ok, false, JSON.stringify(bad));
  assert.equal(E.place(S, XAU, order(), q(4000, 1000), 20_000).ok, false, "stale price");
  assert.equal(S.cash, 10000);
  E.place(S, XAU, order(), q(4000), 1000);
  assert.equal(E.protect(S.pos[0], 0, 4100, 4000).ok, false);
  assert.equal(E.protect(S.pos[0], 4100, 3900, 4000).ok, true);
});

test("demo: risk sizing never risks more than asked", () => {
  const size = E.sizeFor(XAU, 10000, 1, 4000, 3960);
  assert.ok(size > 0);
  assert.ok(size * (40 + (4000 + 3960) * 0.0006) <= 100);
});

test("demo: funding is charged to longs and recorded", () => {
  const S = E.fresh();
  E.place(S, XAU, order(), q(4000), 1000, 5000);
  const before = S.pos[0].margin;
  E.funding(S, "XAUUSDT", { next: 5000, every: 28_800_000 }, 4000, 0.0001, 6000);
  assert.ok(Math.abs(before - S.pos[0].margin - 0.4) < 1e-9);
  assert.equal(S.hist[0].why, "Funding");
});

test("demo: agents keep their direction, trade once per candle and hold one position", () => {
  const candles = (step: number) => Array.from({ length: 60 }, (_, i) => {
    const c = 4000 + i * step + (i % 2 ? 1.5 : -1.5) * Math.abs(step);
    return { t: i * 60000, o: c, h: c + 2, l: c - 2, c };
  });
  const day = E.AGENTS.find((a: any) => a.id === "XAUUSDT:day"), scalp = E.AGENTS.find((a: any) => a.id === "XAUUSDT:scalp");
  assert.equal(E.AGENTS.length, 6);
  const up = candles(2), down = candles(-2);
  assert.equal(E.signal(scalp, up).go, false);
  assert.equal(E.signal(day, down).go, false);
  for (const [agent, k] of [[day, up], [scalp, down]] as const) {
    const S = E.fresh(), now = 60 * 60000, price = k[59].c;
    assert.equal(E.signal(agent, k).go, true, E.signal(agent, k).reason);
    assert.equal(E.runAgent(S, XAU, agent, k, q(price, now), { XAUUSDT: price }, now).acted, true);
    assert.equal(E.runAgent(S, XAU, agent, k, q(price, now), { XAUUSDT: price }, now).acted, false);
    assert.equal(S.pos.length, 1);
    assert.equal(S.pos[0].side, agent.side);
  }
});

test("demo: old accounts load, damaged ones are rejected, CSV cannot carry formulas", () => {
  const old = { cash: 9000, pos: [], ord: [], hist: [], seen: 1 };
  assert.deepEqual(E.revive(old).agents, {});
  assert.equal(E.revive({ cash: 1, pos: [{}], ord: [], hist: [] }), null);
  assert.equal(E.revive({ cash: "1" }), null);
  const S = E.fresh();
  S.hist.push({ t: 0, sym: "=cmd()", side: "long", qty: 1, price: 1, why: "Closed", net: -5 });
  assert.match(E.csv(S), /,'=cmd\(\),/);
  assert.match(E.csv(S), /,-5,/);
});

test("demo: simulated candles are well formed", () => {
  let n = 0; const rnd = () => ((n = (n * 9301 + 49297) % 233280) / 233280);
  const k = E.history("XAUUSDT", 4000, 60000, 50, 10_000_000, rnd);
  assert.equal(k.length, 50);
  assert.equal(k[49].c, 4000);
  assert.ok(k.every((x: any) => x.h >= Math.max(x.o, x.c) && x.l <= Math.min(x.o, x.c)));
  E.addTick(k, 4010, 60000, 10_060_000);
  assert.equal(k.at(-1).c, 4010);
});
