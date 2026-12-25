/** Five answers above the Trade tabs, on web and in the Android WebView. Reads the snapshot the page already fetches. */
export const GLANCE_JS = `;(function(){
"use strict";
var data=null,got=0,shut=false,box=null;try{shut=localStorage.getItem("eti-glance-shut")==="1"}catch(e){}
function money(v){return v===null||v===undefined||!isFinite(v)?"–":Number(v).toLocaleString("en-US",{maximumFractionDigits:2})}
function signed(v){return v===null||v===undefined||!isFinite(v)?"–":(v>0?"+":"")+money(v)}
function words(v){return String(v||"").split("_").join(" ")}
function state(s,live){s=String(s||"").toLowerCase();var sim=live?"":"Simulated: ";
if(s==="filled")return sim+"Filled";if(s==="partially_filled")return sim+"Partly filled";
if(/^(accepted|executed|resting)$/.test(s))return live?"Exchange accepted":"Simulated: "+s;
if(s==="rejected")return live?"Refused, not sent":"Simulated: rejected";
if(/^(broker_rejected|cancel_rejected)$/.test(s))return "Exchange rejected";
if(/^(unknown|unconfirmed|sending)$/.test(s))return "Not confirmed";
return sim+(words(s)||"Status not recorded")}
function summarize(d){
var b=d.book||{},a=b.account||{},live=d.mode==="live",ps=b.positions||[],pend=(b.pending&&b.pending.orders)||[],agents=d.agents||{},c=agents.control,last=agents.last,team=(d.team&&d.team.agents)||[];
if(b.locked)return [{tab:"Positions",title:"Account locked",head:"Unlock to see the system state",lines:[]}];
var long=0,short=0;ps.forEach(function(p){var v=p.size*(p.mark||p.entry);if(p.side==="long")long+=v;else short+=v});
var known=!(b.error&&!ps.length),bare=ps.filter(function(p){return !p.tpsl||p.tpsl.state!=="active"&&p.tpsl.state!=="waiting"}).length,unsure=pend.filter(function(o){return o.status==="Execution unknown"}).length;
function who(s){return team.filter(function(x){return x.status===s})}
var busy=team.filter(function(x){return x.status!=="Idle"}),outs=(last&&last.outcomes)||[],ex=b.executions||[];
var states=ex.map(function(x){return state(x.status,live)}),n=function(re){return states.filter(function(s){return re.test(s)}).length};
return [
{tab:"Positions",title:"Money",head:"Equity "+money(a.equity),tone:a.total,lines:["P&L total "+signed(a.total)+" · today "+signed(a.today),"Open P&L "+signed(a.unrealized)+" · margin "+money(a.usedMargin),known?"Exposure long "+money(long)+" · short "+money(short)+" · net "+signed(long-short):"Exposure unknown: positions not read"]},
{tab:unsure?"Orders":"Positions",title:"Trading",head:(known?ps.length:"–")+" open · "+(b.pending?pend.length:"–")+" pending",warn:bare>0||unsure>0,lines:ps.slice(0,3).map(function(p){return p.symbol+" "+p.side+" "+signed(p.pnl)}).concat(ps.length>3?["+"+(ps.length-3)+" more"]:[],bare?[bare+" without full TPSL"]:[],unsure?[unsure+" order(s) with unknown outcome"]:[])},
{tab:"Bots",title:"Agents",head:d.killSwitch?"Kill switch on":c&&c.enabled?"Auto-trade ON":"Auto-trade OFF",warn:!!d.killSwitch||who("Execution error").length>0,lines:!d.team?["Agent roster unavailable"]:[who("Analysing").length+who("Monitoring").length+" analysing · "+who("Executing").length+" executing · "+who("Managing position").length+" managing"].concat(who("Execution error").length?[who("Execution error").length+" in error"]:[],busy.slice(0,3).map(function(x){return x.name+": "+x.status}))},
{tab:"Logs",title:"Why taken or rejected",head:last?outs.length+" decision(s) · "+new Date(last.at).toLocaleTimeString():"No cycle recorded",lines:last&&last.skipped?["Cycle skipped: "+words(last.skipped)]:outs.slice(0,4).map(function(o){return o.symbol+": "+words(o.status)+(o.reason||o.error?" · "+words(o.reason||o.error):"")})},
{tab:"Orders",title:live?"Exchange execution":"Simulated execution",head:ex.length?n(/accepted|Filled|filled/)+" accepted · "+n(/rejected|Refused/)+" rejected · "+n(/Not confirmed/)+" unconfirmed":"No orders recorded",warn:n(/Not confirmed/)>0,lines:ex.slice(0,4).map(function(x,i){return x.symbol+" "+(x.side||"")+": "+states[i]})}]}
function el(t,cls,text){var e=document.createElement(t);if(cls)e.className=cls;if(text)e.textContent=text;return e}
function render(){var root=document.getElementById("command-centre");if(!root||!data)return;
if(!box||!box.isConnected){box=el("section","cc-pane");box.setAttribute("aria-label","System state at a glance");box.style.padding="10px 12px 0";root.insertBefore(box,root.lastChild)}
var stale=Date.now()-got>15000,err=data.book&&data.book.error,top=el("div","cc-row"),b=el("button","",shut?"Show summary":"Hide summary");b.type="button";b.onclick=function(){shut=!shut;try{localStorage.setItem("eti-glance-shut",shut?"1":"0")}catch(e){}render()};
top.appendChild(el("span",stale||err?"warn":"mu",(data.mode==="live"?"LIVE":"DEMO")+" · "+(stale?"STALE, last read ":err?"Partial data, read ":"Read ")+new Date(data.at).toLocaleTimeString()));top.appendChild(b);box.replaceChildren(top);
if(err)box.appendChild(el("div","warn",err));if(shut)return;
var grid=el("div","cc-grid");summarize(data).forEach(function(s){var card=el("div","cc-card");card.setAttribute("role","button");card.tabIndex=0;card.style.cursor="pointer";card.appendChild(el("span","mu",s.title));card.appendChild(el("b",s.warn?"warn":s.tone>0?"up":s.tone<0?"dn":"",s.head));s.lines.forEach(function(t){card.appendChild(el("div","",t))});
card.onclick=function(){if(window.etiTradeTab)window.etiTradeTab(s.tab)};card.onkeydown=function(e){if(e.key==="Enter"||e.key===" "){e.preventDefault();card.onclick()}};grid.appendChild(card)});box.appendChild(grid)}
window.etiGlance={summarize:summarize};
var plain=window.fetch;if(!plain)return;
window.fetch=function(url){var wanted=String(url).indexOf("/api/command?mode=")===0,p=plain.apply(this,arguments);if(wanted)p.then(function(r){if(!r.ok)return;return r.clone().json().then(function(d){data=d;got=Date.now();render()})}).catch(function(){});return p};
setInterval(function(){if(data&&!document.hidden&&Date.now()-got>15000)render()},5000);
})();`;
