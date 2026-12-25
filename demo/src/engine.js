/* Sigmael demo engine: account, orders, risk, indicators, agents and simulated prices. No DOM, no network. */
var DemoEngine = (function () {
  "use strict";
  var START = 10000;
  var SYMS = ["XAUUSDT", "GBPUSDUSDT", "EURUSDUSDT"];
  var CLOSES = { "Closed": 1, "Partial close": 1, "Stop loss": 1, "Take profit": 1, "Liquidated": 1 };
  /* Assumed contract rules, used only until real Bitget rules have been read once. */
  var FALLBACK_SPECS = {
    XAUUSDT: { pricePlace: "2", sizeMultiplier: "0.01", minTradeNum: "0.01", maxLever: "100", minTradeUSDT: "5", takerFeeRate: "0.0006", makerFeeRate: "0.0002", tiers: [] },
    GBPUSDUSDT: { pricePlace: "5", sizeMultiplier: "1", minTradeNum: "1", maxLever: "100", minTradeUSDT: "5", takerFeeRate: "0.0006", makerFeeRate: "0.0002", tiers: [] },
    EURUSDUSDT: { pricePlace: "5", sizeMultiplier: "1", minTradeNum: "1", maxLever: "100", minTradeUSDT: "5", takerFeeRate: "0.0006", makerFeeRate: "0.0002", tiers: [] }
  };
  /* Starting levels for simulated prices: Bitget futures last prices on 25 December 2026. Not current quotes. */
  var ANCHORS = { XAUUSDT: 3645.57, GBPUSDUSDT: 1.2792, EURUSDUSDT: 1.0714 };
  var VOL = { XAUUSDT: 0.0007, GBPUSDUSDT: 0.00025, EURUSDUSDT: 0.0002 };
  var AGENTS = [];
  SYMS.forEach(function (s) {
    AGENTS.push({ id: s + ":day", sym: s, role: "Day trader", side: "long", gran: "15m", ms: 900000 });
    AGENTS.push({ id: s + ":scalp", sym: s, role: "Scalper", side: "short", gran: "1m", ms: 60000 });
  });

  function fresh() { return { cash: START, pos: [], ord: [], hist: [], seen: Date.now(), agents: {}, sim: {} }; }
  /* Accepts a stored or imported account; returns null if it is not a usable one. Older accounts gain the new fields. */
  function revive(v) {
    var num = function (x) { return typeof x === "number" && isFinite(x); };
    var trade = function (x) { return x && SYMS.indexOf(x.sym) >= 0 && (x.side === "long" || x.side === "short") && num(x.qty) && x.qty > 0; };
    if (!v || !num(v.cash) || !Array.isArray(v.pos) || !Array.isArray(v.ord) || !Array.isArray(v.hist)) return null;
    if (!v.pos.every(function (p) { return trade(p) && num(p.entry) && p.entry > 0 && num(p.margin) && num(p.margin0) && num(p.fees); })) return null;
    if (!v.ord.every(function (o) { return trade(o) && num(o.price) && o.price > 0 && num(o.hold) && num(o.lev) && o.lev >= 1; })) return null;
    if (!v.hist.every(function (h) { return h && num(h.t) && num(h.net); })) return null;
    if (!v.agents || typeof v.agents !== "object") v.agents = {};
    if (!v.sim || typeof v.sim !== "object") v.sim = {};
    if (!num(v.seen)) v.seen = Date.now();
    return v;
  }
  function dir(p) { return p.side === "long" ? 1 : -1; }
  function rate(c, k, d) { var v = Number(c && c[k]); return v > 0 ? v : d; }
  function tier(c, notional) {
    var t = (c && c.tiers) || [];
    for (var i = 0; i < t.length; i++) if (notional <= Number(t[i].endUnit)) return t[i];
    return t.length ? t[t.length - 1] : null;
  }
  function mmr(c, notional) { var t = tier(c, notional), v = t ? Number(t.keepMarginRate) : 0; return v > 0 ? v : 0.005; }
  function maxLever(c, notional) { var t = tier(c, notional), a = Number(c.maxLever), b = t ? Number(t.leverage) : 0; return b > 0 ? Math.min(a, b) : a; }
  function liq(p, c) {
    var m = mmr(c, p.qty * p.entry) + rate(c, "takerFeeRate", 0.0006), d = dir(p);
    return (p.entry * p.qty - d * p.margin) / (p.qty * (1 - d * m));
  }
  function log(S, o) { if (o.t === undefined) o.t = Date.now(); S.hist.unshift(o); S.hist = S.hist.slice(0, 500); }
  function round8(n) { return Number(n.toFixed(8)); }
  function floorStep(q, step) { return round8(Math.floor(q / step + 1e-9) * step); }

  /* Closes all of a position, or part of it when qty is smaller than the position. */
  function close(S, c, p, price, why, maker, qty) {
    var i = S.pos.indexOf(p); if (i < 0) return null;
    var q = qty && qty < p.qty ? qty : p.qty, part = q / p.qty;
    var margin = p.margin * part, margin0 = p.margin0 * part, fees = p.fees * part;
    var fee = price * q * rate(c, maker ? "makerFeeRate" : "takerFeeRate", 0.0006), pnl = (price - p.entry) * q * dir(p);
    var back = why === "Liquidated" ? 0 : Math.max(0, margin + pnl - fee);
    S.cash += back;
    var entry = { sym: p.sym, side: p.side, qty: q, price: price, why: why, net: back - margin0 - fees, agent: p.agent || "" };
    if (part === 1) S.pos.splice(i, 1);
    else { p.qty = round8(p.qty - q); p.margin -= margin; p.margin0 -= margin0; p.fees -= fees; }
    log(S, entry); return entry;
  }
  function fill(S, c, o, price, maker, fundNext) {
    var fee = price * o.qty * rate(c, maker ? "makerFeeRate" : "takerFeeRate", 0.0006), margin = price * o.qty / o.lev;
    S.cash += (o.hold || 0) - margin - fee;
    var agent = o.agent || "";
    var p = S.pos.filter(function (x) { return x.sym === o.sym && x.side === o.side && (x.agent || "") === agent; })[0];
    if (p) {
      p.entry = (p.entry * p.qty + price * o.qty) / (p.qty + o.qty); p.qty = round8(p.qty + o.qty);
      p.margin += margin; p.margin0 += margin; p.fees += fee; if (o.tp) p.tp = o.tp; if (o.sl) p.sl = o.sl;
    } else S.pos.push({ sym: o.sym, side: o.side, qty: o.qty, entry: price, margin: margin, margin0: margin, fees: fee, tp: o.tp, sl: o.sl, t: o.t, fund: fundNext || 0, agent: agent });
    log(S, { sym: o.sym, side: o.side, qty: o.qty, price: price, why: maker ? "Limit filled" : "Opened", net: -fee, agent: agent });
  }
  /* One price step. lo/hi cover a whole candle during catch-up and are equal for live ticks. Liquidation and stop are checked before profit. */
  function step(S, c, s, q, fundNext) {
    S.ord.slice().forEach(function (o) {
      if (o.sym !== s || o.t > q.at) return;
      var long = o.side === "long";
      var ask = q.ask === null || q.ask === undefined ? q.lo : q.ask, bid = q.bid === null || q.bid === undefined ? q.hi : q.bid;
      if (long ? ask <= o.price : bid >= o.price) { S.ord.splice(S.ord.indexOf(o), 1); fill(S, c, o, o.price, true, fundNext); }
    });
    S.pos.slice().forEach(function (p) {
      if (p.sym !== s || p.t > q.at) return;
      var long = p.side === "long", l = liq(p, c);
      if (long ? q.mlo <= l : q.mhi >= l) close(S, c, p, l, "Liquidated");
      else if (p.sl && (long ? q.lo <= p.sl : q.hi >= p.sl)) close(S, c, p, long ? Math.min(p.sl, q.open) : Math.max(p.sl, q.open), "Stop loss");
      else if (p.tp && (long ? q.hi >= p.tp : q.lo <= p.tp)) close(S, c, p, p.tp, "Take profit");
    });
  }
  function funding(S, s, fd, mark, fr, now) {
    if (!fd) return;
    S.pos.forEach(function (p) {
      if (p.sym !== s) return;
      if (!p.fund) p.fund = fd.next;
      var n = 0;
      while (p.fund && now >= p.fund && n < 100) {
        var pay = p.qty * mark * fr * dir(p);
        p.margin -= pay; p.fund += fd.every; n++;
        log(S, { sym: s, side: p.side, qty: p.qty, price: mark, why: "Funding", net: -pay, agent: p.agent || "" });
      }
    });
  }
  /* Validates and places an order. Returns {ok, message}. quote = {bid, ask, at}. */
  function place(S, c, o, quote, now, fundNext) {
    var no = function (m) { return { ok: false, message: m }; };
    if (!c || !quote || now - quote.at > 10000) return no("Waiting for a fresh price.");
    var qty = o.qty, lev = o.lev, long = o.side === "long", mkt = long ? quote.ask : quote.bid;
    var px = o.type === "limit" ? o.limit : mkt, tp = o.tp || 0, sl = o.sl || 0;
    var mult = Number(c.sizeMultiplier), min = Number(c.minTradeNum), minU = Number(c.minTradeUSDT) || 0;
    if (!(qty >= min) || Math.abs(qty / mult - Math.round(qty / mult)) > 1e-6) return no("Size must be at least " + min + " in steps of " + mult + ".");
    if (!(px > 0)) return no("Enter a limit price.");
    var max = maxLever(c, qty * px);
    if (!(Math.floor(lev) === lev && lev >= 1 && lev <= max)) return no("Leverage must be a whole number from 1 to " + max + " for this size.");
    if (qty * px < minU) return no("Order value must be at least " + minU + " USDT.");
    var d = long ? 1 : -1;
    if (tp && (tp - px) * d <= 0) return no("Take profit is on the wrong side of the price.");
    if (sl && (px - sl) * d <= 0) return no("Stop loss is on the wrong side of the price.");
    var marketable = o.type !== "limit" || (long ? px >= mkt : px <= mkt), at = marketable ? mkt : px;
    var need = at * qty / lev + at * qty * rate(c, "takerFeeRate", 0.0006);
    if (need > S.cash) return no("Not enough available balance: " + need.toFixed(2) + " USDT needed.");
    var order = { id: String(now) + Math.random(), sym: o.sym, side: o.side, qty: qty, lev: lev, price: at, tp: tp, sl: sl, t: now, agent: o.agent || "" };
    if (marketable) { fill(S, c, order, mkt, false, fundNext); return { ok: true, message: "Filled at " + mkt.toFixed(Number(c.pricePlace)) }; }
    order.hold = need; S.cash -= need; S.ord.push(order);
    return { ok: true, message: "Limit order resting." };
  }
  function cancel(S, o) { var i = S.ord.indexOf(o); if (i < 0) return false; S.cash += o.hold; S.ord.splice(i, 1); return true; }
  /* New take profit / stop loss for an open position, checked against the current price. 0 clears one. */
  function protect(p, tp, sl, price) {
    var d = dir(p);
    if (!(tp >= 0) || !(sl >= 0)) return { ok: false, message: "Enter a price, or leave it empty." };
    if (tp && (tp - price) * d <= 0) return { ok: false, message: "Take profit is on the wrong side of the price." };
    if (sl && (price - sl) * d <= 0) return { ok: false, message: "Stop loss is on the wrong side of the price." };
    p.tp = tp; p.sl = sl; return { ok: true, message: "Protection updated." };
  }
  /* marks = {SYM: markPrice}. A position without a price counts at zero unrealised profit. */
  function account(S, marks) {
    var used = 0, un = 0;
    S.pos.forEach(function (p) { used += p.margin; if (marks[p.sym] > 0) un += (marks[p.sym] - p.entry) * p.qty * dir(p); });
    S.ord.forEach(function (o) { used += o.hold; });
    var equity = S.cash + used + un;
    return { equity: equity, cash: S.cash, used: used, unrealised: un, ret: (equity - START) / START * 100 };
  }
  /* Size that loses riskPct of equity if the stop is hit, fees included, rounded down to the contract step. */
  function sizeFor(c, equity, riskPct, entry, stop) {
    var fee = rate(c, "takerFeeRate", 0.0006), per = Math.abs(entry - stop) + (entry + stop) * fee;
    if (!(equity > 0 && riskPct > 0 && entry > 0 && stop > 0 && entry !== stop)) return 0;
    var q = floorStep(equity * riskPct / 100 / per, Number(c.sizeMultiplier));
    return q >= Number(c.minTradeNum) ? q : 0;
  }
  /* Results of closed trades only: opening fees and funding are already inside each closing figure. */
  function stats(S) {
    var t = S.hist.filter(function (h) { return CLOSES[h.why]; }).slice().reverse();
    var wins = 0, gain = 0, loss = 0, eq = START, peak = START, dd = 0, curve = [START];
    t.forEach(function (h) {
      if (h.net > 0) { wins++; gain += h.net; } else loss -= h.net;
      eq += h.net; curve.push(eq); if (eq > peak) peak = eq; dd = Math.max(dd, (peak - eq) / peak * 100);
    });
    return { trades: t.length, winRate: t.length ? wins / t.length * 100 : null, profitFactor: loss > 0 ? gain / loss : null, net: gain - loss, maxDrawdown: dd, curve: curve };
  }
  function csv(S) {
    var cell = function (v) { var s = String(v === undefined ? "" : v); if (/^[=+@\t\r]/.test(s) || /^-[^0-9]/.test(s)) s = "'" + s; return /[",\n]/.test(s) ? "\"" + s.replace(/"/g, "\"\"") + "\"" : s; };
    return ["time,symbol,side,size,price,event,net,agent"].concat(S.hist.map(function (x) {
      return [new Date(x.t).toISOString(), x.sym, x.side, x.qty, x.price, x.why, x.net, x.agent].map(cell).join(",");
    })).join("\n");
  }

  /* Candles are {t,o,h,l,c}. Indicator functions return the latest value, or null without enough data. */
  function ema(v, n) {
    if (v.length < n) return null;
    var k = 2 / (n + 1), e = 0, i;
    for (i = 0; i < n; i++) e += v[i]; e /= n;
    for (; i < v.length; i++) e = v[i] * k + e * (1 - k);
    return e;
  }
  function rsi(v, n) {
    if (v.length <= n) return null;
    var g = 0, l = 0, i, d;
    for (i = 1; i <= n; i++) { d = v[i] - v[i - 1]; if (d > 0) g += d; else l -= d; }
    g /= n; l /= n;
    for (; i < v.length; i++) { d = v[i] - v[i - 1]; g = (g * (n - 1) + Math.max(d, 0)) / n; l = (l * (n - 1) + Math.max(-d, 0)) / n; }
    return l === 0 ? (g === 0 ? 50 : 100) : 100 - 100 / (1 + g / l);
  }
  function atr(k, n) {
    if (k.length <= n) return null;
    var tr = [], i;
    for (i = 1; i < k.length; i++) tr.push(Math.max(k[i].h - k[i].l, Math.abs(k[i].h - k[i - 1].c), Math.abs(k[i].l - k[i - 1].c)));
    var a = 0; for (i = 0; i < n; i++) a += tr[i]; a /= n;
    for (; i < tr.length; i++) a = (a * (n - 1) + tr[i]) / n;
    return a;
  }
  function analyse(k) {
    var v = k.map(function (x) { return x.c; });
    var f = ema(v, 9), s = ema(v, 21), r = rsi(v, 14), a = atr(k, 14), c = v.length ? v[v.length - 1] : null;
    var trend = f === null || s === null ? "not enough data" : f > s && c > f ? "up" : f < s && c < f ? "down" : "mixed";
    return { close: c, ema9: f, ema21: s, rsi: r, atr: a, trend: trend };
  }
  /* The demo rule, on closed candles only. It is a teaching rule, not the production agent engine. */
  function signal(agent, k) {
    var x = analyse(k);
    if (x.atr === null || x.rsi === null || !(x.atr > 0)) return { go: false, reason: "Not enough candles", x: x };
    var long = agent.side === "long";
    var trendOk = long ? x.trend === "up" : x.trend === "down";
    var rsiOk = long ? x.rsi >= 45 && x.rsi <= 70 : x.rsi >= 30 && x.rsi <= 55;
    if (!trendOk) return { go: false, reason: "Trend is " + x.trend + "; needs " + (long ? "up" : "down"), x: x };
    if (!rsiOk) return { go: false, reason: "RSI " + x.rsi.toFixed(0) + " is outside " + (long ? "45-70" : "30-55"), x: x };
    var d = long ? 1 : -1;
    return { go: true, reason: (long ? "Up" : "Down") + " trend, RSI " + x.rsi.toFixed(0), stop: x.close - d * 1.5 * x.atr, target: x.close + d * 3 * x.atr, x: x };
  }
  /* Evaluates one agent once per closed candle and opens at most one position of its own. Risk 1% of equity, 5x. */
  function runAgent(S, c, agent, closed, quote, marks, now, fundNext) {
    var st = S.agents[agent.id] || (S.agents[agent.id] = { on: false, last: 0, note: "" });
    if (!closed.length) return { acted: false, note: "Waiting for candles" };
    var bar = closed[closed.length - 1].t;
    if (st.last === bar) return { acted: false, note: st.note || "Judged this candle; waiting for the next" };
    var say = function (note, acted) { st.last = bar; st.note = note; return { acted: !!acted, note: note }; };
    if (S.pos.some(function (p) { return p.agent === agent.id; })) return say("Holding its position");
    if (!quote || now - quote.at > 10000) return { acted: false, note: "Waiting for a fresh price" };
    if (now - bar > agent.ms * 3) return { acted: false, note: "Candles are out of date" };
    var sig = signal(agent, closed);
    if (!sig.go) return say("No trade: " + sig.reason);
    var long = agent.side === "long", entry = long ? quote.ask : quote.bid, places = Number(c.pricePlace);
    var sl = Number(sig.stop.toFixed(places)), tp = Number(sig.target.toFixed(places));
    var lev = Math.min(5, maxLever(c, 0)), qty = sizeFor(c, account(S, marks).equity, 1, entry, sl);
    var fee = rate(c, "takerFeeRate", 0.0006), cap = floorStep(S.cash * 0.25 / (entry * (1 / lev + fee)), Number(c.sizeMultiplier));
    qty = Math.min(qty, cap);
    if (!(qty > 0)) return say("No trade: the risk limit is below the minimum size");
    var r = place(S, c, { sym: agent.sym, side: agent.side, type: "market", qty: qty, lev: lev, tp: tp, sl: sl, agent: agent.id }, quote, now, fundNext);
    return say(r.ok ? "Opened " + agent.side + " " + qty + ". " + sig.reason : "Refused: " + r.message, r.ok);
  }

  /* Random-walk price generator. rnd is injectable so tests are repeatable. */
  function gauss(rnd) { return Math.sqrt(-2 * Math.log(1 - rnd())) * Math.cos(2 * Math.PI * rnd()); }
  function history(sym, last, ms, count, now, rnd) {
    var out = [], end = Math.floor(now / ms) * ms, c = last, vol = VOL[sym] * Math.sqrt(ms / 60000), i;
    for (i = 0; i < count; i++) {
      var o = c / (1 + vol * gauss(rnd)), w = Math.abs(vol * gauss(rnd)) * c * 0.6;
      out.unshift({ t: end - i * ms, o: o, h: Math.max(o, c) + w, l: Math.min(o, c) - w, c: c });
      c = o;
    }
    return out;
  }
  function walk(sym, last, seconds, rnd) { return last * (1 + VOL[sym] * Math.sqrt(seconds / 60) * gauss(rnd)); }
  function addTick(k, price, ms, now) {
    var t = Math.floor(now / ms) * ms, z = k[k.length - 1];
    if (!z || z.t < t) { k.push({ t: t, o: z ? z.c : price, h: Math.max(price, z ? z.c : price), l: Math.min(price, z ? z.c : price), c: price }); if (k.length > 300) k.shift(); }
    else { z.h = Math.max(z.h, price); z.l = Math.min(z.l, price); z.c = price; }
  }

  return { START: START, SYMS: SYMS, AGENTS: AGENTS, ANCHORS: ANCHORS, FALLBACK_SPECS: FALLBACK_SPECS, fresh: fresh, revive: revive, dir: dir, rate: rate, mmr: mmr, maxLever: maxLever, liq: liq, close: close, fill: fill, step: step, funding: funding, place: place, cancel: cancel, protect: protect, account: account, sizeFor: sizeFor, stats: stats, csv: csv, ema: ema, rsi: rsi, atr: atr, analyse: analyse, signal: signal, runAgent: runAgent, history: history, walk: walk, addTick: addTick, floorStep: floorStep };
})();
