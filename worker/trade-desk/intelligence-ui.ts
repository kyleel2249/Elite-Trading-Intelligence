export const INTELLIGENCE_HTML = `<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Trade intelligence</title><link rel="stylesheet" href="/trade-intelligence.css"></head><body><main>
<h1>Trade intelligence</h1><p id="health" role="status">Checking the trading engine…</p>
<div class="bar"><select id="mode" aria-label="Account"><option value="demo">Demo</option><option value="live">Live</option></select><select id="verdict" aria-label="Outcome"><option value="">All decisions</option><option value="traded">Traded</option><option value="no_opportunity">No opportunity</option><option value="blocked">Blocked</option><option value="engine_fault">Engine fault</option></select><input id="symbol" placeholder="Pair, e.g. BTCUSDT" aria-label="Pair"><button id="export">Export JSON</button></div>
<p id="tally"></p><div id="list"></div><button id="more" hidden>Load older</button></main><script src="/trade-intelligence.js"></script></body></html>`;
export const INTELLIGENCE_CSS = `:root{color-scheme:dark}body{margin:0;background:#0d1117;color:#e6edf3;font:14px/1.5 system-ui,sans-serif}main{max-width:760px;margin:auto;padding:14px}h1{font-size:20px}h2{font-size:14px;margin:14px 0 4px}
.bar{display:flex;flex-wrap:wrap;gap:6px}.bar>*{flex:1 1 130px}select,input,button{min-height:44px;background:#161b22;color:inherit;border:1px solid #30363d;border-radius:6px;font-size:16px;padding:0 10px}
details{border-bottom:1px solid #30363d}summary{cursor:pointer;padding:12px 0;overflow-wrap:anywhere}summary b{margin-right:8px}ul{list-style:none;padding:0;margin:0}li{display:grid;grid-template-columns:104px 1fr;gap:8px;padding:4px 0;overflow-wrap:anywhere}
.pass{color:#3fb950}.fail{color:#f85149}.info{color:#58a6ff}.missing,.skipped{color:#8b949e}.traded{color:#3fb950}.blocked{color:#d29922}.engine_fault{color:#f85149}`;
export const INTELLIGENCE_JS = `(function(){"use strict";
var $=function(i){return document.getElementById(i)},all=[],cursor=null,run=0;
var NAMES={pass:"Passed",fail:"Failed",info:"Reading",missing:"Not recorded",skipped:"Not evaluated",traded:"Traded",no_opportunity:"No opportunity",blocked:"Blocked",engine_fault:"Engine fault"};
function el(t,text,cls){var e=document.createElement(t);if(text!=null)e.textContent=text;if(cls)e.className=cls;return e}
function list(rows){var u=el("ul");rows.forEach(function(r){var li=el("li");li.append(el("span",r[0],r[2]),el("span",r[1]));u.append(li)});return u}
function card(r){var d=el("details"),s=el("summary");s.append(el("b",r.symbol),el("span",NAMES[r.verdict],r.verdict),el("div",new Date(r.at).toLocaleString()+", "+r.timeframe+" "+r.style.replace("_"," ")+". "+r.summary));d.append(s);
r.sections.forEach(function(x){d.append(el("h2",x.title),list(x.checks.map(function(c){return [NAMES[c.state],c.label+": "+c.detail,c.state]})))});
var rec=r.record;d.append(el("h2","Decision record"),list(rec.agents.map(function(a){return [a.stance.replace("_"," "),a.agent+": "+a.summary,""]}).concat(rec.alternatives.map(function(t){return ["Rejected",t,"skipped"]}),[["Result",[rec.execution.status,rec.execution.reason,rec.execution.error,rec.execution.brokerOrderId].filter(Boolean).join(", "),""]])));return d}
function paint(){var q=$("symbol").value.trim().toUpperCase(),rows=all.filter(function(r){return !q||r.symbol.indexOf(q)>=0}),n={};rows.forEach(function(r){r.rejections.forEach(function(w){n[w]=(n[w]||0)+1})});
$("tally").textContent=Object.keys(n).sort(function(a,b){return n[b]-n[a]}).slice(0,4).map(function(k){return k+": "+n[k]}).join(", ");
$("list").replaceChildren.apply($("list"),rows.length?rows.map(card):[el("p","No reports match. Reports appear after the agents complete a cycle.")]);$("more").hidden=!cursor}
async function load(more){var mine=++run;if(!more){all=[];cursor=null}try{if($("mode").value==="demo")await fetch("/api/auth/session",{method:"POST",headers:{"content-type":"application/json"},body:'{"environment":"paper"}'});
var r=await fetch("/api/trade-desk/intelligence?mode="+$("mode").value+"&verdict="+$("verdict").value+(more?"&cursor="+encodeURIComponent(cursor):""),{cache:"no-store"}),j=await r.json();if(mine!==run)return;if(!r.ok)throw new Error(j.message||j.error);
all=all.concat(j.reports);cursor=j.cursor;var h=j.health;$("health").textContent="Engine "+h.state.replace("_"," ")+(h.lastRun?". Last run "+new Date(h.lastRun).toLocaleString():"")+(h.note?". "+h.note.replace(/_/g," "):"");paint()}catch(e){if(mine===run)$("health").textContent="Reports could not be loaded: "+e.message}}
$("mode").onchange=$("verdict").onchange=function(){load()};$("symbol").oninput=paint;$("more").onclick=function(){load(true)};
$("export").onclick=function(){var a=el("a");a.href=URL.createObjectURL(new Blob([JSON.stringify(all,null,2)],{type:"application/json"}));a.download="trade-intelligence.json";a.click()};
var v=new URLSearchParams(location.search).get("symbol");if(v)$("symbol").value=v;load()})();`;
