import { ALIASES, COMMODITY_FUTURES, FOREX_FUTURES, FX_CODES } from "./instruments.ts";

const CATALOG = JSON.stringify({ groups: [["Forex futures", FOREX_FUTURES], ["Commodity futures", COMMODITY_FUTURES]].map(([title, list]) => [title, (list as typeof FOREX_FUTURES).map((i) => [i.symbol, i.label])]), aliases: ALIASES });

export const TRADE_DESK_CSS = `
.td{margin:8px 0;padding:12px;background:#12161c;border:1px solid #2b3139;border-radius:6px;display:grid;grid-template-columns:minmax(0,1fr);gap:10px}
.td>*,.td-group,.td-row>*{min-width:0}.td-row input,.td-row select{width:100%;max-width:100%}
.td h2{font-size:14px;margin:0}.td-row{display:flex;gap:6px;flex-wrap:wrap;align-items:end}.td-row>*{flex:1 1 130px}
.td button:disabled{opacity:.4}
.td button,.td input,.td select{min-height:44px;font-size:16px!important}
.td .on{background:#22d3ee!important;color:#111!important}.td .live.on{background:#f6465d!important;color:#fff!important}
.td .buy{background:#0ecb81!important;color:#07130e!important;font-weight:700}.td .sell{background:#f6465d!important;color:#fff!important;font-weight:700}
.td-chips{display:flex;gap:6px;flex-wrap:wrap}.td-chips span{display:flex}.td-group{display:grid;gap:6px}.td-group h3{font-size:13px;margin:0}.td button{padding:0 12px}
.td-out{font-size:12px;line-height:1.5;white-space:pre-wrap;overflow-wrap:anywhere;margin:0}
.tt-ticket label,.tt-two>*{min-width:0}.tt-ticket input{width:100%}.tt-two{grid-template-columns:repeat(2,minmax(0,1fr))!important}
.td-jump{position:fixed;left:10px;right:10px;bottom:calc(8px + env(safe-area-inset-bottom,0px));z-index:30;display:none}
@media(max-width:760px){.td-jump{display:block}body{padding-bottom:64px}}
`;
export const TRADE_DESK_JS = `(function(){
"use strict";
var CATALOG=${CATALOG},styles=["day_trading"],setupFamilies=["liquidity_sweep_fvg","breakout_retest"],strategies=["scalp","intraday"],chartStyle="day_trading",known=null;
var $=function(id){return document.getElementById(id)},mode="demo",pairs=["BTCUSDT","ETHUSDT","SOLUSDT","EURUSDUSDT","GBPUSDUSDT","USDJPYUSDT","USDBRLUSDT"],active="BTCUSDT",busy=false,armed=false;
var FX=/^(${FX_CODES}){2}USDT$/,seeded=pairs.slice(),extra=[],leverage=1,marginMode="isolated",limits=null,running=false,lastSig="",timer=null;
function norm(t){var p=String(t).toUpperCase().replace(/[^A-Z0-9]/g,"");if(Object.prototype.hasOwnProperty.call(CATALOG.aliases,p))p=CATALOG.aliases[p];else if(FX.test(p+"USDT"))p+="USDT";return /^[A-Z0-9]{5,20}$/.test(p)?p:null}
function sig(){return JSON.stringify({symbols:pairs,styles:styles,setupFamilies:setupFamilies,strategies:strategies,leverage:leverage,marginMode:marginMode})}
function save(){try{localStorage.setItem("eti-trade-desk",JSON.stringify({pairs:pairs,seeded:seeded,styles:styles,setupFamilies:setupFamilies,strategies:strategies,active:active,leverage:leverage,marginMode:marginMode}))}catch(e){}sync()}
function sync(){if(sig()===lastSig)return;clearTimeout(timer);timer=setTimeout(async function(){if(!running){return}var s=sig();try{var body=JSON.parse(s);body.action="sync";await call("/api/autotrade",body);lastSig=s;await status()}catch(e){out("Agents were not updated: "+e.message)}},800)}
function restore(){try{var s=JSON.parse(localStorage.getItem("eti-trade-desk"));var st=["scalping","day_trading"].filter(function(k){return (s.styles||[]).indexOf(k)>=0});if(st.length){styles=st;chartStyle=st[st.length-1]}if(Array.isArray(s.setupFamilies))setupFamilies=["liquidity_sweep_fvg","breakout_retest"].filter(function(k){return s.setupFamilies.indexOf(k)>=0});if(Array.isArray(s.strategies))strategies=["scalp","intraday","swing","position"].filter(function(k){return s.strategies.indexOf(k)>=0});leverage=Math.max(1,Math.floor(Number(s.leverage))||1);marginMode=s.marginMode==="crossed"?"crossed":"isolated";var p=(s.pairs||[]).map(norm).filter(function(q,i,a){return q&&a.indexOf(q)===i}).slice(0,30);if(p.length){var old=s.seeded||[];seeded.forEach(function(q){if(old.indexOf(q)<0&&p.indexOf(q)<0&&p.length<30)p.push(q)});pairs=p;var a=norm(s.active||"");active=p.indexOf(a)>=0?a:p[0];old.forEach(function(q){if(seeded.indexOf(q)<0)seeded.push(q)})}}catch(e){}}
function note(t){$("td-add-note").textContent=t}
function include(p){if(pairs.indexOf(p)>=0)return true;if(pairs.length>=30){note("30 pairs is the maximum. Remove one first.");return false}pairs.unshift(p);return true}
function add(){var p=norm($("td-add").value);if(!p){note("Enter a pair such as XRPUSDT, EUR/USD, XAUUSD or CL.");return}if(!include(p))return;$("td-add").value="";note("Added "+p+"."+(known&&!known[p]?" Bitget does not list it as a futures contract, so live orders will be rejected.":""));select(p)}
function groups(){return extra.length?CATALOG.groups.concat([["More forex futures on Bitget",extra.map(function(s){return [s,s.slice(0,-4)]})]]):CATALOG.groups}
function catalog(){$("td-catalog").replaceChildren.apply($("td-catalog"),groups().map(function(g){var box=document.createElement("div"),h=document.createElement("h3"),row=document.createElement("div"),all=document.createElement("button");box.className="td-group";h.textContent=g[0];row.className="td-chips";g[1].forEach(function(item){var b=document.createElement("button"),on=pairs.indexOf(item[0])>=0;b.textContent=(on?"✓ ":"+ ")+item[1];b.className=on?"on":"";b.setAttribute("aria-pressed",String(on));b.setAttribute("data-symbol",item[0]);b.onclick=function(){if(include(item[0])){note("Selected "+item[1]+" ("+item[0]+").");select(item[0])}};row.append(b)});all.textContent="Add all";all.setAttribute("aria-label","Add all "+g[0].toLowerCase());all.onclick=function(){var ok=g[1].every(function(item){return include(item[0])});if(ok)note("Added all "+g[0].toLowerCase()+".");chips();save()};row.append(all);box.append(h,row);return box}))}
function paintStyles(){["scalping","day_trading"].forEach(function(k){var b=$("td-style-"+k),on=styles.indexOf(k)>=0;b.classList.toggle("on",on);b.setAttribute("aria-pressed",String(on))});$("td-style-note").textContent=styles.length===2?"Agents run both. The chart shows "+(chartStyle==="scalping"?"1m":"15m")+".":styles.length?"Agents run "+(styles[0]==="scalping"?"scalping only.":"day trading only."):"Choose at least one style to start the agents.";["liquidity_sweep_fvg","breakout_retest"].forEach(function(k){var b=$("td-setup-"+k),on=setupFamilies.indexOf(k)>=0;b.classList.toggle("on",on);b.setAttribute("aria-pressed",String(on))});["scalp","intraday","swing","position"].forEach(function(k){var b=$("td-strategy-"+k),on=strategies.indexOf(k)>=0;b.classList.toggle("on",on);b.setAttribute("aria-pressed",String(on))});$("td-selection-note").textContent="Selected setups: "+setupFamilies.join(", ")+" · selected strategies: "+strategies.join(", ")}
function toggleSetup(k){setupFamilies=setupFamilies.indexOf(k)>=0?setupFamilies.filter(function(x){return x!==k}):setupFamilies.concat([k]);paintStyles();save()}
function toggleStrategy(k){strategies=strategies.indexOf(k)>=0?strategies.filter(function(x){return x!==k}):strategies.concat([k]);paintStyles();save()}
function toggleStyle(k){var on=styles.indexOf(k)<0;styles=["scalping","day_trading"].filter(function(q){return q===k?on:styles.indexOf(q)>=0});chartStyle=on?k:styles[0]||k;paintStyles();chart();save()}
function paintLeverage(){var min=limits?limits.minLever:1,max=limits?limits.maxLever:Math.max(125,leverage),v=Math.min(max,Math.max(min,leverage)),r=$("td-lev-range"),n=$("td-lev");r.min=n.min=min;r.max=n.max=max;r.value=n.value=v;$("td-margin").value=marginMode;$("td-lev-note").textContent=active+(limits?": Bitget allows "+min+"x to "+max+"x. Min order "+limits.minTradeNum+" / "+limits.minTradeUSDT+" USDT.":": Bitget range unavailable; Bitget validates the order.")+" Chosen "+leverage+"x, fitted to each pair's range."}
async function loadLimits(){var s=active;limits=null;paintLeverage();try{var l=await call("/api/trade-desk/limits?symbol="+s);if(s===active){limits=l;paintLeverage()}}catch(e){}}
function setLeverage(v){v=Math.floor(Number(v));if(!(v>=1))return;if(limits)v=Math.min(limits.maxLever,Math.max(limits.minLever,v));leverage=v;paintLeverage();save()}
var box=document.createElement("section");box.className="td";box.id="trade-desk";
box.innerHTML='<h2>Order entry &amp; auto-trade</h2><a href="/trade-intelligence" style="color:#22d3ee">Why did the agents trade or pass? Open trade intelligence</a><a href="/trade-reports" style="color:#22d3ee">Download PDF trade reports</a>'
+'<div class="td-row"><button id="td-demo" class="on">DEMO</button><button id="td-live" class="live">LIVE</button></div>'
+'<div class="td-row"><input id="td-add" list="td-list" placeholder="Add pair: XRPUSDT, EUR/USD, XAUUSD, CL" aria-label="Add trading pair"><datalist id="td-list"></datalist><button id="td-add-btn">Add pair</button></div><p id="td-add-note" class="td-out" role="status"></p><div id="td-pairs" class="td-chips"></div><div id="td-catalog" class="td-group"></div>'
+'<div class="td-row"><label>Margin mode<select id="td-margin"><option value="isolated">Isolated</option><option value="crossed">Cross</option></select></label><label>Leverage (x)<input id="td-lev" type="number" inputmode="numeric" step="1"></label></div>'
+'<input id="td-lev-range" type="range" step="1" aria-label="Leverage"><p id="td-lev-note" class="td-out"></p>'
+'<div class="td-row"><label>Order type<select id="td-type"><option value="market">Market</option><option value="limit">Limit</option></select></label></div>'
+'<div class="td-row"><label>Quantity (base asset)<input id="td-qty" inputmode="decimal"></label><label>Limit price<input id="td-price" inputmode="decimal" disabled></label><label>Stop loss<input id="td-sl" inputmode="decimal"></label><label>Take profit<input id="td-tp" inputmode="decimal"></label></div>'
+'<button id="td-arm" aria-pressed="false">Enable order entry</button>'
+'<div class="td-row"><button id="td-buy" class="buy" disabled>Buy</button><button id="td-sell" class="sell" disabled>Sell</button></div>'
+'<div class="td-group" role="group" aria-label="Trading style"><h3>Trading style (one or both)</h3><div class="td-row"><button id="td-style-scalping" aria-pressed="false">Scalping 1m</button><button id="td-style-day_trading" aria-pressed="true">Day trading 15m</button></div><p id="td-style-note" class="td-out" role="status"></p></div>'
+'<div class="td-group" role="group" aria-label="Allowed setup families"><h3>Execution setups · only checked setups may trade</h3><div class="td-row"><button id="td-setup-liquidity_sweep_fvg">Liquidity sweep + FVG</button><button id="td-setup-breakout_retest">Breakout + retest</button></div></div>'
+'<div class="td-group" role="group" aria-label="Allowed signal strategies"><h3>Signal strategies · all checked strategies must confirm</h3><div class="td-row"><button id="td-strategy-scalp">Scalp</button><button id="td-strategy-intraday">Intraday</button><button id="td-strategy-swing">Swing</button><button id="td-strategy-position">Position</button></div><p id="td-selection-note" class="td-out" role="status"></p></div>'
+'<div class="td-row"><button id="td-start" class="buy">Start auto-trade</button><button id="td-run">Run agents now</button><button id="td-stop" class="sell">Stop</button></div>'
+'<p id="td-status" class="td-out">Loading agent status…</p><p id="td-out" class="td-out" role="status" aria-live="polite"></p>';
function out(t){$("td-out").textContent=t}
function chips(){$("td-pairs").replaceChildren.apply($("td-pairs"),pairs.map(function(p){var w=document.createElement("span"),b=document.createElement("button"),x=document.createElement("button");b.textContent=p;b.className=p===active?"on":"";b.onclick=function(){select(p)};x.textContent="×";x.setAttribute("aria-label","Remove "+p);x.onclick=function(){if(pairs.length<2)return;pairs=pairs.filter(function(q){return q!==p});if(active===p)select(pairs[0]);else{chips();save()}};w.append(b,x);return w}));catalog()}
function chart(){var s=$("tt-symbol"),i=$("tt-interval"),l=$("tt-load");if(!s||!i||!l)return;s.value=active;i.value=chartStyle==="scalping"?"1m":"15m";var v=$("tt-venue"),m=$("tt-market"),c=$("tt-category");if(v&&m&&c&&groups().some(function(g){return g[1].some(function(q){return q[0]===active})})){if(v.value!=="bitget"){v.value="bitget";v.dispatchEvent(new Event("change"))}m.value="futures";c.value="USDT-FUTURES"}i.dispatchEvent(new Event("change"))}
function select(p){active=p;chips();chart();save();loadLimits()}
function arm(on){armed=on;var b=$("td-arm");b.classList.toggle("on",on);b.setAttribute("aria-pressed",String(on));b.textContent=on?"Order entry ENABLED · tap to lock":"Enable order entry";$("td-buy").disabled=$("td-sell").disabled=!on}
function setMode(m){if(m!==mode)arm(false);mode=m;$("td-demo").classList.toggle("on",m==="demo");$("td-live").classList.toggle("on",m==="live");out(m==="live"?"LIVE: real money on Bitget USDT futures. Stop loss and take profit are required.":"DEMO: simulated fills only; no exchange is contacted.")}
async function call(url,body){var h={"content-type":"application/json"};var r=await fetch(url,{method:body?"POST":"GET",headers:h,credentials:"same-origin",cache:"no-store",body:body?JSON.stringify(body):undefined});var j=await r.json().catch(function(){return{}});if(!r.ok&&r.status!==202)throw new Error(j.message||j.error||"HTTP "+r.status);return j}
function id(){var a=crypto.getRandomValues(new Uint8Array(12));return "eti"+Array.from(a,function(v){return v.toString(16).padStart(2,"0")}).join("")}
function positive(n){var v=Number($(n).value);return v>0?v:null}
async function order(side){
 if(busy||!armed)return;var qty=positive("td-qty"),type=$("td-type").value,price=positive("td-price"),sl=positive("td-sl"),tp=positive("td-tp"),sym=active,m=mode,lev=Number($("td-lev").value)||1,mm=marginMode;
 if(!qty){out("Enter a quantity.");return}if(type==="limit"&&!price){out("Enter a limit price.");return}
 if(m==="live"&&(!sl||!tp)){out("Live orders need a stop loss and take profit.");return}
 busy=true;
 try{
  var body={symbol:sym,side:side,type:type,quantity:qty,clientOrderId:id(),riskConfirmed:true,executionSource:{actorType:"manual_user",actorId:"trade-desk",sourceName:"Trade page"}};
  if(type==="limit")body.limitPrice=price;
  var summary=m.toUpperCase()+" "+side.toUpperCase()+" "+qty+" "+sym+" "+type+(price&&type==="limit"?" @ "+price:"");
  if(m==="live"){
   var t=await call("/api/market/ticker?venue=bitget&market=futures&category=USDT-FUTURES&symbol="+sym);
   Object.assign(body,{broker:"bitget",bitgetMarket:"usdt-futures",leverage:lev,marginMode:mm,tradeSide:"open",referencePrice:Number(t.lastPrice),referencePriceTimestamp:Date.now(),plan:{stop:sl,tp1:tp}});
   if(!window.confirm("REAL MONEY: "+summary+" · "+lev+"x "+mm+" · SL "+sl+" · TP "+tp+". Send to Bitget?"))return;
   var r=await call("/api/orders/live",body);out("Live order accepted by Bitget. ID "+r.brokerOrderId+". Confirm the fill in Bitget.");
  }else{
   body.broker="eti_paper";if(side==="buy"&&(sl||tp))body.plan={stop:sl,tp1:tp};
   if(!window.confirm(summary+". Place demo order?"))return;
   await call("/api/auth/session",{environment:"paper"});
   var d=await call("/api/orders",body);out(d.fill?"Demo filled at "+d.fill.price:"Demo order "+(d.order&&d.order.status||"resting"));
  }
 }catch(e){out("Order not placed: "+e.message)}finally{busy=false}
}
function describe(r){return (r.tradingStyle||"cycle")+": "+(r.skipped||r.submitted+" order(s) from "+r.evaluated+" pair(s)")+(r.outcomes||[]).map(function(o){return "\\n  "+o.symbol+" "+o.status+(o.reason?" · "+o.reason:"")}).join("")}
async function status(){try{var s=await call("/api/autotrade");running=!!(s.enabled&&s.control);$("td-status").textContent="Agents: "+(s.enabled?"ON":"OFF")+" · "+s.mode.toUpperCase()+(s.control?"\\nPairs: "+s.control.symbols.join(", ")+" · "+s.control.styles.join(" + ")+" · setups "+(s.control.setupFamilies||[]).join(", ")+" · strategies "+(s.control.strategies||[]).join(", ")+" · "+(s.control.leverage||1)+"x "+(s.control.marginMode||"isolated"):"\\nNo pairs sent yet; press Start.")+(s.liveBlockers.length?"\\nLive blocked: "+s.liveBlockers.join(", "):"")+(s.last?"\\nLast "+describe(s.last):"")}catch(e){$("td-status").textContent="Status unavailable: "+e.message}}
async function auto(action){
 if(busy)return;
 if(action!=="stop"&&!styles.length){out("Choose scalping, day trading or both.");return}if(action!=="stop"&&(!setupFamilies.length||!strategies.length)){out("Select at least one setup family and one signal strategy.");return}
 var body={action:action,mode:mode,symbols:pairs,styles:styles,setupFamilies:setupFamilies,strategies:strategies,leverage:leverage,marginMode:marginMode};
 if(action!=="stop"&&mode==="live"){body.confirm=window.prompt("Agents will trade REAL money on: "+pairs.join(", ")+". Up to "+leverage+"x "+marginMode+". Styles: "+styles.join(" + ").split("_").join(" ")+". Type LIVE to confirm.");if(body.confirm!=="LIVE"){out("Cancelled.");return}}
 busy=true;out("Working…");
 try{var r=await call("/api/autotrade",body);if(action==="start")lastSig=sig();out(action==="run"?r.results.map(describe).join("\\n"):action==="start"?"Auto-trade is ON. Agents run on the server, even with this page or phone closed. They trade only the selected pairs, when the council and risk checks approve.":"Auto-trade stopped. Open positions and resting orders are not closed.");await status()}
 catch(e){out(e.message)}finally{busy=false}
}
function mount(){
 var after=document.querySelector(".tt-ticker");if(!after)return;restore();lastSig=sig();after.after(box);chips();paintStyles();chart();loadLimits();
 var jump=document.createElement("button");jump.className="td-jump td-jump-btn tt-btn";jump.textContent="Trade / Auto-trade";jump.onclick=function(){box.scrollIntoView({behavior:"smooth"})};document.body.append(jump);
 $("td-demo").onclick=function(){setMode("demo")};$("td-live").onclick=function(){setMode("live")};
 $("td-arm").onclick=function(){arm(!armed)};
 $("td-buy").onclick=function(){order("buy")};$("td-sell").onclick=function(){order("sell")};
 $("td-type").onchange=function(){$("td-price").disabled=this.value!=="limit"};$("td-style-scalping").onclick=function(){toggleStyle("scalping")};$("td-style-day_trading").onclick=function(){toggleStyle("day_trading")};$("td-setup-liquidity_sweep_fvg").onclick=function(){toggleSetup("liquidity_sweep_fvg")};$("td-setup-breakout_retest").onclick=function(){toggleSetup("breakout_retest")};["scalp","intraday","swing","position"].forEach(function(k){$("td-strategy-"+k).onclick=function(){toggleStrategy(k)}});
 $("td-margin").onchange=function(){marginMode=this.value;save()};$("td-lev").onchange=function(){setLeverage(this.value)};$("td-lev-range").onchange=function(){setLeverage(this.value)};$("td-lev-range").oninput=function(){$("td-lev").value=this.value};
 $("td-add-btn").onclick=add;$("td-add").onkeydown=function(e){if(e.key==="Enter")add()};
 $("td-start").onclick=function(){auto("start")};$("td-run").onclick=function(){auto("run")};$("td-stop").onclick=function(){auto("stop")};
 fetch("/api/market/symbols?venue=bitget&market=futures&category=USDT-FUTURES").then(function(r){return r.json()}).then(function(d){$("td-list").replaceChildren.apply($("td-list"),(d.symbols||[]).filter(function(r){return r[3]==="futures"&&r[6]==="USDT-FUTURES"}).map(function(r){var o=document.createElement("option");o.value=r[0];return o}));var listed=(d.symbols||[]).filter(function(r){return r[3]==="futures"});if(listed.length){known={};listed.forEach(function(r){known[r[0]]=true})}var builtin=CATALOG.groups[0][1].map(function(q){return q[0]});(d.symbols||[]).forEach(function(r){var p=r[0];if(FX.test(p)&&builtin.indexOf(p)<0&&extra.indexOf(p)<0)extra.push(p)});chips()}).catch(function(){});
 status();setInterval(status,30000);
}
if(document.readyState==="loading")document.addEventListener("DOMContentLoaded",mount);else mount();
})();`;
