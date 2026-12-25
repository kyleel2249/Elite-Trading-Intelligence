/** Keyless futures demo served at /demo. Runs in the browser on Bitget public market data; it can never place an exchange order. */
export const DEMO_CSP = "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src https://api.bitget.com; base-uri 'none'; form-action 'none'; frame-ancestors 'none'";

export const DEMO_HTML = String.raw`<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover"><title>Sigmael Demo</title>
<style>
:root{color-scheme:dark}*{box-sizing:border-box}body{margin:0;background:#0b0e11;color:#e8edf2;font:15px system-ui,sans-serif;padding:12px 12px calc(12px + env(safe-area-inset-bottom))}
main{max-width:960px;margin:auto;display:grid;gap:12px;grid-template-columns:1fr}@media(min-width:760px){main{grid-template-columns:1fr 1fr}.wide{grid-column:1/-1}}
section{background:#12161c;border-radius:14px;padding:14px;min-width:0}h1{font-size:18px;margin:0 0 8px}h2{font-size:14px;margin:0 0 8px;color:#8b94a3}
button,input,select{font:inherit;color:inherit;background:#1a2029;border:1px solid #2a323d;border-radius:10px;padding:10px;width:100%}button{cursor:pointer;font-weight:700}button:disabled{opacity:.4}
.row{display:flex;gap:8px;margin-top:8px}.row>*{flex:1;min-width:0}.buy{background:#0f7a5f}.sell{background:#a8323e}.on{border-color:#22d3ee;color:#22d3ee}
label{font-size:12px;color:#8b94a3;display:block}.big{font-size:28px;font-weight:800}.muted{color:#8b94a3;font-size:12px}.up{color:#2ebd85}.down{color:#f6465d}
.item{border-top:1px solid #2a323d;padding:8px 0;font-size:13px}#msg{color:#22d3ee;min-height:20px;margin-top:8px;font-size:13px}
</style></head><body><main>
<section class="wide"><h1>Sigmael Demo <span class="muted">virtual funds, no API keys</span></h1><div class="row" id="tabs"></div><div class="big" id="price">--</div><div class="muted" id="quote">Connecting to Bitget</div></section>
<section><h2>ORDER</h2>
<div class="row"><label>Type<select id="type"><option value="market">Market</option><option value="limit">Limit</option></select></label><label>Limit price<input id="limit" inputmode="decimal"></label></div>
<div class="row"><label>Size<input id="size" inputmode="decimal"></label><label>Leverage<input id="lev" inputmode="numeric" value="5"></label></div>
<div class="row"><label>Take profit<input id="tp" inputmode="decimal"></label><label>Stop loss<input id="sl" inputmode="decimal"></label></div>
<div class="muted" id="rules"></div><div class="row"><button class="buy" id="long">Open long</button><button class="sell" id="short">Open short</button></div><div id="msg" role="status"></div></section>
<section><h2>ACCOUNT (USDT, isolated margin)</h2><div class="big" id="equity">--</div><div class="muted" id="acct"></div><div class="row"><button id="csv">Export CSV</button><button id="reset">Reset</button></div></section>
<section class="wide"><h2>POSITIONS AND ORDERS</h2><div id="open"></div></section>
<section class="wide"><h2>HISTORY</h2><div id="hist"></div></section>
</main><script>
"use strict";
var API="https://api.bitget.com/api/v2/mix/market/",PT="productType=usdt-futures",SYMS=["XAUUSDT","GBPUSDUSDT","EURUSDUSDT"],KEY="sigmael-demo-v1";
var sym=SYMS[0],spec={},tick={},fund={},S=load(),ready=false,busy=false;
function fresh(){return{cash:10000,pos:[],ord:[],hist:[],seen:Date.now()}}
function load(){try{var v=JSON.parse(localStorage.getItem(KEY));if(v&&isFinite(v.cash))return v}catch(e){}return fresh()}
function save(){try{localStorage.setItem(KEY,JSON.stringify(S))}catch(e){say("This browser is blocking storage; the account will not be kept.")}}
function $(i){return document.getElementById(i)}
function say(t){$("msg").textContent=t}
function get(path){return fetch(API+path,{signal:AbortSignal.timeout(8000)}).then(function(r){return r.json()}).then(function(j){if(j.code!=="00000")throw new Error(j.msg||"Bitget error");return j.data})}
function f(n,d){return isFinite(n)?Number(n).toFixed(d===undefined?2:d):"--"}
function dp(s){return spec[s]?Number(spec[s].pricePlace):2}
function dir(p){return p.side==="long"?1:-1}
function rate(s,k,d){var v=Number(spec[s]&&spec[s][k]);return v>0?v:d}
function mmr(s,notional){var t=(spec[s]&&spec[s].tiers)||[];for(var i=0;i<t.length;i++)if(notional<=Number(t[i].endUnit))return Number(t[i].keepMarginRate);return t.length?Number(t[t.length-1].keepMarginRate):0.005}
function liq(p){var m=mmr(p.sym,p.qty*p.entry)+rate(p.sym,"takerFeeRate",0.0006),d=dir(p);return(p.entry*p.qty-d*p.margin)/(p.qty*(1-d*m))}
function log(o){o.t=Date.now();S.hist.unshift(o);S.hist=S.hist.slice(0,500)}
function close(p,price,why,maker){var i=S.pos.indexOf(p);if(i<0)return;var fee=price*p.qty*rate(p.sym,maker?"makerFeeRate":"takerFeeRate",0.0006),pnl=(price-p.entry)*p.qty*dir(p),back=why==="Liquidated"?0:Math.max(0,p.margin+pnl-fee);S.cash+=back;S.pos.splice(i,1);log({sym:p.sym,side:p.side,qty:p.qty,price:price,why:why,net:back-p.margin0-p.fees})}
function fill(o,price,maker){var fee=price*o.qty*rate(o.sym,maker?"makerFeeRate":"takerFeeRate",0.0006),margin=price*o.qty/o.lev;S.cash+=(o.hold||0)-margin-fee;
var p=S.pos.find(function(x){return x.sym===o.sym&&x.side===o.side});
if(p){p.entry=(p.entry*p.qty+price*o.qty)/(p.qty+o.qty);p.qty=Number((p.qty+o.qty).toFixed(8));p.margin+=margin;p.margin0+=margin;p.fees+=fee;if(o.tp)p.tp=o.tp;if(o.sl)p.sl=o.sl}
else S.pos.push({sym:o.sym,side:o.side,qty:o.qty,entry:price,margin:margin,margin0:margin,fees:fee,tp:o.tp,sl:o.sl,t:o.t,fund:fund[o.sym]?fund[o.sym].next:0});
log({sym:o.sym,side:o.side,qty:o.qty,price:price,why:maker?"Limit filled":"Opened",net:-fee})}
/* One price step. lo/hi cover a whole candle during catch-up and are equal for live ticks. Liquidation and stop are checked before profit. */
function step(s,lo,hi,open,bid,ask,mlo,mhi,at){
S.ord.slice().forEach(function(o){if(o.sym!==s||o.t>at)return;var long=o.side==="long";if(long?(ask===null?lo:ask)<=o.price:(bid===null?hi:bid)>=o.price){S.ord.splice(S.ord.indexOf(o),1);fill(o,o.price,true)}});
S.pos.slice().forEach(function(p){if(p.sym!==s||p.t>at)return;var long=p.side==="long",l=liq(p);
if(long?mlo<=l:mhi>=l)close(p,l,"Liquidated");
else if(p.sl&&(long?lo<=p.sl:hi>=p.sl))close(p,long?Math.min(p.sl,open):Math.max(p.sl,open),"Stop loss");
else if(p.tp&&(long?hi>=p.tp:lo<=p.tp))close(p,p.tp,"Take profit")})}
function funding(s,now){var fd=fund[s];if(!fd)return;S.pos.forEach(function(p){if(p.sym!==s)return;if(!p.fund)p.fund=fd.next;var n=0;while(p.fund&&now>=p.fund&&n<100){var pay=p.qty*Number(tick[s].markPrice)*Number(tick[s].fundingRate||0)*dir(p);p.margin-=pay;p.fund+=fd.every;n++;log({sym:s,side:p.side,qty:p.qty,price:Number(tick[s].markPrice),why:"Funding",net:-pay})}})}
function place(side){
var c=spec[sym],t=tick[sym];if(!ready||!c||!t||Date.now()-t.at>10000)return say("Waiting for a fresh Bitget price.");
var qty=Number($("size").value),lev=Number($("lev").value),type=$("type").value,long=side==="long",mkt=Number(long?t.askPr:t.bidPr),px=type==="limit"?Number($("limit").value):mkt,tp=Number($("tp").value)||0,sl=Number($("sl").value)||0;
var mult=Number(c.sizeMultiplier),min=Number(c.minTradeNum),max=Number(c.maxLever),minU=Number(c.minTradeUSDT)||0;
if(!(qty>=min)||Math.abs(qty/mult-Math.round(qty/mult))>1e-6)return say("Size must be at least "+min+" in steps of "+mult+".");
if(!(Number.isInteger(lev)&&lev>=1&&lev<=max))return say("Leverage must be a whole number from 1 to "+max+".");
if(!(px>0))return say("Enter a limit price.");
if(qty*px<minU)return say("Order value must be at least "+minU+" USDT.");
var d=long?1:-1;if(tp&&(tp-px)*d<=0)return say("Take profit is on the wrong side of the price.");if(sl&&(px-sl)*d<=0)return say("Stop loss is on the wrong side of the price.");
var marketable=type==="market"||(long?px>=mkt:px<=mkt),p=marketable?mkt:px,need=p*qty/lev+p*qty*rate(sym,"takerFeeRate",0.0006);
if(need>S.cash)return say("Not enough available balance: "+f(need)+" USDT needed.");
var o={id:String(Date.now())+Math.random(),sym:sym,side:side,qty:qty,lev:lev,price:px,tp:tp,sl:sl,t:Date.now()};
if(marketable){fill(o,mkt,false);say("Filled at "+f(mkt,dp(sym)))}else{o.hold=need;S.cash-=need;S.ord.push(o);say("Limit order resting.")}
save();render()}
function el(tag,text,cls){var e=document.createElement(tag);e.textContent=text;if(cls)e.className=cls;return e}
function item(text,cls,label,fn){var d=el("div","","item");d.appendChild(el("div",text,cls));if(label){var b=el("button",label);b.onclick=fn;d.appendChild(b)}return d}
function render(){
var t=tick[sym],eq=S.cash,used=0,un=0;
if(t){$("price").textContent=f(Number(t.lastPr),dp(sym));$("quote").textContent=(Date.now()-t.at>10000?"STALE  ":"")+"Bid "+t.bidPr+"  Ask "+t.askPr+"  Mark "+t.markPrice+"  Funding "+f(Number(t.fundingRate)*100,4)+"%"}else{$("price").textContent="--"}
var c=spec[sym];$("rules").textContent=c?"Min "+c.minTradeNum+", step "+c.sizeMultiplier+", max "+c.maxLever+"x, taker "+f(c.takerFeeRate*100,3)+"%":"";
var box=$("open");box.textContent="";
S.pos.forEach(function(p){var k=tick[p.sym],u=k?(Number(k.markPrice)-p.entry)*p.qty*dir(p):0;used+=p.margin;un+=u;box.appendChild(item(p.sym+" "+p.side+" "+p.qty+" @ "+f(p.entry,dp(p.sym))+" | PnL "+f(u)+" ("+f(u/p.margin*100,1)+"%) | Liq "+f(liq(p),dp(p.sym))+" | TP "+(p.tp||"-")+" SL "+(p.sl||"-"),u>=0?"up":"down","Close at market",function(){var q=tick[p.sym];if(!q||Date.now()-q.at>10000)return say("Waiting for a fresh Bitget price.");close(p,Number(p.side==="long"?q.bidPr:q.askPr),"Closed");save();render()}))});
S.ord.forEach(function(o){used+=o.hold;box.appendChild(item(o.sym+" limit "+o.side+" "+o.qty+" @ "+o.price,"muted","Cancel",function(){var i=S.ord.indexOf(o);if(i>=0){S.cash+=o.hold;S.ord.splice(i,1);save();render()}}))});
if(!box.firstChild)box.appendChild(el("div","Nothing open","muted"));
eq+=used+un;$("equity").textContent=f(eq);$("acct").textContent="Available "+f(S.cash)+" | In use "+f(used)+" | Unrealised "+f(un)+" | Return "+f((eq-10000)/100)+"%";
var h=$("hist");h.textContent="";S.hist.slice(0,50).forEach(function(x){h.appendChild(item(new Date(x.t).toLocaleString()+" | "+x.sym+" "+x.side+" "+x.qty+" @ "+f(x.price,dp(x.sym))+" | "+x.why+" | "+f(x.net),x.net>=0?"up":"down"))})}
function poll(){if(busy||!ready)return;busy=true;
Promise.all(SYMS.map(function(s){return get("ticker?"+PT+"&symbol="+s).then(function(d){var t=d[0];t.at=Date.now();tick[s]=t;var last=Number(t.lastPr),mark=Number(t.markPrice);funding(s,t.at);step(s,last,last,last,Number(t.bidPr),Number(t.askPr),mark,mark,t.at)}).catch(function(){})})).then(function(){if(SYMS.every(function(s){return tick[s]&&Date.now()-tick[s].at<10000}))S.seen=Date.now();busy=false;save();render()})}
/* Replay the 1m candles missed while the page was closed, so stops, targets, limits and liquidations still happen. */
function catchUp(){var from=Math.max(S.seen,Date.now()-1000*60000);var need=SYMS.filter(function(s){return S.pos.concat(S.ord).some(function(x){return x.sym===s})});if(Date.now()-S.seen<120000)return Promise.resolve();
return Promise.all(need.map(function(s){return get("candles?"+PT+"&symbol="+s+"&granularity=1m&limit=1000&startTime="+Math.floor(from)+"&endTime="+Date.now()).then(function(rows){rows.forEach(function(k){var at=Number(k[0]);if(at<from)return;step(s,Number(k[3]),Number(k[2]),Number(k[1]),null,null,Number(k[3]),Number(k[2]),at)})})}))}
function boot(){
Promise.all(SYMS.map(function(s){return Promise.all([get("contracts?"+PT+"&symbol="+s),get("query-position-lever?"+PT+"&symbol="+s).catch(function(){return[]}),get("funding-time?"+PT+"&symbol="+s).catch(function(){return[]})]).then(function(r){spec[s]=r[0][0];spec[s].tiers=r[1];var ft=r[2][0];if(ft)fund[s]={next:Number(ft.nextFundingTime),every:Number(ft.ratePeriod||8)*3600000}})}))
.then(catchUp).then(function(){ready=true;poll()}).catch(function(e){$("quote").textContent="Cannot reach Bitget: "+e.message+". Retrying.";setTimeout(boot,5000)})}
SYMS.forEach(function(s){var b=el("button",s.replace(/USDT$/,""),s===sym?"on":"");b.onclick=function(){sym=s;Array.prototype.forEach.call($("tabs").children,function(x){x.className=x===b?"on":""});["limit","tp","sl","size"].forEach(function(i){$(i).value=""});render()};$("tabs").appendChild(b)});
$("long").onclick=function(){place("long")};$("short").onclick=function(){place("short")};
$("reset").onclick=function(){if(confirm("Reset the demo account to 10,000 USDT?")){S=fresh();save();render()}};
$("csv").onclick=function(){var rows=["time,symbol,side,size,price,event,net"].concat(S.hist.map(function(x){return[new Date(x.t).toISOString(),x.sym,x.side,x.qty,x.price,x.why,x.net].join(",")}));var a=document.createElement("a");a.href="data:text/csv;charset=utf-8,"+encodeURIComponent(rows.join("\n"));a.download="sigmael-demo.csv";a.click()};
render();boot();setInterval(poll,2000);
</script></body></html>`;
