export const TRADE_DESK_CSS = `
.td{margin:8px 0;padding:12px;background:#161a1e;border:1px solid #2b3139;border-radius:6px;display:grid;gap:10px}
.td h2{font-size:14px;margin:0}.td-row{display:flex;gap:6px;flex-wrap:wrap;align-items:end}.td-row>*{flex:1 1 130px}
.td button:disabled{opacity:.4}
.td button,.td input,.td select{min-height:44px;font-size:16px!important}
.td .on{background:#f0b90b!important;color:#111!important}.td .live.on{background:#f6465d!important;color:#fff!important}
.td .buy{background:#0ecb81!important;color:#07130e!important;font-weight:700}.td .sell{background:#f6465d!important;color:#fff!important;font-weight:700}
.td-chips{display:flex;gap:6px;flex-wrap:wrap}.td-chips span{display:flex}.td-check{flex-direction:row!important;align-items:center}
.td-out{font-size:12px;line-height:1.5;white-space:pre-wrap;overflow-wrap:anywhere;margin:0}
.tt-ticket label,.tt-two>*{min-width:0}.tt-ticket input{width:100%}.tt-two{grid-template-columns:repeat(2,minmax(0,1fr))!important}
.td-jump{position:fixed;left:10px;right:10px;bottom:calc(8px + env(safe-area-inset-bottom,0px));z-index:30;display:none}
@media(max-width:760px){.td-jump{display:block}body{padding-bottom:64px}}
`;
export const TRADE_DESK_JS = `(function(){
"use strict";
var $=function(id){return document.getElementById(id)},mode="demo",pairs=["BTCUSDT","ETHUSDT","SOLUSDT","EURUSDUSDT","GBPUSDUSDT","USDJPYUSDT"],active="BTCUSDT",busy=false,armed=false;
var FX=/^(EUR|GBP|USD|JPY|AUD|NZD|CAD|CHF|SGD|HKD|CNH|SEK|NOK|MXN|ZAR|TRY|PLN){2}USDT$/,seeded=pairs.slice();
function norm(t){var p=String(t).toUpperCase().replace(/[^A-Z0-9]/g,"");if(FX.test(p+"USDT"))p+="USDT";return /^[A-Z0-9]{5,20}$/.test(p)?p:null}
function save(){try{localStorage.setItem("eti-trade-desk",JSON.stringify({pairs:pairs,seeded:seeded}))}catch(e){}}
function restore(){try{var s=JSON.parse(localStorage.getItem("eti-trade-desk"));var p=(s.pairs||[]).map(norm).filter(Boolean).slice(0,30);if(p.length){var old=s.seeded||[];seeded.forEach(function(q){if(old.indexOf(q)<0&&p.indexOf(q)<0&&p.length<30)p.push(q)});pairs=p;active=p[0];old.forEach(function(q){if(seeded.indexOf(q)<0)seeded.push(q)})}}catch(e){}}
function note(t){$("td-add-note").textContent=t}
function add(){var p=norm($("td-add").value);if(!p){note("Enter a pair such as XRPUSDT or EUR/USD.");return}if(pairs.indexOf(p)<0){if(pairs.length>=30){note("30 pairs is the maximum. Remove one first.");return}pairs.unshift(p)}$("td-add").value="";note("Added "+p+".");select(p);save()}
var box=document.createElement("section");box.className="td";box.id="trade-desk";
box.innerHTML='<h2>Order entry &amp; auto-trade</h2>'
+'<div class="td-row"><button id="td-demo" class="on">DEMO</button><button id="td-live" class="live">LIVE</button></div>'
+'<div class="td-row"><input id="td-add" list="td-list" placeholder="Add pair, e.g. XRPUSDT or EUR/USD" aria-label="Add trading pair"><datalist id="td-list"></datalist><button id="td-add-btn">Add pair</button></div><p id="td-add-note" class="td-out" role="status"></p><div id="td-pairs" class="td-chips"></div>'
+'<div class="td-row"><label>Style<select id="td-style"><option value="day_trading">Day trading (15m)</option><option value="scalping">Scalping (1m)</option></select></label><label>Order type<select id="td-type"><option value="market">Market</option><option value="limit">Limit</option></select></label></div>'
+'<div class="td-row"><label>Quantity (base asset)<input id="td-qty" inputmode="decimal"></label><label>Limit price<input id="td-price" inputmode="decimal" disabled></label><label>Stop loss<input id="td-sl" inputmode="decimal"></label><label>Take profit<input id="td-tp" inputmode="decimal"></label></div>'
+'<input id="td-token" type="password" autocomplete="off" placeholder="Execution token (needed for live and auto-trade; not saved)" aria-label="Execution token">'
+'<button id="td-arm" aria-pressed="false">Enable order entry</button>'
+'<div class="td-row"><button id="td-buy" class="buy" disabled>Buy</button><button id="td-sell" class="sell" disabled>Sell</button></div>'
+'<div class="td-row"><label class="td-check"><input type="checkbox" id="td-scalp">Auto scalping</label><label class="td-check"><input type="checkbox" id="td-day" checked>Auto day trading</label></div>'
+'<div class="td-row"><button id="td-start" class="buy">Start auto-trade</button><button id="td-run">Run agents now</button><button id="td-stop" class="sell">Stop</button></div>'
+'<p id="td-status" class="td-out">Loading agent status…</p><p id="td-out" class="td-out" role="status" aria-live="polite"></p>';
function out(t){$("td-out").textContent=t}
function chips(){$("td-pairs").replaceChildren.apply($("td-pairs"),pairs.map(function(p){var w=document.createElement("span"),b=document.createElement("button"),x=document.createElement("button");b.textContent=p;b.className=p===active?"on":"";b.onclick=function(){select(p)};x.textContent="×";x.setAttribute("aria-label","Remove "+p);x.onclick=function(){if(pairs.length<2)return;pairs=pairs.filter(function(q){return q!==p});if(active===p)select(pairs[0]);else chips();save()};w.append(b,x);return w}))}
function chart(){var s=$("tt-symbol"),i=$("tt-interval"),l=$("tt-load");if(!s||!i||!l)return;s.value=active;i.value=$("td-style").value==="scalping"?"1m":"15m";i.dispatchEvent(new Event("change"))}
function select(p){active=p;chips();chart()}
function arm(on){armed=on;var b=$("td-arm");b.classList.toggle("on",on);b.setAttribute("aria-pressed",String(on));b.textContent=on?"Order entry ENABLED · tap to lock":"Enable order entry";$("td-buy").disabled=$("td-sell").disabled=!on}
function setMode(m){if(m!==mode)arm(false);mode=m;$("td-demo").classList.toggle("on",m==="demo");$("td-live").classList.toggle("on",m==="live");out(m==="live"?"LIVE: real money on Bitget USDT futures. Stop loss and take profit are required.":"DEMO: simulated fills only; no exchange is contacted.")}
async function call(url,body,token){var h={"content-type":"application/json"};if(token)h.authorization="Bearer "+$("td-token").value.trim();var r=await fetch(url,{method:body?"POST":"GET",headers:h,credentials:"same-origin",cache:"no-store",body:body?JSON.stringify(body):undefined});var j=await r.json().catch(function(){return{}});if(!r.ok&&r.status!==202)throw new Error(j.message||j.error||"HTTP "+r.status);return j}
function id(){var a=crypto.getRandomValues(new Uint8Array(12));return "eti"+Array.from(a,function(v){return v.toString(16).padStart(2,"0")}).join("")}
function positive(n){var v=Number($(n).value);return v>0?v:null}
async function order(side){
 if(busy||!armed)return;var qty=positive("td-qty"),type=$("td-type").value,price=positive("td-price"),sl=positive("td-sl"),tp=positive("td-tp"),sym=active,m=mode;
 if(!qty){out("Enter a quantity.");return}if(type==="limit"&&!price){out("Enter a limit price.");return}
 if(m==="live"&&(!sl||!tp||!$("td-token").value)){out("Live orders need the execution token, stop loss and take profit.");return}
 busy=true;
 try{
  var body={symbol:sym,side:side,type:type,quantity:qty,clientOrderId:id(),riskConfirmed:true,executionSource:{actorType:"manual_user",actorId:"trade-desk",sourceName:"Trade page"}};
  if(type==="limit")body.limitPrice=price;
  var summary=m.toUpperCase()+" "+side.toUpperCase()+" "+qty+" "+sym+" "+type+(price&&type==="limit"?" @ "+price:"");
  if(m==="live"){
   var t=await call("/api/market/ticker?venue=bitget&market=futures&category=USDT-FUTURES&symbol="+sym);
   Object.assign(body,{broker:"bitget",bitgetMarket:"usdt-futures",leverage:1,marginMode:"isolated",tradeSide:"open",referencePrice:Number(t.lastPrice),referencePriceTimestamp:Date.now(),plan:{stop:sl,tp1:tp}});
   if(!window.confirm("REAL MONEY: "+summary+" · SL "+sl+" · TP "+tp+". Send to Bitget?"))return;
   var r=await call("/api/orders/live",body,true);out("Live order accepted by Bitget. ID "+r.brokerOrderId+". Confirm the fill in Bitget.");
  }else{
   body.broker="eti_paper";if(side==="buy"&&(sl||tp))body.plan={stop:sl,tp1:tp};
   if(!window.confirm(summary+". Place demo order?"))return;
   await call("/api/auth/session",{environment:"paper"});
   var d=await call("/api/orders",body);out(d.fill?"Demo filled at "+d.fill.price:"Demo order "+(d.order&&d.order.status||"resting"));
  }
 }catch(e){out("Order not placed: "+e.message)}finally{busy=false}
}
function describe(r){return (r.tradingStyle||"cycle")+": "+(r.skipped||r.submitted+" order(s) from "+r.evaluated+" pair(s)")+(r.outcomes||[]).map(function(o){return "\\n  "+o.symbol+" "+o.status+(o.reason?" · "+o.reason:"")}).join("")}
async function status(){try{var s=await call("/api/autotrade");$("td-status").textContent="Agents: "+(s.enabled?"ON":"OFF")+" · "+s.mode.toUpperCase()+(s.source==="worker_defaults"?" (Worker default, not yet set from this page)":"")+(s.control?"\\nPairs: "+s.control.symbols.join(", ")+" · "+s.control.styles.join(" + "):"")+(s.liveBlockers.length?"\\nLive blocked: "+s.liveBlockers.join(", "):"")+(s.last?"\\nLast "+describe(s.last):"")}catch(e){$("td-status").textContent="Status unavailable: "+e.message}}
async function auto(action){
 if(busy)return;if(!$("td-token").value){out("Enter the execution token first.");return}
 var styles=[];if($("td-scalp").checked)styles.push("scalping");if($("td-day").checked)styles.push("day_trading");
 var body={action:action,mode:mode,symbols:pairs,styles:styles};
 if(action!=="stop"&&mode==="live"){body.confirm=window.prompt("Agents will trade REAL money. Type LIVE to confirm.");if(body.confirm!=="LIVE"){out("Cancelled.");return}}
 busy=true;out("Working…");
 try{var r=await call("/api/autotrade",body,true);out(action==="run"?r.results.map(describe).join("\\n"):action==="start"?"Auto-trade is ON. Agents run on schedule, even with this phone closed. They trade only when the council and risk checks approve.":"Auto-trade stopped. Open positions and resting orders are not closed.");await status()}
 catch(e){out(e.message)}finally{busy=false}
}
function mount(){
 var after=document.querySelector(".tt-ticker");if(!after)return;restore();after.after(box);chips();
 var jump=document.createElement("button");jump.className="td-jump td-jump-btn tt-btn";jump.textContent="Trade / Auto-trade";jump.onclick=function(){box.scrollIntoView({behavior:"smooth"})};document.body.append(jump);
 $("td-demo").onclick=function(){setMode("demo")};$("td-live").onclick=function(){setMode("live")};
 $("td-arm").onclick=function(){arm(!armed)};
 $("td-buy").onclick=function(){order("buy")};$("td-sell").onclick=function(){order("sell")};
 $("td-type").onchange=function(){$("td-price").disabled=this.value!=="limit"};$("td-style").onchange=chart;
 $("td-add-btn").onclick=add;$("td-add").onkeydown=function(e){if(e.key==="Enter")add()};
 $("td-start").onclick=function(){auto("start")};$("td-run").onclick=function(){auto("run")};$("td-stop").onclick=function(){auto("stop")};
 fetch("/api/market/symbols?venue=bitget&market=futures&category=USDT-FUTURES").then(function(r){return r.json()}).then(function(d){$("td-list").replaceChildren.apply($("td-list"),(d.symbols||[]).filter(function(r){return r[3]==="futures"&&r[6]==="USDT-FUTURES"}).map(function(r){var o=document.createElement("option");o.value=r[0];return o}));(d.symbols||[]).forEach(function(r){var p=r[0];if(FX.test(p)&&seeded.indexOf(p)<0){seeded.push(p);if(pairs.indexOf(p)<0&&pairs.length<30)pairs.push(p)}});chips()}).catch(function(){});
 status();setInterval(status,30000);
}
if(document.readyState==="loading")document.addEventListener("DOMContentLoaded",mount);else mount();
})();`;
