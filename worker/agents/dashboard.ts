/** ETI Agent Intelligence Center. Agent descriptions are rendered from guide.ts; every live value comes from the API and is inserted with textContent, never innerHTML. */
import { agentCardsHtml, workflowHtml } from "./guide.ts";

export const DASHBOARD_HTML = `<!doctype html>
<html lang='en'><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'>
<title>ETI Agent Intelligence Center</title>
<style>
:root{--bg:#0e1116;--card:#161b22;--fg:#e6edf3;--mut:#8b949e;--bd:#30363d;--ok:#3fb950;--bad:#f85149;--warn:#d29922;--acc:#58a6ff}
@media(prefers-color-scheme:light){:root{--bg:#f6f8fa;--card:#fff;--fg:#1f2328;--mut:#656d76;--bd:#d0d7de;--ok:#1a7f37;--bad:#cf222e;--warn:#9a6700;--acc:#0969da}}
*{box-sizing:border-box}body{margin:0 auto;background:var(--bg);color:var(--fg);font:14px/1.45 system-ui,sans-serif;padding:12px 24px;max-width:1920px;width:100%}
h1{font-size:20px;margin:4px 0}h2{font-size:15px;margin:18px 0 8px}.mut{color:var(--mut)}.row{display:flex;flex-wrap:wrap;gap:8px;align-items:end}
input,select,button{background:var(--card);color:var(--fg);border:1px solid var(--bd);border-radius:6px;padding:8px;font:inherit;min-height:40px}button{cursor:pointer}button:hover{border-color:var(--acc)}
label{display:flex;flex-direction:column;font-size:12px;color:var(--mut);gap:2px}.grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(280px,1fr));gap:10px}
.card{background:var(--card);border:1px solid var(--bd);border-radius:8px;padding:10px;overflow:hidden}.badge{display:inline-block;padding:1px 8px;border-radius:10px;border:1px solid var(--bd);font-size:12px;margin-right:4px}
.bullish,.ok{color:var(--ok);border-color:var(--ok)}.bearish,.error{color:var(--bad);border-color:var(--bad)}.insufficient_data,.no_data{color:var(--warn);border-color:var(--warn)}
.bar{height:6px;background:var(--bd);border-radius:3px;margin:6px 0}.bar>i{display:block;height:100%;background:var(--acc);border-radius:3px}
table{width:100%;border-collapse:collapse;font-size:12px}td,th{border-bottom:1px solid var(--bd);padding:4px;text-align:left;vertical-align:top;word-break:break-word}
.eti-nav{display:flex;gap:7px;flex-wrap:wrap;margin:10px 0 16px;padding:10px 0;border-bottom:1px solid var(--bd)}.eti-nav a{color:var(--acc);text-decoration:none;border:1px solid var(--bd);border-radius:7px;padding:7px 10px;font-size:12px}.eti-nav a:hover,.eti-nav a[aria-current=page]{border-color:var(--acc);background:var(--card)}@media(max-width:700px){body{padding:10px 14px}.eti-nav{overflow-x:auto;flex-wrap:nowrap}.eti-nav a{white-space:nowrap}}details{margin-top:6px}summary{cursor:pointer;color:var(--acc)}.big{font-size:22px;font-weight:700}ul{margin:4px 0;padding-left:18px}.wrap{overflow-x:auto}
.grid.two{grid-template-columns:repeat(auto-fit,minmax(min(100%,320px),1fr))}h3{font-size:14px;margin:0 0 6px}article p{margin:6px 0}
.badge.demo{color:var(--acc);border-color:var(--acc)}.badge.live{color:var(--bad);border-color:var(--bad)}.m-demo,.m-live{margin-top:6px}
body[data-mode=demo] .m-live,body[data-mode=live] .m-demo{display:none}.result{border-top:1px solid var(--bd);margin-top:8px;padding-top:8px;overflow-x:auto}
.seg button[aria-pressed=true]{border-color:var(--acc);color:var(--acc);font-weight:700}button:disabled{opacity:.5;cursor:default}button:focus-visible,a:focus-visible,summary:focus-visible,input:focus-visible,select:focus-visible{outline:2px solid var(--acc);outline-offset:2px}
.card{min-width:0}input,select{max-width:100%}
</style></head><body data-mode='both'>
<h1>ETI Agent Intelligence Center</h1>
<nav class='eti-nav' aria-label='ETI workspace'><a href='/'>ETI Dashboard</a><a href='/terminal'>Pro Terminal</a><a href='/gainz'>GainzAlgo</a><a href='/alpha'>Global Alpha</a><a href='/journal'>Trade Journal</a><a href='/sports'>Sports Intelligence</a><a href='/pro'>ETI Pro</a><a href='/jarvis'>JARVIS Command Centre</a><a href='/agents' aria-current='page'>AI Agents</a></nav>
<h2>Agents at work</h2><div id='agent-floor'></div>
<div class='mut'>Twelve deterministic specialist agents coordinate through the Commander. Analysis is read-only until you explicitly submit an approved decision. Paper orders use the internal ledger. Live execution supports Bitget spot/margin/perpetual futures and OANDA account-listed FX/CFDs, each behind its own account, credential and Worker safety gates.</div>
<h2>Show</h2>
<div class='row seg' role='group' aria-label='Operating mode'><button id='modeBoth' data-m='both' aria-pressed='true'>Demo and Live</button><button id='modeDemo' data-m='demo' aria-pressed='false'>Demo only</button><button id='modeLive' data-m='live' aria-pressed='false'>Live only</button></div>
<h2>How the agents operate</h2>${workflowHtml()}
<h2>Status</h2>
<div class='grid two'><section class='card m-demo'><h3><span class='badge demo'>Demo</span> Order venues</h3><div id='demoStatus' class='mut' aria-live='polite'>Loading&hellip;</div></section>
<section class='card m-live'><h3><span class='badge live'>Live</span> Safety gates</h3><div id='liveStatus' class='mut' aria-live='polite'>Loading&hellip;</div></section></div>
<h2>Scheduled portfolio autopilot</h2><div id='autopilot' class='card mut'>Loading autopilot status&hellip;</div>
<h2>Runtime</h2><div id='runtime' class='card mut'>Loading runtime inventory&hellip;</div>
<h2>Run portfolio analysis</h2>
<div class='row'>
<label>Portfolio<select id='symbol'><option>XAUUSDT</option><option>GBPUSDUSDT</option><option>EURUSDUSDT</option></select></label>
<label>Interval<select id='interval'><option>1m</option><option selected>15m</option></select></label>
<label>Benchmark (optional)<input id='bench' placeholder='GBPUSDUSDT' size='12'></label>
<label>Equity USD (needed for sizing)<input id='equity' type='number' min='0' placeholder='10000' size='10'></label>
<label>Refresh every<select id='every'><option value='30'>30 s</option><option value='60' selected>60 s</option><option value='120'>120 s</option></select></label>

<button id='run'>Run analysis</button><button id='start'>Start auto-refresh</button><button id='pause' disabled>Pause</button><button id='resume' disabled>Resume</button><button id='stop' disabled>Stop</button><button id='checkProviders'>Check data providers</button>
<span>State: <b id='state'>idle</b> &middot; <span id='last' class='mut'>not run yet</span></span></div>
<div class='mut'>Analysis is read-only. Only Gold (XAUUSDT), GBP (GBPUSDUSDT) and EUR (EURUSDUSDT) are enabled. Manual execution requires an authenticated session, a risk-approved ticket and the independent Worker portfolio allowlist. Live Bitget orders also require the live flag, verified Worker egress, server-side credentials, audit storage and an inactive kill switch.</div>
<div class='row' style='margin-top:8px'><label>Execution venue<select id='executionBroker'><option value='eti_paper'>Paper · ETI Internal Ledger</option><option value='bitget'>Live · Bitget USDT Futures</option></select></label><label>Bitget product<select id='bitgetMarket'><option value='usdt-futures'>USDT futures</option></select></label><label>Leverage<input id='bitgetLeverage' type='number' min='1' max='150' step='1' value='1'></label><label>Futures margin<select id='bitgetMarginMode'><option value='isolated'>Isolated</option><option value='crossed'>Cross</option></select></label><button id='executeDecision' disabled>Execute approved decision</button><span id='executionResult' class='mut' aria-live='polite'>Run analysis first; execution requires an approved decision.</span></div>
<div id='err' class='card' role='alert' style='display:none;border-color:var(--bad)'></div>
<h2>Commander decision</h2><div id='decision' class='card mut' aria-live='polite'>No analysis has been run in this session.</div>
<h2>Agents and responsibilities</h2><div id='agents' class='grid'>${agentCardsHtml()}</div>
<h2>Risk Manager checks</h2><div id='risk' class='card wrap mut'>Risk Manager has not evaluated a proposal yet.</div>
<h2>Data providers</h2><div id='prov' class='card wrap mut'>Run an analysis or check the providers.</div>
<h2>Agent-to-agent messages</h2><div id='msgs' class='card wrap mut'>None yet.</div>
<h2>Auditor</h2><div id='audit' class='card wrap mut'>Loading&hellip;</div><div class='row'><button id='runAudit'>Run audit now</button></div>
<h2>Durable D1 decision history</h2><div class='row'><button id='loadHistory'>Load D1 history</button><button id='moreHistory' disabled>Load more</button></div><div id='decisionHistory' class='card wrap mut'>Load the latest stored council decisions.</div>
<script>
(function(){
var $=function(i){return document.getElementById(i)};
function el(t,c,x){var e=document.createElement(t);if(c)e.className=c;if(x!==undefined&&x!==null)e.textContent=String(x);return e}
function clear(n){while(n.firstChild)n.removeChild(n.firstChild)}
function fmt(v){if(typeof v==='number')return Number.isInteger(v)?String(v):String(Number(v.toPrecision(5)));return v===null||v===undefined?'-':String(v)}
function api(u,o){return fetch(u,o).then(function(r){return r.json().catch(function(){return null}).then(function(j){if(!j){j={error:'invalid_response'}}j._status=r.status;if(!r.ok&&!j.error)j.error='http_'+r.status;return j})})}
var timer=null,busy=false,paused=false,historyRows=[],historyCursor=null,historyBusy=false,lastAnalysisInput=null,lastAnalysisResult=null;
function setState(s){$('state').textContent=s}
function badge(t,c){return el('span','badge '+(c||t),t)}
function table(head,rows){var t=el('table'),h=el('tr');head.forEach(function(x){h.appendChild(el('th',null,x))});t.appendChild(h);rows.forEach(function(r){var tr=el('tr');r.forEach(function(c){tr.appendChild(el('td',null,c))});t.appendChild(tr)});return t}
function renderAgents(reports){var by={};(reports||[]).forEach(function(r){by[r.agent]=r});
Array.prototype.forEach.call(document.querySelectorAll('.result'),function(n){var r=by[n.getAttribute('data-agent')];if(!r)return;var open=!!n.querySelector('details[open]');clear(n);
var b=el('div');b.appendChild(badge(r.status));b.appendChild(badge(r.stance));b.appendChild(el('span','mut','confidence '+fmt(r.confidence)));n.appendChild(b);
var bar=el('div','bar'),i=el('i');i.style.width=Math.round(r.confidence*100)+'%';bar.appendChild(i);n.appendChild(bar);n.appendChild(el('div',null,r.summary));
if(r.missingInputs&&r.missingInputs.length)n.appendChild(el('div','mut','Missing: '+r.missingInputs.join('; ')));
if(r.warnings&&r.warnings.length){var u=el('ul');r.warnings.forEach(function(w){u.appendChild(el('li','mut',w))});n.appendChild(u)}
if(r.evidence&&r.evidence.length){var d=el('details');d.open=open;d.appendChild(el('summary',null,'Evidence ('+r.evidence.length+')'));d.appendChild(table(['Item','Value','Note'],r.evidence.map(function(e){return [e.label,fmt(e.value),e.note||'']})));n.appendChild(d)}
n.appendChild(el('div','mut','as of '+r.generatedAt))})}
function renderDecision(res){var d=res.decision,n=$('decision');clear(n);n.className='card';
var h=el('div');h.appendChild(el('span','big',d.action));h.appendChild(el('span','mut',' confidence '+fmt(d.confidence)+' (heuristic, not a probability)'));n.appendChild(h);
if(d.vetoedBy){var v=el('div','error badge','VETOED BY '+d.vetoedBy.toUpperCase());n.appendChild(v)}
n.appendChild(el('div','mut','Agreement '+fmt(d.consensus.agreement)+' | coverage '+fmt(d.consensus.coverage)+' | participating: '+d.consensus.participating.join(', ')));
var u=el('ul');d.rationale.forEach(function(x){u.appendChild(el('li',null,x))});n.appendChild(u);
if(d.disagreements.length){n.appendChild(el('b',null,'Disagreements'));d.disagreements.forEach(function(x){var b=el('div','card');b.appendChild(el('div',null,x.topic+': '+x.explanation));b.appendChild(el('div','mut','Resolution: '+x.resolution));b.appendChild(table(['Agent','Stance','Conf','Reason'],x.positions.map(function(p){return [p.agent,p.stance,fmt(p.confidence),p.reason]})));n.appendChild(b)})}
if(d.proposal){var p=d.proposal;n.appendChild(el('div','mut','Proposal: '+p.side+' @ '+fmt(p.entry)+' stop '+fmt(p.stop)+' targets '+p.targets.map(fmt).join(' / ')))}
if(d.risk&&d.risk.sizing){n.appendChild(el('div','mut','Risk-approved size: '+fmt(d.risk.sizing.quantity)+' units, notional $'+fmt(d.risk.sizing.notionalUsd)+', risk $'+fmt(d.risk.sizing.riskUsd)))}}
function renderRisk(res){var n=$('risk');clear(n);if(!res.risk){n.textContent='No proposal reached the Risk Manager (no directional consensus).';return}n.className='card wrap';n.appendChild(el('div',null,'Decision: '+res.risk.decision.toUpperCase()));n.appendChild(table(['Check','Passed','Detail'],res.risk.checks.map(function(c){return [c.id,c.passed?'yes':'NO ('+c.severity+')',c.detail]})))}
function providerRows(list){return (list||[]).map(function(p){return [p.provider,p.ok?'ok':'FAILED',fmt(p.latencyMs)+' ms',p.items===undefined?'':p.items,p.detail||'']})}
function renderProviders(res){var n=$('prov');clear(n);n.className='card wrap';var rows=providerRows(res.providers),q=res.dataQuality||{},x=q.priceCrossCheck||{},f=q.orderFlow;
var cross=x.status==='verified'?'price verified by '+x.provider:'price not cross-checked ('+(x.reason||'unavailable')+')';
rows.unshift(['market:'+q.provider,'ok','',q.candles+' candles','book: '+q.orderBook+'; '+cross+'; trade flow: '+(f&&f.status==='available'?f.trades+' trades':'unavailable')]);
Object.keys(q.failures||{}).forEach(function(k){rows.push(['market:'+k,'FAILED','','',q.failures[k]])});n.appendChild(table(['Provider','Status','Latency','Items','Detail'],rows))}
function checkProviders(){var b=$('checkProviders'),n=$('prov');b.disabled=true;n.textContent='Checking providers…';api('/api/agents/providers?symbol='+encodeURIComponent($('symbol').value.trim().toUpperCase())).then(function(r){if(r.error){n.textContent='Provider check failed: '+r.error;return}clear(n);n.className='card wrap';n.appendChild(table(['Provider','Status','Latency','Items','Detail'],providerRows(r.providers)))}).catch(function(e){n.textContent='Provider check failed: '+e}).then(function(){b.disabled=false})}
function renderMsgs(res){var n=$('msgs');clear(n);n.className='card wrap';n.appendChild(table(['#','From','To','Type','Payload (truncated)'],res.messages.map(function(m){return [m.seq,m.from,m.to,m.type,JSON.stringify(m.payload).slice(0,160)]})))}
function showErr(t){var e=$('err');e.style.display='block';e.textContent=t}
function renderHistory(){
 var n=$('decisionHistory');clear(n);n.className='card wrap';
 if(!historyRows.length){n.textContent='No durable decisions have been loaded yet.';return}
 n.appendChild(table(['Generated','Symbol','Interval','Decision','Confidence','Agents','Messages','Executed'],historyRows.map(function(r){return [r.generatedAt||'',r.symbol||'',r.interval||'',r.decision&&r.decision.action||'',fmt(r.decision&&r.decision.confidence),Array.isArray(r.reports)?r.reports.length:0,Array.isArray(r.messages)?r.messages.length:0,r.audit&&r.audit.executed?'yes':'no']})));
 n.appendChild(el('div','mut','Showing '+historyRows.length+' stored snapshots. Full evidence, dissent, risk checks and agent messages are retained in each snapshot.'));
}
function loadHistory(append){
  if(historyBusy)return;historyBusy=true;$('loadHistory').disabled=true;$('moreHistory').disabled=true;
 var q=new URLSearchParams({limit:'25'});if(append&&historyCursor){q.set('before',String(historyCursor.before));q.set('beforeId',historyCursor.id)}
 api('/api/agents/decisions?'+q.toString()).then(function(res){
  if(res.error){$('decisionHistory').textContent='D1 history unavailable: '+res.error+' (HTTP '+res._status+').';return}
  if(!append)historyRows=[];(res.records||[]).forEach(function(x){historyRows.push(x)});historyCursor=res.nextBefore!==null&&res.nextBeforeId?{before:res.nextBefore,id:res.nextBeforeId}:null;renderHistory();$('moreHistory').disabled=!historyCursor;
 }).catch(function(e){$('decisionHistory').textContent='Could not load D1 history: '+e}).then(function(){historyBusy=false;$('loadHistory').disabled=false});
}
function loadAutopilot(){api('/api/agents/autopilot').then(function(r){var n=$('autopilot');clear(n);n.className='card wrap';if(r.error){n.textContent='Autopilot status unavailable: '+r.error;return}var mode=r.mode||'unknown';n.appendChild(el('div','big',r.ready?'READY':r.enabled?'ENABLED · BLOCKED':'DISABLED'));n.appendChild(el('div','mut','Mode: '+mode+' | Scheduler: '+(r.scheduler&&r.scheduler.cron||'not configured')+' | Execution: '+(mode==='bitget_live'?'gated Bitget live futures':'internal paper')+' | Kill switch: '+(r.killSwitch?'ACTIVE':'inactive')));n.appendChild(el('div','mut','Council-first: '+(r.councilRunsBeforeStrategyGates?'yes':'no')+' | NO_TRADE audit: '+(r.recordsNoTradeDecisions?'enabled':'disabled')+' | D1 audit: '+(r.durableAuditConfigured?'connected':'unavailable')));n.appendChild(el('div','mut','Symbols: '+(r.symbols||[]).join(', ')+' | Profiles: scalping '+(r.intervals&&r.intervals.scalping||'1m')+' / day '+(r.intervals&&r.intervals.day_trading||'15m')+' | Minimum confidence: '+fmt(r.minConfidence)+' | Minimum agreement: '+fmt(r.minAgreement)+' | Max positions: '+r.maxPositions+' | Strategies: '+(r.strategies||[]).join(', ')+' ('+r.minStrategyAgreement+' aligned; score '+r.minOmniConfidence+'+)'));if(!r.ready){var reasons=r.blockedReasons||[];n.appendChild(el('div','error','Automatic trading cycle blocked: '+(reasons.length?reasons.join(', '):'configuration not ready')))}n.appendChild(el('div',r.lastDispatchFresh?'mut':'insufficient_data','Scheduler heartbeat: '+(r.lastDispatchAgeMs===null?'none recorded yet':Math.round(r.lastDispatchAgeMs/60000)+' min ago'+(r.lastDispatchFresh?'':' (stale: check the Cron Trigger)'))));var x=r.latest;if(x){n.appendChild(el('div',null,'Last cycle: '+x.at+' | Evaluated: '+x.evaluated+' | Orders submitted: '+x.submitted));n.appendChild(table(['Portfolio','Agent','Strategy','Symbol','Status','Reason / action'],(x.outcomes||[]).map(function(o){return [o.portfolio||'',o.agentId||'',o.strategy||'',o.symbol,o.status,o.reason||o.action||o.error||'']})));(x.outcomes||[]).forEach(function(o){Array.prototype.forEach.call(document.querySelectorAll('.result'),function(card){if(card.getAttribute('data-agent')===o.agentId){clear(card);card.appendChild(el('span','badge '+(o.status==='live_order_filled'||o.status==='live_order_accepted'||o.status==='paper_order_submitted'?'ok':o.status==='blocked'?'error':'insufficient_data'),o.status));card.appendChild(el('span','mut',' '+o.symbol+' · '+o.assignedSide+' · '+o.strategy+(o.reason?' · '+o.reason:'')))}})})}else n.appendChild(el('div','mut','No scheduled cycle has been recorded yet.'))}).catch(function(e){$('autopilot').textContent='Autopilot status unavailable: '+e})}
function loadRuntime(){api('/api/agents/runtime').then(function(r){var n=$('runtime');clear(n);n.className='card wrap';if(r.error){n.textContent='Runtime inventory unavailable: '+r.error;return}
var o=r.orchestration||{},p=r.persistence||{},m=r.marketData||{},f=r.safety||{};n.appendChild(el('div','big',fmt(o.agentCount)+' registered portfolio trading agents'));
n.appendChild(el('div','mut','Decision engine: deterministic rules | Market data: '+((m.workerProviderOrder||[]).join(', then ')||'unknown')));
n.appendChild(el('div','mut','D1 audit: '+(p.durableD1?'connected':'unavailable')+' | Execution log: '+(p.executionKv?'connected':'unavailable')));
n.appendChild(el('div','mut','Risk Manager veto: '+(f.riskManagerVetoIsBinding?'binding':'unknown')+' | Kill switch: '+(f.killSwitchActive?'ACTIVE':'inactive')))}).catch(function(e){$('runtime').textContent='Runtime inventory unavailable: '+e})}
function checks(id,rows,note){var n=$(id);clear(n);n.appendChild(table(['Item','State'],rows.map(function(r){return [r[0],r[1]]})));Array.prototype.forEach.call(n.querySelectorAll('tr'),function(tr,i){if(i)tr.lastChild.className=rows[i-1][2]?'ok':'insufficient_data'});if(note)n.appendChild(el('div','mut',note))}
function loadExecutionStatus(){api('/api/execution/status').then(function(s){if(s.error){$('demoStatus').textContent=$('liveStatus').textContent='Execution status unavailable: '+s.error;return}
function row(label,ok,yes,no){return [label,ok?yes:no,ok]}
var off=!s.kill_switch;
checks('demoStatus',[row('ETI Internal Paper',s.internal_paper_available,'available','unavailable'),row('Alpaca Paper',s.alpaca_paper_configured,'configured','not configured'),row('Binance Spot Testnet',s.binance_testnet_configured,'configured','not configured'),row('Audit log',s.audit_log_configured,'connected','missing'),row('Kill switch',off,'off','ACTIVE')]);
var anyLiveReady=s.live_trading_available||s.oanda_live_available;checks('liveStatus',[row('Bitget live trading',s.bitget_live_enabled,'enabled','disabled'),row('Bitget Worker egress',s.bitget_egress_verified,'verified','not verified'),row('Bitget credentials',s.bitget_configured,'configured','missing'),row('OANDA live trading',s.oanda_live_enabled,'enabled','disabled'),row('OANDA Worker connectivity gate',s.oanda_egress_verified,'verified','not verified'),row('OANDA account credentials',s.oanda_configured,'configured','missing'),row('Audit log',s.audit_log_configured,'connected','missing'),row('Kill switch',off,'off','ACTIVE'),['Agent council to multi-market live gateway','connected; each broker validates account, instrument and order safeguards',true]],anyLiveReady&&off&&s.audit_log_configured?'At least one live venue is configured; orders still pass broker-specific checks.':'Live orders are currently blocked until a venue and all required gates are ready.')
}).catch(function(e){$('demoStatus').textContent=$('liveStatus').textContent='Execution status unavailable: '+e})}
function renderAudit(s){var a=$('audit');clear(a);
if(!s||!s.resolved){a.textContent='No resolved decisions yet'+(s?' ('+s.decisions+' checked, '+s.open+' open, '+s.unfilled+' unfilled)':'')+', so there is no measured performance to show.';return}
a.appendChild(el('div',null,s.resolved+' resolved decisions; win rate '+(s.winRate*100).toFixed(0)+'% (95% CI '+(s.winRateCi95[0]*100).toFixed(0)+'-'+(s.winRateCi95[1]*100).toFixed(0)+'%); avg R '+fmt(s.avgR)));
a.appendChild(table(['Agent','n','Accuracy','Flag'],Object.keys(s.agentAccuracy).map(function(k){var x=s.agentAccuracy[k];return [k,x.n,fmt(x.accuracy),x.flag]})))}
function runAudit(){$('runAudit').disabled=true;$('audit').textContent='Replaying recorded decisions…';
api('/api/agents/audit').then(function(r){if(r.error){$('audit').textContent='Audit failed: '+r.error+' (HTTP '+r._status+')';return}renderAudit(r.summary)}).catch(function(e){$('audit').textContent='Audit failed: '+e}).then(function(){$('runAudit').disabled=false})}
function run(){if(busy)return;busy=true;setState('running');$('err').style.display='none';
var broker=$('executionBroker').value,product=$('bitgetMarket')?$('bitgetMarket').value:'spot',oandaIntent=$('oandaTradeSide')?$('oandaTradeSide').value:'open';var body={symbol:$('symbol').value.trim().toUpperCase(),interval:$('interval').value},b=$('bench').value.trim(),eq=parseFloat($('equity').value),headers={'content-type':'application/json'};
if(b)body.benchmark=b.toUpperCase();if(isFinite(eq)&&eq>0)body.account={equityUsd:eq};if(broker==='bitget'){body.provider='bybit';body.market=product.endsWith('futures')?'futures':product.startsWith('margin')?'margin':'spot';body.execution={broker:'bitget',marketDataProvider:'bybit',bitgetMarket:product,leverage:$('bitgetLeverage')?Number($('bitgetLeverage').value):1,marginMode:$('bitgetMarginMode')?$('bitgetMarginMode').value:'isolated',tradeSide:'open',reduceOnly:false};}else if(broker==='oanda'){body.provider='oanda';body.market='oanda';body.execution={broker:'oanda',tradeSide:$('oandaTradeSide')?$('oandaTradeSide').value:'open',reduceOnly:$('oandaTradeSide')?$('oandaTradeSide').value==='close':false};}body.record=true;
return api('/api/agents/analyze',{method:'POST',headers:headers,body:JSON.stringify(body)}).then(function(res){
if(res.error){showErr('Backend error: '+res.error+(res.detail?' ('+JSON.stringify(res.detail)+')':''));return}
lastAnalysisInput=body;lastAnalysisResult=res;document.dispatchEvent(new CustomEvent('eti:council',{detail:res}));$('executeDecision').disabled=!(res.decision&&res.decision.action!=='NO_TRADE'&&res.risk&&res.risk.approved&&res.risk.sizing);$('executionResult').textContent=$('executeDecision').disabled?'No risk-approved directional decision is available to execute.':'Approved candidate available; choose a venue and explicitly execute.';renderAgents(res.reports);renderDecision(res);renderRisk(res);renderProviders(res);renderMsgs(res);var saved=res.auditPersistence||'not_requested';$('last').textContent='last run '+res.generatedAt+' | audit: '+saved}).catch(function(e){showErr('Request failed: '+e)}).then(function(){busy=false;setState(timer?'auto-refresh':paused?'paused':'idle')})}
function executeDecision(){if(!lastAnalysisInput||!lastAnalysisResult||!lastAnalysisResult.risk||!lastAnalysisResult.risk.approved||!lastAnalysisResult.decision||lastAnalysisResult.decision.action==='NO_TRADE'){ $('executionResult').textContent='Execution blocked: run a fresh analysis with a risk-approved directional decision.';return;}var broker=$('executionBroker').value,product=$('bitgetMarket')?$('bitgetMarket').value:'spot',oandaIntent=$('oandaTradeSide')?$('oandaTradeSide').value:'open';if(lastAnalysisInput.symbol!==$('symbol').value.trim().toUpperCase()||lastAnalysisInput.interval!==$('interval').value||(lastAnalysisInput.execution?.broker||'eti_paper')!==broker||(broker==='bitget'&&lastAnalysisInput.execution?.bitgetMarket!==product)||(broker==='oanda'&&lastAnalysisInput.execution?.tradeSide!==oandaIntent)){$('executionResult').textContent='Execution blocked: symbol, interval or venue changed after analysis. Run a fresh analysis for the selected market.';return;}var bytes=new Uint8Array(12);crypto.getRandomValues(bytes);var oid='eti'+Array.prototype.map.call(bytes,function(v){return v.toString(16).padStart(2,'0')}).join('');var body=Object.assign({},lastAnalysisInput,{execution:{broker:broker,bitgetMarket:$('bitgetMarket')?$('bitgetMarket').value:'spot',leverage:$('bitgetLeverage')?Number($('bitgetLeverage').value):1,marginMode:$('bitgetMarginMode')?$('bitgetMarginMode').value:'isolated',tradeSide:broker==='oanda'?oandaIntent:'open',reduceOnly:broker==='oanda'&&oandaIntent==='close',clientOrderId:oid,riskConfirmed:true,executionSource:{actorType:'manual_user',actorId:'agent-dashboard',sourceName:'ETI Agent Intelligence Center',strategyId:'commander-consensus',signalId:oid,triggerReason:'User explicitly submitted the latest risk-approved agent decision'}}});$('executeDecision').disabled=true;$('executionResult').textContent='Submitting '+(broker==='bitget'?'Bitget live':broker==='oanda'?'OANDA live':'internal paper')+' order through the guarded Worker gateway…';api('/api/agents/execute',{method:'POST',headers:{'content-type':'application/json',authorization:'Bearer '+token},body:JSON.stringify(body)}).then(function(r){if(r.error||!r.ok){$('executionResult').textContent='Order not confirmed: '+(r.error||r.reason||'execution_rejected')+' (HTTP '+r._status+'). '+JSON.stringify(r.reasons||r.broker||{});return;}var b=r.broker||{};$('executionResult').textContent=(broker==='bitget'?'Bitget live order accepted':broker==='oanda'?'OANDA live order accepted':'Paper order submitted')+'; broker acknowledgement is not a guaranteed fill. '+JSON.stringify(b.order||b.fill||b).slice(0,500);lastAnalysisInput=null;lastAnalysisResult=null;$('executeDecision').disabled=true;}).catch(function(e){$('executionResult').textContent='Execution request failed; verify order history before retrying: '+e;}).then(function(){$('executeDecision').disabled=!(lastAnalysisResult&&lastAnalysisResult.risk&&lastAnalysisResult.risk.approved&&lastAnalysisResult.decision&&lastAnalysisResult.decision.action!=='NO_TRADE');});}
function syncButtons(){$('start').disabled=!!timer;$('pause').disabled=!timer;$('resume').disabled=!paused;$('stop').disabled=!timer&&!paused}
function stopTimer(){if(timer){clearInterval(timer);timer=null}}
function startTimer(){stopTimer();paused=false;timer=setInterval(run,parseInt($('every').value,10)*1000);syncButtons();setState('auto-refresh');run()}
function remember(k,v){try{localStorage.setItem('eti.agents.'+k,v)}catch(e){}}
function recall(k){try{return localStorage.getItem('eti.agents.'+k)}catch(e){return null}}
function setMode(m){if(m!=='demo'&&m!=='live')m='both';document.body.setAttribute('data-mode',m);Array.prototype.forEach.call(document.querySelectorAll('.seg button'),function(b){b.setAttribute('aria-pressed',String(b.getAttribute('data-m')===m))});remember('mode',m)}
Array.prototype.forEach.call(document.querySelectorAll('.seg button'),function(b){b.onclick=function(){setMode(b.getAttribute('data-m'))}});
setMode(recall('mode'));
['symbol','interval','bench','every'].forEach(function(k){var v=recall(k);if(v!==null&&v!=='')$(k).value=v;$(k).addEventListener('change',function(){remember(k,$(k).value)})});
$('every').addEventListener('change',function(){if(timer)startTimer()});
$('run').onclick=run;$('executeDecision').onclick=executeDecision;$('start').onclick=startTimer;$('resume').onclick=startTimer;
$('pause').onclick=function(){stopTimer();paused=true;syncButtons();setState('paused')};
$('stop').onclick=function(){stopTimer();paused=false;syncButtons();setState('stopped')};
$('checkProviders').onclick=checkProviders;$('runAudit').onclick=runAudit;$('loadHistory').onclick=function(){loadHistory(false)};$('moreHistory').onclick=function(){loadHistory(true)};
loadAutopilot();setInterval(loadAutopilot,30000);loadRuntime();setInterval(loadRuntime,60000);loadExecutionStatus();setInterval(loadExecutionStatus,60000);
api('/api/agents').then(function(r){if(r.error){$('audit').textContent='Audit summary unavailable: '+r.error;return}renderAudit(r.auditSummary)}).catch(function(e){$('audit').textContent='Audit summary unavailable: '+e});
})();
</script></body></html>`;
