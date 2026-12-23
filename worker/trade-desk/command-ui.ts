export const COMMAND_CSS = `
.cc{--up:#0ecb81;--dn:#f6465d;--hi:#f0b90b;--mu:#848e9c;margin:8px 0;border:1px solid #2b3139;border-radius:10px;background:radial-gradient(120% 80% at 0 0,#1b2330,#0b0e11);color:#eaecef;font-variant-numeric:tabular-nums}
.cc *{box-sizing:border-box}
.cc-head{position:sticky;top:env(safe-area-inset-top,0px);z-index:20;background:#0f141bf2;border-bottom:1px solid #2b3139;border-radius:10px 10px 0 0;padding:10px 12px;display:grid;gap:8px}
.cc-row{display:flex;gap:8px;align-items:center;flex-wrap:wrap;justify-content:space-between}
.cc h2{margin:0;font-size:13px;letter-spacing:.12em;text-transform:uppercase}
.cc-dot{display:inline-block;width:8px;height:8px;border-radius:50%;background:var(--mu);margin-right:6px}.cc-dot.on{background:var(--up);animation:cc-p 1.4s infinite}
@keyframes cc-p{0%{box-shadow:0 0 0 0 #0ecb8199}100%{box-shadow:0 0 0 9px #0ecb8100}}
@media(prefers-reduced-motion:reduce){.cc-dot.on{animation:none}}
.cc-pnl{font-size:30px;font-weight:800;line-height:1.1}
.cc .up{color:var(--up)}.cc .dn{color:var(--dn)}.cc .mu{color:var(--mu);font-size:11px}
.cc button,.cc input{min-height:40px;border-radius:6px;border:1px solid #2b3139;background:#1e2329;color:#eaecef;padding:0 12px;font-size:14px}
.cc button.on{background:var(--hi);color:#111;border-color:var(--hi);font-weight:700}
.cc button.danger{border-color:var(--dn);color:var(--dn)}
.cc-tabs{display:flex;gap:6px;overflow-x:auto;padding:8px 12px 0}.cc-tabs button{flex:1 0 auto}
.cc-body{padding:12px;display:grid;gap:10px}
.cc-grid{display:grid;gap:8px;grid-template-columns:repeat(auto-fit,minmax(140px,1fr))}
.cc-card{background:#161a1e;border:1px solid #2b3139;border-radius:8px;padding:10px;display:grid;gap:6px;min-width:0;overflow-wrap:anywhere;font-size:12px}
.cc-card.up-edge{border-left:3px solid var(--up)}.cc-card.dn-edge{border-left:3px solid var(--dn)}
.cc-card b.big{font-size:18px}
.cc-steps{display:grid;grid-template-columns:repeat(5,1fr);gap:3px;text-align:center;font-size:10px}
.cc-steps span{padding:4px 0;border-radius:4px;background:#232932;color:var(--mu)}.cc-steps span.pass{background:#0ecb8133;color:var(--up)}.cc-steps span.fail{background:#f6465d33;color:var(--dn)}
.cc progress{width:100%;height:5px;accent-color:#f0b90b}
.cc svg{width:100%;height:120px;display:block}
`;

export const COMMAND_JS = `(function(){
"use strict";
var mode="demo",tab="Positions",data=null,token="",busy=false,open={},root,head,body,tabs,msg="";
try{token=sessionStorage.getItem("eti-cc-token")||""}catch(e){}
function h(tag,cls,text){var e=document.createElement(tag);if(cls)e.className=cls;if(text!==undefined&&text!==null)e.textContent=text;return e}
function add(p){for(var i=1;i<arguments.length;i++)if(arguments[i])p.appendChild(arguments[i]);return p}
function btn(text,cls,fn){var b=h("button",cls,text);b.type="button";b.onclick=fn;return b}
function num(v,d){return v===null||v===undefined||!isFinite(v)?"–":Number(v).toLocaleString("en-US",{maximumFractionDigits:d===undefined?2:d})}
function price(v){return num(v,v&&Math.abs(v)<10?5:2)}
function signed(v){return v===null||v===undefined||!isFinite(v)?"–":(v>0?"+":"")+num(v)}
function tone(v){return v>0?"up":v<0?"dn":""}
function time(v){var d=new Date(v);return v&&!isNaN(d)?d.toLocaleTimeString():""}
async function call(url,payload){var headers={"content-type":"application/json"};if(token)headers.authorization="Bearer "+token;var r=await fetch(url,{method:payload?"POST":"GET",headers:headers,credentials:"same-origin",cache:"no-store",body:payload?JSON.stringify(payload):undefined});var j=await r.json().catch(function(){return{}});if(!r.ok)throw new Error(j.message||j.error||"HTTP "+r.status);return j}
async function load(){var m=mode;try{var d=await call("/api/command?mode="+m);if(m===mode){data=d;render()}}catch(e){msg="Feed unavailable: "+e.message;render()}}
function setMode(m){mode=m;data=null;msg="";render();load()}
async function act(label,fn){if(busy||!window.confirm(label+"?"))return;busy=true;msg=label+"…";render();try{await fn();msg=label+": sent"}catch(e){msg=label+" failed: "+e.message}busy=false;render();load()}
async function closeOne(p){if(mode==="live")return call("/api/command",{action:"close",symbol:p.symbol,holdSide:p.side});await call("/api/auth/session",{environment:"paper"});var a=crypto.getRandomValues(new Uint8Array(12));var id="eti"+Array.from(a,function(v){return v.toString(16).padStart(2,"0")}).join("");return call("/api/orders",{broker:"eti_paper",symbol:p.symbol,side:p.side==="long"?"sell":"buy",type:"market",quantity:p.size,clientOrderId:id,riskConfirmed:true,executionSource:{actorType:"manual_user",actorId:"command-centre",sourceName:"Command centre"}})}
async function flatten(){var list=(data&&data.book.positions)||[];act("Stop agents and close "+list.length+" "+mode+" position(s)",async function(){var failed=[];try{await call("/api/autotrade",{action:"stop"})}catch(e){failed.push("agents: "+e.message)}for(var i=0;i<list.length;i++){try{await closeOne(list[i])}catch(e){failed.push(list[i].symbol+": "+e.message)}}if(failed.length)throw new Error(failed.join("; "))})}
function stat(label,value,cls){return add(h("div","cc-card"),h("span","mu",label),h("b","big "+(cls||""),value))}
function nextCycle(styles){var now=Date.now();return (styles||[]).map(function(s){var len=s==="scalping"?60000:900000,left=Math.ceil((len-now%len)/1000);return {name:s==="scalping"?"Scalping":"Day trading",left:left,done:1-left/(len/1000)}})}
function renderHead(){head.replaceChildren();var a=data&&data.agents,c=a&&a.control,on=!!(c&&c.enabled),acc=data&&data.book.account;
var title=add(h("h2"),h("span","cc-dot"+(on?" on":"")),document.createTextNode("Command centre"));
var modes=add(h("div","cc-row"),btn("DEMO",mode==="demo"?"on":"",function(){setMode("demo")}),btn("LIVE",mode==="live"?"on":"",function(){setMode("live")}));
var status=data?(data.killSwitch?"KILL SWITCH ON":on?"Agents trading "+c.mode.toUpperCase()+" · "+c.symbols.length+" pair(s) · "+(c.leverage||1)+"x "+(c.marginMode||"isolated"):"Agents idle"):"Connecting…";
var pnl=add(h("div"),h("div","mu",(mode==="live"?"Live":"Demo")+" PnL (realized + open) USDT"),h("div","cc-pnl "+tone(acc&&acc.total),acc?signed(acc.total):"–"),h("div","mu",status+(data?" · updated "+time(data.at):"")));
add(head,add(h("div","cc-row"),title,modes),add(h("div","cc-row"),pnl,btn("Stop & flatten","danger",flatten)));if(msg)add(head,h("div","mu",msg))}
function tokenCard(){var i=h("input");i.type="password";i.placeholder="API token";i.autocomplete="off";i.setAttribute("aria-label","API token");return add(h("div","cc-card"),h("span","",data.book.error),i,btn("Unlock","on",function(){token=i.value.trim();try{sessionStorage.setItem("eti-cc-token",token)}catch(e){}load()}))}
function positions(){var list=data.book.positions||[];if(!list.length)return [h("div","cc-card","No open positions.")];return list.map(function(p){var card=h("div","cc-card "+(p.pnl>=0?"up-edge":"dn-edge"));add(card,add(h("div","cc-row"),h("b","",p.symbol+" · "+p.side.toUpperCase()+(p.leverage?" "+p.leverage+"x":"")),h("b","big "+tone(p.pnl),signed(p.pnl)+" ("+signed(p.pnlPct)+"%)")),h("div","","Size "+num(p.size,6)+" · Entry "+price(p.entry)+" · Mark "+price(p.mark)),h("div","mu","SL "+price(p.stop)+" · TP "+price(p.target)+(p.liquidation?" · Liq "+price(p.liquidation):"")));
if(p.stop&&p.target&&p.target!==p.stop){var bar=h("progress");bar.max=1;bar.value=Math.min(1,Math.max(0,(p.mark-p.stop)/(p.target-p.stop)));bar.setAttribute("aria-label","Progress from stop to target");add(card,bar)}
add(card,btn("Close position","danger",function(){act("Close "+p.symbol+" "+mode+" "+p.side,function(){return closeOne(p)})}));return card})}
function row(o){return add(h("div","cc-card "+(o.side==="buy"||o.side==="long"?"up-edge":"dn-edge")),add(h("div","cc-row"),h("b","",o.symbol+" "+String(o.side||"").toUpperCase()),h("span","",o.status||"")),h("div","mu",(o.type||"")+" · size "+num(o.size,6)+" @ "+price(o.price)+(o.by?" · "+o.by:"")+(o.at?" · "+time(o.at):"")))}
function orders(){var out=[h("b","","Working orders")],w=data.book.orders||[],x=data.book.executions||[];if(!w.length)out.push(h("div","cc-card","None."));w.forEach(function(o){var c=row(o);if(mode==="live"&&o.id)add(c,btn("Cancel order","danger",function(){act("Cancel "+o.symbol+" order",function(){return call("/api/command",{action:"cancel",symbol:o.symbol,orderId:o.id})})}));out.push(c)});out.push(h("b","","Execution tape"));if(!x.length)out.push(h("div","cc-card","No executions yet."));x.forEach(function(o){out.push(row(o))});return out}
function stages(o){var r=o.reason||"",done=String(o.status).indexOf("order")>=0&&String(o.status).indexOf("_order_")>=0,fail=-1;if(/council|analysis|consensus_not_approved/.test(r))fail=0;if(/risk|stop|max_|position|account/.test(r))fail=1;if(/liquidity/.test(r))fail=2;if(/omnisignal|strategy/.test(r))fail=3;if(/council_or_risk/.test(r))fail=0;if(o.status==="blocked"&&fail<0)fail=4;var box=h("div","cc-steps");["Council","Risk","Liquidity","Strategy","Order"].forEach(function(name,i){add(box,h("span",done||(fail>0&&i<fail)?"pass":i===fail?"fail":"",name))});return box}
function agents(){var a=data.agents,c=a.control,last=a.last,out=[];if(c&&c.enabled)nextCycle(c.styles).forEach(function(n){var bar=h("progress");bar.max=1;bar.value=n.done;out.push(add(h("div","cc-card"),add(h("div","cc-row"),h("b","",n.name),h("span","","next cycle in "+n.left+"s")),bar))});
if(!last){out.push(h("div","cc-card","No agent cycle recorded yet."));return out}
out.push(h("div","mu","Last cycle "+time(last.at)+" · "+(last.tradingStyle||"")+" · "+(last.skipped||((last.submitted||0)+" order(s) from "+(last.evaluated||0)+" pair(s)"))));
(last.outcomes||[]).forEach(function(o){var council=o.council||{},diag=o.councilDiagnostics||council.councilDiagnostics||{},card=h("div","cc-card");add(card,add(h("div","cc-row"),h("b","",o.symbol+" · "+(o.action||council.action||"")),h("span","",o.status)),stages(o),h("div","mu",(o.reason||o.error||"")+(council.confidence?" · confidence "+Math.round(council.confidence*100)+"%":"")));
var reports=diag.reports||[];if(reports.length){add(card,btn((open[o.symbol]?"Hide ":"Show ")+reports.length+" agents","",function(){open[o.symbol]=!open[o.symbol];render()}));if(open[o.symbol]){var grid=h("div","cc-grid");reports.forEach(function(r){var bar=h("progress");bar.max=1;bar.value=r.confidence||0;add(grid,add(h("div","cc-card"),h("b",r.stance==="bullish"?"up":r.stance==="bearish"?"dn":"",r.agent+" · "+(r.stance||r.status||"")),bar,h("span","mu",r.summary||"")))});add(card,grid)}}out.push(card)});return out}
function chart(values){var NS="http://www.w3.org/2000/svg",s=document.createElementNS(NS,"svg");s.setAttribute("viewBox","0 0 300 100");s.setAttribute("preserveAspectRatio","none");s.setAttribute("role","img");s.setAttribute("aria-label","PnL curve");var min=Math.min.apply(null,values),max=Math.max.apply(null,values),span=max-min||1,line=document.createElementNS(NS,"polyline");line.setAttribute("points",values.map(function(v,i){return (i/(values.length-1)*300).toFixed(1)+","+(95-(v-min)/span*90).toFixed(1)}).join(" "));line.setAttribute("fill","none");line.setAttribute("stroke",values[values.length-1]>=values[0]?"#0ecb81":"#f6465d");line.setAttribute("stroke-width","2");line.setAttribute("vector-effect","non-scaling-stroke");s.appendChild(line);return s}
function performance(){var acc=data.book.account||{},curve=data.book.curve||[],grid=add(h("div","cc-grid"),stat("Equity",num(acc.equity)),stat("Available",num(acc.available)),stat("Open PnL",signed(acc.unrealized),tone(acc.unrealized)),stat("Realized",signed(acc.realized),tone(acc.realized)));if(acc.trades!==undefined)add(grid,stat("Closed trades",num(acc.trades,0)),stat("Win rate",acc.winRate===null?"–":num(acc.winRate,1)+"%"));var out=[grid,curve.length>1?add(h("div","cc-card"),h("span","mu",mode==="live"?"Cumulative realized PnL":"Equity curve"),chart(curve)):h("div","cc-card","The curve appears after two data points.")];(data.book.closed||[]).forEach(function(t){out.push(add(h("div","cc-card "+(t.pnl>=0?"up-edge":"dn-edge")),add(h("div","cc-row"),h("b","",t.symbol+" "+(t.side||"")),h("b",tone(t.pnl),signed(t.pnl))),h("div","mu",price(t.entry)+" → "+price(t.exit)+" · "+time(t.at))))});return out}
function render(){if(!root)return;renderHead();tabs.replaceChildren.apply(tabs,["Positions","Orders","Agents","Performance"].map(function(t){var count=data&&data.book.positions&&t==="Positions"?" ("+data.book.positions.length+")":"";return btn(t+count,t===tab?"on":"",function(){tab=t;render()})}));if(document.activeElement&&document.activeElement.type==="password"&&body.contains(document.activeElement))return;body.replaceChildren();if(!data){add(body,h("div","cc-card","Loading…"));return}if(data.book.locked&&tab!=="Agents"){add(body,tokenCard());return}if(data.book.error&&!data.book.locked)add(body,h("div","cc-card dn",data.book.error));var view={Positions:positions,Orders:orders,Agents:agents,Performance:performance}[tab]();view.forEach(function(e){add(body,e)})}
function mount(){var anchor=document.querySelector(".tt-ticker");if(!anchor)return;root=h("section","cc");root.id="command-centre";head=h("div","cc-head");tabs=h("div","cc-tabs");body=h("div","cc-body");add(root,head,tabs,body);anchor.before(root);render();load();setInterval(function(){if(!document.hidden&&!busy)load()},5000);setInterval(function(){if(!document.hidden&&tab==="Agents"&&data)render()},1000);document.addEventListener("visibilitychange",function(){if(!document.hidden)load()})}
if(document.readyState==="loading")document.addEventListener("DOMContentLoaded",mount);else mount();
})();`;
