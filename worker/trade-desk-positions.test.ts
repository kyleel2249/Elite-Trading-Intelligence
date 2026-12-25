import test from "node:test";
import assert from "node:assert/strict";
import entry from "./entry.ts";
import { MemoryKV } from "./algo/kv.ts";
import { KVPaperStore, PaperEngine } from "./algo/paper.ts";
import { liveTpsl } from "./trade-desk/positions.ts";

const token = "t".repeat(40);
const env = () => ({ BITGET_ACCOUNT_MODE: "classic", ETI_EXECUTION_LOG: new MemoryKV(), ETI_EXECUTION_TOKEN: token, BITGET_API_KEY: "k", BITGET_API_SECRET: "s", BITGET_SECRET_KEY: "s", BITGET_API_PASSPHRASE: "p", BITGET_PASSPHRASE: "p" }) as any;
const call = (e: any, body?: unknown, auth = token) => entry.fetch(new Request("https://x.test/api/command" + (body ? "" : "?mode=live"), { method: body ? "POST" : "GET", headers: { authorization: "Bearer " + auth, "content-type": "application/json" }, ...(body ? { body: JSON.stringify(body) } : {}) }), e);

const held = (posMode: string) => ({ symbol: "BTCUSDT", holdSide: "long", total: "0.5", openPriceAvg: "100", markPrice: "110", unrealizedPL: "5", marginSize: "10", leverage: "5", marginMode: "isolated", marginCoin: "USDT", posMode, cTime: String(Date.now() - 60_000) });
function exchange(posMode: string, plans: any[] | "fail", posted: any[]) {
  return (async (input: any, init?: any) => {
    const u = String(input.url ?? input), ok = (data: unknown) => new Response(JSON.stringify({ code: "00000", data }));
    if (init?.method === "POST") { posted.push({ path: new URL(u).pathname, body: JSON.parse(init.body) }); return ok({ orderId: "1" }); }
    if (u.includes("all-position")) return ok(u.includes("USDT-FUTURES") ? [held(posMode)] : []);
    if (u.includes("orders-plan-pending")) return plans === "fail" ? new Response("{}", { status: 403 }) : ok({ entrustedList: plans });
    if (u.includes("/market/contracts")) return ok([{ symbol: "BTCUSDT", volumePlace: "3", minTradeNum: "0.001" }]);
    if (u.includes("order/fills")) return ok({ fillList: [] });
    return ok([]);
  }) as typeof fetch;
}
async function withFetch(fake: typeof fetch, run: () => Promise<void>) {
  const real = globalThis.fetch; globalThis.fetch = fake;
  try { await run(); } finally { globalThis.fetch = real; }
}

test("TPSL status comes from the exchange orders, a stop loss is flagged, and unknown is never shown as none", () => {
  const p = { symbol: "BTCUSDT", openPriceAvg: "100" };
  const good = { symbol: "BTCUSDT", planType: "moving_plan", triggerPrice: "101", callbackRatio: "0.5" };
  const full = liveTpsl(p, [good], "long");
  assert.equal(full.state, "active"); assert.match(full.trailing, /Trails 0\.5% once price reaches 101/);
  assert.equal(liveTpsl(p, [{ ...good, callbackRatio: "2" }], "long").state, "none", "a trail that could exit at a loss is not a TPSL");
  assert.equal(liveTpsl(p, [good, { symbol: "BTCUSDT", planType: "loss_plan", triggerPrice: "90" }], "long").state, "partial");
  assert.equal(liveTpsl(p, [{ symbol: "BTCUSDT", planType: "pos_loss", posSide: "short", triggerPrice: "90" }], "long").state, "none");
  assert.equal(liveTpsl(p, null, "long").state, "unknown");
});

test("a live position carries exchange figures, TPSL and attention flags", async () => {
  await withFetch(exchange("one_way_mode", "fail", []), async () => {
    const state: any = await (await call(env())).json();
    const [p] = state.book.positions;
    assert.deepEqual([p.symbol, p.side, p.size, p.entry, p.mark, p.pnl, p.pnlPct, p.leverage, p.margin], ["BTCUSDT", "long", 0.5, 100, 110, 5, 50, 5, 10]);
    assert.equal(p.tpsl.state, "unknown");
    assert.ok(p.attention.length);
    assert.match(p.agent, /Not opened by this app/);
  });
});

test("partial close only reduces, uses the right side per position mode, and sends no TPSL change", async () => {
  for (const [posMode, expected] of [["one_way_mode", { side: "sell", reduceOnly: "YES", tradeSide: undefined }], ["hedge_mode", { side: "buy", reduceOnly: undefined, tradeSide: "close" }]] as const) {
    const posted: any[] = [];
    await withFetch(exchange(posMode, [], posted), async () => {
      const r = await call(env(), { action: "partial", symbol: "BTCUSDT", holdSide: "long", fraction: 0.25 });
      assert.equal(r.status, 200);
    });
    assert.equal(posted.length, 1);
    assert.equal(posted[0].path, "/api/v2/mix/order/place-order");
    const b = posted[0].body;
    assert.deepEqual({ side: b.side, reduceOnly: b.reduceOnly, tradeSide: b.tradeSide }, expected);
    assert.equal(b.size, "0.125");
    assert.ok(!Object.keys(b).some((k) => /preset|stop/i.test(k)));
  }
});

test("UTA partial close sells part of the long through /api/v3", async () => {
  const posted: any[] = [];
  const uta = (async (input: any, init?: any) => {
    const u = new URL(String(input.url ?? input)), ok = (data: unknown) => new Response(JSON.stringify({ code: "00000", data }));
    if (init?.method === "POST") { posted.push({ path: u.pathname, body: JSON.parse(init.body) }); return ok({ orderId: "1" }); }
    if (u.pathname === "/api/v3/position/current-position") return ok({ list: [{ symbol: "BTCUSDT", posSide: "long", total: "0.5", holdMode: "hedge_mode", marginMode: "isolated" }] });
    if (u.pathname === "/api/v3/account/settings") return ok({ holdMode: "hedge_mode" });
    if (u.pathname.endsWith("/market/contracts")) return ok([{ volumePlace: "3", minTradeNum: "0.001" }]);
    return ok([]);
  }) as typeof fetch;
  await withFetch(uta, async () => {
    const r = await call({ ...env(), BITGET_ACCOUNT_MODE: "uta" }, { action: "partial", symbol: "BTCUSDT", holdSide: "long", fraction: 0.25 });
    assert.equal(r.status, 200);
  });
  assert.equal(posted[0].path, "/api/v3/trade/place-order");
  assert.deepEqual([posted[0].body.side, posted[0].body.posSide, posted[0].body.qty], ["sell", "long", "0.125"]);
});

test("partial close needs the API token and a part, not the whole", async () => {
  assert.equal((await call(env(), { action: "partial", symbol: "BTCUSDT", holdSide: "long", fraction: 0.5 }, "bad")).status, 401);
  assert.equal((await call(env(), { action: "partial", symbol: "BTCUSDT", holdSide: "long", fraction: 1 })).status, 400);
  assert.equal((await call(env(), { action: "partial", symbol: "BTCUSDT", holdSide: "long", fraction: 7 })).status, 400);
});

test("closing part of a signal-engine position leaves its stop and targets as they were", async () => {
  const kv = new MemoryKV(), store = new KVPaperStore(kv as any);
  const targets = [{ label: "TP1", price: 110, fraction: 0.4, hit: false }];
  await store.save({ equity: 1000, positions: [{ clientOrderId: "a", symbol: "BTCUSDT", direction: 1, qty: 2, remainingQty: 2, entry: 100, stop: 95, initialStop: 95, hitTargets: 0, highWater: 100, trailDistance: 3, targets, realizedPnl: 0, fees: 0, slippage: 0, openedAt: 1, engine: "swift", confidence: 1 } as any], closed: [], orderIds: [], lastStopOut: {}, killSwitch: false, dayKey: "x", dayStartEquity: 1000, version: 1 });
  const engine = await PaperEngine.create(store);
  assert.equal(await engine.closeManual("a", 105, 0.5), true);
  const [p] = (await store.load())!.positions;
  assert.deepEqual([p.remainingQty, p.stop, p.targets], [1, 95, targets]);
});

test("closed-trade history is readable, so live realised P&L and win rate are real", async () => {
  const base = exchange("one_way_mode", [], []);
  const fake = (async (input: any, init?: any) => String(input.url ?? input).includes("history-position")
    ? new Response(JSON.stringify({ code: "00000", data: { list: [{ symbol: "BTCUSDT", holdSide: "long", netProfit: "3", openAvgPrice: "1", closeAvgPrice: "2", utime: String(Date.now()) }] } }))
    : base(input, init)) as typeof fetch;
  await withFetch(fake, async () => {
    const state: any = await (await call(env())).json();
    assert.deepEqual([state.book.account.realized, state.book.account.winRate], [3, 100]);
    assert.doesNotMatch(String(state.book.error ?? ""), /allowlist/);
  });
});
