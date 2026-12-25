/* Sigmael demo screen. Reads public Bitget market data or the built-in simulator. Never sends orders anywhere. */
(function () {
  "use strict";
  var E = DemoEngine, SYMS = E.SYMS, API = "https://api.bitget.com/api/v2/mix/market/", PT = "productType=usdt-futures";
  var KEYS = { live: "sigmael-demo-v1", sim: "sigmael-demo-sim-v1" }, PREF = "sigmael-demo-feed", CACHE = "sigmael-demo-cache";
  var sym = SYMS[0], gran = "1m", view = "market", mode = "", S = E.fresh(), ready = false, busy = false, run = 0, timer = null;
  var spec = {}, tick = {}, fund = {}, candles = {}, fetched = {}, shown = "", cache = read(CACHE) || { specs: {}, prices: {} };

  function $(i) { return document.getElementById(i); }
  function read(k) { try { return JSON.parse(localStorage.getItem(k)); } catch (e) { return null; } }
  function write(k, v) { try { localStorage.setItem(k, JSON.stringify(v)); return true; } catch (e) { return false; } }
  var msgTimer = null;
  function say(t) { $("msg").textContent = t; clearTimeout(msgTimer); msgTimer = setTimeout(function () { $("msg").textContent = ""; }, 5000); }
  function save() { if (mode && !write(KEYS[mode], S)) say("This browser is blocking storage; the account will not be kept."); }
  function load(m) { return E.revive(read(KEYS[m])) || E.fresh(); }
  function f(n, d) { return isFinite(n) && n !== null ? Number(n).toFixed(d === undefined ? 2 : d) : "--"; }
  function dp(s) { return spec[s] ? Number(spec[s].pricePlace) : 2; }
  function el(tag, text, cls) { var e = document.createElement(tag); if (text !== undefined) e.textContent = text; if (cls) e.className = cls; return e; }
  function btn(text, fn, cls) { var b = el("button", text, cls); b.type = "button"; b.onclick = fn; return b; }
  function fresh(s) { return tick[s] && Date.now() - tick[s].at < 10000; }
  function quote(s) { var t = tick[s]; return t ? { bid: t.bid, ask: t.ask, at: t.at } : null; }
  function marks() { var m = {}; SYMS.forEach(function (s) { if (tick[s]) m[s] = tick[s].mark; }); return m; }
  function next(s) { return fund[s] ? fund[s].next : 0; }
  function key(s, g) { return s + "|" + g; }
  function agentName(id) { var a = E.AGENTS.filter(function (x) { return x.id === id; })[0]; return a ? a.role : ""; }

  function get(path) {
    var ctl = new AbortController(), t = setTimeout(function () { ctl.abort(); }, 8000);
    return fetch(API + path, { signal: ctl.signal }).then(function (r) { return r.json(); }).then(function (j) {
      clearTimeout(t); if (j.code !== "00000") throw new Error(j.msg || "Bitget error"); return j.data;
    }, function (e) { clearTimeout(t); throw e; });
  }
  function rows(data) { return data.map(function (k) { return { t: Number(k[0]), o: Number(k[1]), h: Number(k[2]), l: Number(k[3]), c: Number(k[4]) }; }).sort(function (a, b) { return a.t - b.t; }); }
  function loadCandles(s, g) {
    if (mode !== "live") return Promise.resolve();
    var k = key(s, g), last = fetched[k]; if (last && Date.now() - last.at < 10000) return last.done;
    var mine = run, entry = fetched[k] = { at: Date.now() };
    entry.done = get("candles?" + PT + "&symbol=" + s + "&granularity=" + g + "&limit=200").then(function (d) { if (mine === run) candles[k] = rows(d); }).catch(function () {});
    return entry.done;
  }
  /* Candles that have finished. Live data may include the one still forming. */
  function closed(s, g) { var ms = g === "15m" ? 900000 : 60000, now = Date.now(); return (candles[key(s, g)] || []).filter(function (k) { return k.t + ms <= now; }); }

  /* ---- live feed ---- */
  function liveSpecs() {
    return Promise.all(SYMS.map(function (s) {
      return Promise.all([get("contracts?" + PT + "&symbol=" + s), get("query-position-lever?" + PT + "&symbol=" + s).catch(function () { return []; }), get("funding-time?" + PT + "&symbol=" + s).catch(function () { return []; })]).then(function (r) {
        if (!r[0] || !r[0][0]) throw new Error("No contract rules for " + s);
        spec[s] = r[0][0]; spec[s].tiers = r[1]; cache.specs[s] = spec[s];
        var ft = r[2][0]; if (ft) fund[s] = { next: Number(ft.nextFundingTime), every: Number(ft.ratePeriod || 8) * 3600000 };
      });
    }));
  }
  /* Replay the 1m candles missed while the page was closed, so stops, targets, limits and liquidations still happen. */
  function catchUp() {
    if (Date.now() - S.seen < 120000) return Promise.resolve();
    var from = Math.max(S.seen, Date.now() - 1000 * 60000), mine = run;
    var need = SYMS.filter(function (s) { return S.pos.concat(S.ord).some(function (x) { return x.sym === s; }); });
    if (need.length && S.seen < from) say("Away for more than 16 hours: only the latest 16 hours were replayed.");
    return Promise.all(need.map(function (s) {
      return get("candles?" + PT + "&symbol=" + s + "&granularity=1m&limit=1000&startTime=" + Math.floor(from) + "&endTime=" + Date.now()).then(function (d) {
        if (mine !== run) return;
        rows(d).forEach(function (k) { if (k.t >= from) E.step(S, spec[s], s, { lo: k.l, hi: k.h, open: k.o, bid: null, ask: null, mlo: k.l, mhi: k.h, at: k.t }, next(s)); });
      });
    }));
  }
  function livePoll() {
    var mine = run;
    return Promise.all(SYMS.map(function (s) {
      return get("ticker?" + PT + "&symbol=" + s).then(function (d) {
        if (mine !== run) return;
        var t = d[0];
        tick[s] = { at: Date.now(), last: Number(t.lastPr), mark: Number(t.markPrice), bid: Number(t.bidPr), ask: Number(t.askPr), rate: Number(t.fundingRate) || 0 };
        cache.prices[s] = tick[s].last; apply(s);
      }).catch(function () {});
    }));
  }
  /* ---- simulated feed ---- */
  function simStart() {
    var now = Date.now();
    SYMS.forEach(function (s) {
      spec[s] = cache.specs[s] || E.FALLBACK_SPECS[s];
      var last = S.sim[s] || cache.prices[s] || E.ANCHORS[s];
      candles[key(s, "1m")] = E.history(s, last, 60000, 200, now, Math.random);
      candles[key(s, "15m")] = E.history(s, last, 900000, 200, now, Math.random);
      fund[s] = { next: Math.ceil(now / 28800000) * 28800000, every: 28800000 };
      S.sim[s] = last;
      simQuote(s, last);
    });
  }
  function simQuote(s, price) {
    var half = price * 0.00005;
    tick[s] = { at: Date.now(), last: price, mark: price, bid: price - half, ask: price + half, rate: 0.0001 };
  }
  function simPoll() {
    var now = Date.now();
    SYMS.forEach(function (s) {
      var p = E.walk(s, S.sim[s], 2, Math.random); S.sim[s] = p; simQuote(s, p);
      E.addTick(candles[key(s, "1m")], p, 60000, now); E.addTick(candles[key(s, "15m")], p, 900000, now);
      apply(s);
    });
    return Promise.resolve();
  }
  /* ---- shared cycle ---- */
  function apply(s) {
    var t = tick[s];
    E.funding(S, s, fund[s], t.mark, t.rate, t.at);
    E.step(S, spec[s], s, { lo: t.last, hi: t.last, open: t.last, bid: t.bid, ask: t.ask, mlo: t.mark, mhi: t.mark, at: t.at }, next(s));
  }
  function agentsCycle() {
    var on = E.AGENTS.filter(function (a) { return S.agents[a.id] && S.agents[a.id].on; }), mine = run;
    return Promise.all(on.map(function (a) { return loadCandles(a.sym, a.gran); })).then(function () {
      if (mine !== run) return;
      on.forEach(function (a) { var r = E.runAgent(S, spec[a.sym], a, closed(a.sym, a.gran), quote(a.sym), marks(), Date.now(), next(a.sym)); S.agents[a.id].note = r.note; if (r.acted) say(a.sym + " " + a.role + ": " + r.note); });
    });
  }
  function poll() {
    if (busy || !ready) return; busy = true; var mine = run;
    var needed = view === "intel" ? [loadCandles(sym, "1m"), loadCandles(sym, "15m")] : view === "market" ? [loadCandles(sym, gran)] : [];
    (mode === "live" ? livePoll() : simPoll()).then(function () { return Promise.all(needed); }).then(agentsCycle).then(function () {
      if (mine !== run) return;
      if (SYMS.every(fresh)) S.seen = Date.now();
      busy = false; save(); if (mode === "live") write(CACHE, cache); render();
    }).catch(function (e) { if (mine === run) { busy = false; say("Update failed: " + e.message); } });
  }
  function start(want) {
    var mine = ++run; clearInterval(timer); ready = false; busy = false; tick = {}; fund = {}; candles = {}; fetched = {}; spec = {};
    mode = want === "sim" ? "sim" : "live"; S = load(mode); render();
    function go() { ready = true; timer = setInterval(poll, 2000); poll(); render(); }
    if (mode === "sim") { simStart(); go(); return; }
    liveSpecs().then(catchUp).then(function () { if (mine === run) { write(CACHE, cache); go(); } }).catch(function (e) {
      if (mine !== run) return;
      if (want === "auto") { say("Bitget cannot be reached from here, so simulated prices are in use."); start("sim"); return; }
      $("quote").textContent = "Cannot reach Bitget: " + e.message + ". Retrying, or choose Simulated under Desk.";
      setTimeout(function () { if (mine === run) start(want); }, 5000);
    });
  }

  /* ---- drawing ---- */
  function canvas(id) {
    var c = $(id), w = c.clientWidth, h = c.clientHeight, r = window.devicePixelRatio || 1;
    if (!w) return null;
    c.width = w * r; c.height = h * r; var g = c.getContext("2d"); g.scale(r, r); g.font = "11px system-ui";
    return { g: g, w: w, h: h };
  }
  function drawChart() {
    var c = canvas("chart"); if (!c) return;
    var all = candles[key(sym, gran)] || [], k = all.slice(-Math.max(20, Math.floor((c.w - 60) / 7)));
    if (!k.length) { c.g.fillStyle = "#8b94a3"; c.g.fillText("Loading candles", 8, 20); return; }
    var lines = S.pos.filter(function (p) { return p.sym === sym; }).map(function (p) { return p.entry; });
    var lo = Math.min.apply(null, k.map(function (x) { return x.l; }).concat(lines)), hi = Math.max.apply(null, k.map(function (x) { return x.h; }).concat(lines));
    var span = hi - lo || 1, W = c.w - 60, y = function (v) { return 6 + (hi - v) / span * (c.h - 12); }, step = W / k.length;
    k.forEach(function (x, i) {
      var cx = i * step + step / 2; c.g.strokeStyle = c.g.fillStyle = x.c >= x.o ? "#2ebd85" : "#f6465d";
      c.g.beginPath(); c.g.moveTo(cx, y(x.h)); c.g.lineTo(cx, y(x.l)); c.g.stroke();
      c.g.fillRect(cx - step * 0.35, Math.min(y(x.o), y(x.c)), step * 0.7, Math.max(1, Math.abs(y(x.o) - y(x.c))));
    });
    c.g.strokeStyle = "#22d3ee"; c.g.setLineDash([4, 4]);
    lines.forEach(function (v) { c.g.beginPath(); c.g.moveTo(0, y(v)); c.g.lineTo(W, y(v)); c.g.stroke(); });
    c.g.fillStyle = "#8b94a3"; c.g.fillText(f(hi, dp(sym)), W + 4, 14); c.g.fillText(f(lo, dp(sym)), W + 4, c.h - 4);
  }
  function drawCurve(v) {
    var c = canvas("curve"); if (!c) return;
    if (v.length < 2) { c.g.fillStyle = "#8b94a3"; c.g.fillText("Close a trade to draw the balance curve.", 8, 20); return; }
    var lo = Math.min.apply(null, v), hi = Math.max.apply(null, v), span = hi - lo || 1;
    c.g.strokeStyle = "#22d3ee"; c.g.lineWidth = 2; c.g.beginPath();
    v.forEach(function (x, i) { var px = i / (v.length - 1) * (c.w - 4) + 2, py = 6 + (hi - x) / span * (c.h - 12); if (i) c.g.lineTo(px, py); else c.g.moveTo(px, py); });
    c.g.stroke();
  }
  function renderOpen() {
    var box = $("open"), sig = mode + JSON.stringify([S.pos.map(function (p) { return [p.sym, p.side, p.agent, p.qty]; }), S.ord.map(function (o) { return o.id; })]);
    if (sig !== shown) {
      shown = sig; box.textContent = "";
      S.pos.forEach(function (p, i) {
        var d = el("div", undefined, "item"), line = el("div"); line.id = "pos" + i; d.appendChild(line);
        var edit = el("div", undefined, "row"), tp = el("input"), sl = el("input");
        tp.placeholder = "Take profit"; sl.placeholder = "Stop loss"; tp.value = p.tp || ""; sl.value = p.sl || ""; tp.inputMode = sl.inputMode = "decimal";
        tp.setAttribute("aria-label", "New take profit"); sl.setAttribute("aria-label", "New stop loss");
        edit.appendChild(tp); edit.appendChild(sl);
        edit.appendChild(btn("Set", function () { if (!fresh(p.sym)) return say("Waiting for a fresh price."); var r = E.protect(p, Number(tp.value) || 0, Number(sl.value) || 0, tick[p.sym].mark); say(r.message); save(); render(); }));
        var act = el("div", undefined, "row");
        var shut = function (part) {
          if (!fresh(p.sym)) return say("Waiting for a fresh price.");
          var c = spec[p.sym], q = part === 1 ? p.qty : E.floorStep(p.qty * part, Number(c.sizeMultiplier));
          if (part !== 1 && (q < Number(c.minTradeNum) || p.qty - q < Number(c.minTradeNum))) return say("Too small to split.");
          E.close(S, c, p, p.side === "long" ? tick[p.sym].bid : tick[p.sym].ask, part === 1 ? "Closed" : "Partial close", false, q); save(); render();
        };
        act.appendChild(btn("Close half", function () { shut(0.5); })); act.appendChild(btn("Close at market", function () { shut(1); }));
        d.appendChild(edit); d.appendChild(act); box.appendChild(d);
      });
      S.ord.forEach(function (o) {
        var d = el("div", undefined, "item");
        d.appendChild(el("div", o.sym + " limit " + o.side + " " + o.qty + " @ " + o.price + (o.tp ? " | TP " + o.tp : "") + (o.sl ? " | SL " + o.sl : ""), "muted"));
        d.appendChild(btn("Cancel", function () { E.cancel(S, o); save(); render(); })); box.appendChild(d);
      });
      if (!box.firstChild) box.appendChild(el("div", "Nothing open", "muted"));
    }
    S.pos.forEach(function (p, i) {
      var k = tick[p.sym], c = spec[p.sym], u = k ? (k.mark - p.entry) * p.qty * E.dir(p) : 0, line = $("pos" + i);
      if (!line) return;
      line.className = u >= 0 ? "up" : "down";
      line.textContent = p.sym + " " + p.side + " " + p.qty + " @ " + f(p.entry, dp(p.sym)) + " | PnL " + (k ? f(u) + " (" + f(u / p.margin * 100, 1) + "%)" : "--") + (c ? " | Liq " + f(E.liq(p, c), dp(p.sym)) : "") + " | TP " + (p.tp || "-") + " SL " + (p.sl || "-") + (p.agent ? " | " + agentName(p.agent) : "");
    });
  }
  function renderAgents() {
    var box = $("agents");
    if (!box.firstChild) E.AGENTS.forEach(function (a, i) {
      var d = el("div", undefined, "item"); d.appendChild(el("strong", a.sym.replace(/USDT$/, "") + " " + a.role + ": " + a.side + " only, " + a.gran));
      var note = el("div", "", "muted"); note.id = "note" + i; d.appendChild(note);
      var b = btn("Start", function () { var st = S.agents[a.id] || (S.agents[a.id] = { on: false, last: 0, note: "" }); st.on = !st.on; st.last = 0; save(); render(); poll(); }); b.id = "ag" + i;
      d.appendChild(b); box.appendChild(d);
    });
    E.AGENTS.forEach(function (a, i) {
      var st = S.agents[a.id] || {}, b = $("ag" + i);
      b.textContent = st.on ? "Running (tap to stop)" : "Start"; b.className = st.on ? "on-btn" : ""; b.setAttribute("aria-pressed", st.on ? "true" : "false");
      $("note" + i).textContent = st.note || (st.on ? "Waiting for the next candle" : "Off");
    });
  }
  function renderHistory() {
    var h = $("hist"); h.textContent = "";
    S.hist.slice(0, 50).forEach(function (x) { h.appendChild(el("div", new Date(x.t).toLocaleString() + " | " + x.sym + " " + x.side + " " + x.qty + " @ " + f(x.price, dp(x.sym)) + " | " + x.why + (x.agent ? " (" + agentName(x.agent) + ")" : "") + " | " + f(x.net), "item " + (x.net >= 0 ? "up" : "down"))); });
    if (!h.firstChild) h.appendChild(el("div", "No trades yet", "muted"));
  }
  function renderIntel() {
    var box = $("intel"); box.textContent = "";
    ["1m", "15m"].forEach(function (g) {
      var x = E.analyse(closed(sym, g)), d = el("div", undefined, "item");
      d.appendChild(el("strong", sym.replace(/USDT$/, "") + " " + g + ": trend " + x.trend));
      d.appendChild(el("div", "Close " + f(x.close, dp(sym)) + " | EMA9 " + f(x.ema9, dp(sym)) + " | EMA21 " + f(x.ema21, dp(sym)) + " | RSI14 " + f(x.rsi, 1) + " | ATR14 " + f(x.atr, dp(sym)), "muted"));
      box.appendChild(d);
    });
  }
  function renderDesk() {
    var s = E.stats(S), box = $("stats"); box.textContent = "";
    [["Closed trades", String(s.trades)], ["Win rate", s.winRate === null ? "--" : f(s.winRate, 1) + "%"], ["Profit factor", f(s.profitFactor)], ["Net result", f(s.net) + " USDT"], ["Max drawdown", f(s.maxDrawdown) + "%"], ["Open positions", String(S.pos.length)]].forEach(function (p) {
      var d = el("div", undefined, "stat"); d.appendChild(el("span", p[0], "muted")); d.appendChild(el("b", p[1])); box.appendChild(d);
    });
    drawCurve(s.curve);
  }
  function render() {
    var t = tick[sym], a = E.account(S, marks()), badge = $("badge");
    var stale = ready && !fresh(sym);
    badge.textContent = !ready ? "Connecting" : stale ? "STALE PRICES" : mode === "sim" ? "SIMULATED PRICES" : "LIVE BITGET PRICES";
    badge.className = "badge" + (!ready ? "" : stale ? " stale" : " " + mode);
    $("price").textContent = t ? f(t.last, dp(sym)) : "--";
    if (t) $("quote").textContent = (mode === "sim" ? "Simulated, not market prices. " : stale ? "STALE. " : "") + "Bid " + f(t.bid, dp(sym)) + "  Ask " + f(t.ask, dp(sym)) + "  Mark " + f(t.mark, dp(sym)) + "  Funding " + f(t.rate * 100, 4) + "%";
    else if (!ready) $("quote").textContent = "Connecting to Bitget";
    var c = spec[sym];
    $("rules").textContent = c ? "Min " + c.minTradeNum + ", step " + c.sizeMultiplier + ", max " + c.maxLever + "x, taker " + f(c.takerFeeRate * 100, 3) + "%" + (mode === "sim" && !cache.specs[sym] ? " (assumed rules)" : "") : "";
    $("long").disabled = $("short").disabled = !(ready && fresh(sym));
    $("equity").textContent = f(a.equity);
    $("acct").textContent = (mode === "sim" ? "Simulated account. " : "") + "Available " + f(a.cash) + " | In use " + f(a.used) + " | Unrealised " + f(a.unrealised) + " | Return " + f(a.ret) + "%";
    renderOpen(); renderAgents();
    if (view === "market") drawChart();
    if (view === "assets") renderHistory();
    if (view === "intel") renderIntel();
    if (view === "desk") renderDesk();
  }

  /* ---- controls ---- */
  function order(side) {
    if (!ready) return say("Waiting for a fresh price.");
    var r = E.place(S, spec[sym], { sym: sym, side: side, type: $("type").value, qty: Number($("size").value), lev: Number($("lev").value), limit: Number($("limit").value), tp: Number($("tp").value) || 0, sl: Number($("sl").value) || 0 }, quote(sym), Date.now(), next(sym));
    say(r.message); if (r.ok) { save(); render(); }
  }
  function pick(box, b) { Array.prototype.forEach.call(box.children, function (x) { x.className = x === b ? "on-btn" : ""; x.setAttribute("aria-pressed", x === b ? "true" : "false"); }); }
  SYMS.forEach(function (s) {
    var b = btn(s.replace(/USDT$/, ""), function () { sym = s; pick($("tabs"), b); ["limit", "tp", "sl", "size"].forEach(function (i) { $(i).value = ""; }); render(); poll(); });
    $("tabs").appendChild(b);
  });
  pick($("tabs"), $("tabs").firstChild);
  ["1m", "15m"].forEach(function (g) { var b = btn(g, function () { gran = g; pick($("grans"), b); render(); poll(); }); $("grans").appendChild(b); });
  pick($("grans"), $("grans").firstChild);
  var ICONS = { Market: "M4 19V9M10 19V5M16 19v-7M22 19H2", Trade: "M7 4v16l-4-4M17 20V4l4 4", Agents: "M12 3v3M6 8h12v11H6zM9 13h.01M15 13h.01", Assets: "M3 7h18v12H3zM3 7l3-3h12l3 3M16 13h2", Intel: "M12 3a6 6 0 0 0-3 11v3h6v-3a6 6 0 0 0-3-11M10 21h4", Desk: "M3 5h18v11H3zM8 21h8M12 16v5" };
  Object.keys(ICONS).forEach(function (name) {
    var b = btn("", function () {
      view = name.toLowerCase();
      Array.prototype.forEach.call($("nav").children, function (x) { x.setAttribute("aria-selected", x === b ? "true" : "false"); });
      Array.prototype.forEach.call(document.querySelectorAll(".view"), function (v) { v.className = "view" + (v.id === "v-" + view ? " on" : ""); });
      window.scrollTo(0, 0); render(); poll();
    });
    b.setAttribute("role", "tab"); b.setAttribute("aria-selected", name === "Market" ? "true" : "false");
    var ns = "http://www.w3.org/2000/svg", svg = document.createElementNS(ns, "svg"), path = document.createElementNS(ns, "path");
    svg.setAttribute("viewBox", "0 0 24 24"); svg.setAttribute("aria-hidden", "true"); path.setAttribute("d", ICONS[name]); svg.appendChild(path);
    b.appendChild(svg); b.appendChild(el("span", name)); $("nav").appendChild(b);
  });
  $("long").onclick = function () { order("long"); };
  $("short").onclick = function () { order("short"); };
  $("calc").onclick = function () {
    var t = tick[sym], stop = Number($("sl").value);
    if (!t || !(stop > 0)) return say("Enter a stop loss first.");
    var entry = $("type").value === "limit" && Number($("limit").value) > 0 ? Number($("limit").value) : t.last;
    var q = E.sizeFor(spec[sym], E.account(S, marks()).equity, Number($("risk").value), entry, stop);
    if (!q) return say("That risk and stop give less than the minimum size.");
    $("size").value = q; say("Size " + q + " risks about " + $("risk").value + "% if the stop is hit.");
  };
  function setAgents(on) { E.AGENTS.forEach(function (a) { var st = S.agents[a.id] || (S.agents[a.id] = { on: false, last: 0, note: "" }); st.on = on; st.last = 0; }); save(); render(); poll(); }
  $("allon").onclick = function () { setAgents(true); };
  $("alloff").onclick = function () { setAgents(false); };
  $("reset").onclick = function () { if (confirm("Reset the " + (mode === "sim" ? "simulated" : "live-price") + " demo account to 10,000 USDT?")) { var sim = S.sim; S = E.fresh(); S.sim = sim; save(); render(); } };
  function download(name, type, text) { var a = document.createElement("a"), url = URL.createObjectURL(new Blob([text], { type: type })); a.href = url; a.download = name; document.body.appendChild(a); a.click(); a.remove(); setTimeout(function () { URL.revokeObjectURL(url); }, 1000); }
  $("csv").onclick = function () { download("sigmael-demo-" + mode + ".csv", "text/csv", E.csv(S)); };
  $("backup").onclick = function () { download("sigmael-demo-" + mode + "-backup.json", "application/json", JSON.stringify({ feed: mode, account: S })); };
  $("restore").onclick = function () { $("file").click(); };
  $("file").onchange = function () {
    var file = $("file").files[0]; if (!file) return;
    file.text().then(function (text) {
      var v = JSON.parse(text), acct = v && E.revive(v.account);
      if (!acct) throw new Error("not a demo backup");
      if (v.feed !== mode) throw new Error("this backup belongs to the " + (v.feed === "sim" ? "simulated" : "live") + " feed; switch feed first");
      if (!confirm("Replace the current demo account with this backup?")) return;
      S = acct; shown = ""; save(); render(); say("Backup restored.");
    }).catch(function (e) { say("Could not restore: " + e.message + "."); });
    $("file").value = "";
  };
  var pref = read(PREF); if (pref !== "live" && pref !== "sim") pref = "auto";
  $("feed").value = pref;
  $("feed").onchange = function () { save(); pref = $("feed").value; write(PREF, pref); start(pref); };
  /* Another tab changed the same account: take its version instead of overwriting it. */
  window.addEventListener("storage", function (e) { if (mode && e.key === KEYS[mode]) { S = load(mode); shown = ""; render(); } });
  window.addEventListener("resize", function () { render(); });
  start(pref);
})();
