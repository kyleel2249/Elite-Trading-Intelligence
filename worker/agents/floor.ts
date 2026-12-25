/**
 * Live agent floor: an animated view of the council trading. Every label, colour and order flash comes from
 * /api/agents, /api/agents/autopilot or a council run on the page (the `eti:council` event). Nothing is invented:
 * with no data the floor idles. Served as /agent-floor.js and /agent-floor.css and mounted in #agent-floor
 * (created on pages that lack it). All API text is written with textContent / canvas, never innerHTML.
 */
export const AGENT_FLOOR_CSS = `
#agent-floor{--af-fg:#e6edf3;--af-mut:#8b949e;--af-bg:#0c1622;--af-bd:#2a3b50;margin:12px 0;border:1px solid var(--af-bd);border-radius:10px;background:var(--af-bg);color:var(--af-fg);font:13px/1.45 system-ui,sans-serif;overflow:hidden}
#agent-floor .af-head{display:flex;flex-wrap:wrap;gap:8px;justify-content:space-between;align-items:center;padding:10px 12px}
#agent-floor .af-status{font-weight:600}
#agent-floor button{min-height:36px;padding:6px 12px;border:1px solid var(--af-bd);border-radius:7px;background:transparent;color:inherit;font:inherit;cursor:pointer}
#agent-floor button:focus-visible{outline:2px solid #58a6ff;outline-offset:2px}
#agent-floor canvas{display:block;width:100%;height:clamp(300px,52vw,460px)}
#agent-floor .af-cycle{height:3px;background:var(--af-bd)}
#agent-floor .af-cycle i{display:block;height:100%;width:100%;background:#58a6ff;transform-origin:left;transform:scaleX(0)}
#agent-floor ul{list-style:none;margin:0;padding:6px 12px 10px;max-height:180px;overflow-y:auto}
#agent-floor li{display:flex;gap:8px;padding:5px 0;border-top:1px solid var(--af-bd)}
#agent-floor li b{min-width:76px}
#agent-floor li.af-new{animation:af-in .45s ease-out}
#agent-floor .af-order b{color:#3fb950}
@keyframes af-in{from{opacity:0;transform:translateX(-14px)}to{opacity:1;transform:none}}
@media (prefers-reduced-motion:reduce){#agent-floor li.af-new{animation:none}}
`;

export const AGENT_FLOOR_JS = `(function(){
if(window.__agentFloor)return;window.__agentFloor=true;
var root=document.getElementById('agent-floor');
if(!root){root=document.createElement('div');root.id='agent-floor';var host=document.querySelector('main')||document.body;var h=host.querySelector('header');if(h&&h.parentNode===host)host.insertBefore(root,h.nextSibling);else host.insertBefore(root,host.firstChild)}
function el(t,c,x){var e=document.createElement(t);if(c)e.className=c;if(x!==undefined)e.textContent=x;return e}
var head=el('div','af-head'),status=el('span','af-status','Connecting to the agents…'),pause=el('button',null,'Pause motion');
status.setAttribute('role','status');pause.type='button';pause.setAttribute('aria-pressed','false');head.appendChild(status);head.appendChild(pause);
var canvas=el('canvas');canvas.setAttribute('role','img');canvas.setAttribute('aria-label','Specialist agents sending their views to the Commander, then through the Risk Manager to the market');
var bar=el('div','af-cycle'),fill=el('i');bar.appendChild(fill);bar.setAttribute('aria-hidden','true');
var feed=el('ul');feed.setAttribute('aria-label','Latest agent results');
root.appendChild(head);root.appendChild(canvas);root.appendChild(bar);root.appendChild(feed);
var ctx=canvas.getContext('2d');if(!ctx)return;
var COLOR={bullish:'#3fb950',bearish:'#f85149',neutral:'#58a6ff',idle:'#54657a'};
var agents=[],pulses=[],bursts=[],W=0,H=0,seen='',active=false,paused=false,visible=true,raf=0,last=0,spawn=0;
var reduced=window.matchMedia&&window.matchMedia('(prefers-reduced-motion: reduce)');
function still(){return paused||(reduced&&reduced.matches)}
function title(id){return String(id).replace(/_/g,' ').replace(/^./,function(c){return c.toUpperCase()})}
function resize(){var r=canvas.getBoundingClientRect(),d=Math.min(window.devicePixelRatio||1,2);W=r.width;H=r.height;canvas.width=Math.round(W*d);canvas.height=Math.round(H*d);ctx.setTransform(d,0,0,d,0,0);layout();draw(0)}
function hubs(){return{c:{x:W/2,y:H*.42},r:{x:W/2,y:H*.66},m:{x:W/2,y:H-26}}}
function layout(){var voters=agents.filter(function(a){return a.id!=='commander'&&a.id!=='risk'&&a.id!=='risk_manager'&&a.id!=='execution'}),n=voters.length;if(!n)return;
var left=Math.ceil(n/2),pad=W<520?52:96;voters.forEach(function(a,i){var side=i<left?0:1,k=side?i-left:i,count=side?n-left:left,t=count>1?k/(count-1):.5,bow=Math.sin(t*Math.PI)*(W<520?14:44);a.x=side?W-pad+bow:pad-bow;a.y=26+t*(H-86);a.voter=true})}
function node(p,label,color,radius,glow){ctx.beginPath();ctx.arc(p.x,p.y,radius,0,7);ctx.fillStyle='#0c1622';ctx.fill();ctx.lineWidth=2+glow*3;ctx.strokeStyle=color;ctx.stroke();if(glow>0){ctx.beginPath();ctx.arc(p.x,p.y,radius+6*glow,0,7);ctx.globalAlpha=glow*.5;ctx.stroke();ctx.globalAlpha=1}
ctx.fillStyle='#e6edf3';ctx.textAlign='center';ctx.font=(W<520?'10px':'12px')+' system-ui,sans-serif';ctx.fillText(label,p.x,p.y+radius+13)}
function line(a,b){ctx.beginPath();ctx.moveTo(a.x,a.y);ctx.lineTo(b.x,b.y);ctx.lineWidth=1;ctx.strokeStyle='#1f3147';ctx.stroke()}
function draw(dt){if(!W)return;ctx.clearRect(0,0,W,H);var h=hubs();
agents.forEach(function(a){if(a.voter)line(a,h.c)});line(h.c,h.r);line(h.r,h.m);
for(var i=pulses.length-1;i>=0;i--){var p=pulses[i];p.t+=dt*p.speed;if(p.t>=1){pulses.splice(i,1);if(p.then)p.then();continue}
var x=p.from.x+(p.to.x-p.from.x)*p.t,y=p.from.y+(p.to.y-p.from.y)*p.t;ctx.beginPath();ctx.arc(x,y,p.size,0,7);ctx.fillStyle=p.color;ctx.fill()}
for(var j=bursts.length-1;j>=0;j--){var b=bursts[j];b.t+=dt;if(b.t>1.4){bursts.splice(j,1);continue}ctx.beginPath();ctx.arc(b.x,b.y,12+b.t*46,0,7);ctx.strokeStyle=b.color;ctx.lineWidth=2;ctx.globalAlpha=Math.max(0,1-b.t/1.4);ctx.stroke();ctx.fillStyle=b.color;ctx.textAlign='center';ctx.font='bold 13px system-ui,sans-serif';ctx.fillText(b.text,b.x,b.y-22-b.t*26);ctx.globalAlpha=1}
var now=performance.now();agents.forEach(function(a){if(!a.voter)return;a.glow=Math.max(0,(a.glow||0)-dt*1.6);var bob=still()?0:Math.sin(now/700+a.phase)*2.5;node({x:a.x,y:a.y+bob},title(a.id),COLOR[a.stance]||COLOR.idle,7+(a.confidence||0)*5,a.glow)});
var beat=still()||!active?0:(Math.sin(now/420)+1)/6;node(h.c,'Commander','#58a6ff',18,beat);node(h.r,'Risk Manager','#d29922',13,0);node(h.m,'Market','#8b949e',9,0)}
function send(from,to,color,speed,size,then){if(still()||pulses.length>160){if(then)then();return}pulses.push({from:from,to:to,color:color,t:0,speed:speed,size:size,then:then})}
function think(){var h=hubs(),v=agents.filter(function(a){return a.voter});if(!v.length||!active)return;var a=v[Math.floor(Math.random()*v.length)];a.glow=Math.max(a.glow||0,.6);send(a,h.c,COLOR[a.stance]||COLOR.idle,.9,2.6)}
function fire(action,symbol,label){var h=hubs(),color=action==='SELL'?COLOR.bearish:COLOR.bullish;function hit(){bursts.push({x:h.m.x,y:h.m.y,t:0,color:color,text:label+' '+symbol});if(still())draw(0)}
if(still()){hit();return}send(h.c,h.r,color,1.4,6,function(){send(h.r,h.m,color,1.2,6,hit)})}
function loop(t){raf=0;var dt=Math.min(.05,(t-last)/1000||0);last=t;spawn+=dt;if(spawn>.16){spawn=0;think()}
var minute=(Date.now()%60000)/60000;fill.style.transform='scaleX('+(active?minute:0)+')';draw(dt);if(!still()&&visible&&!document.hidden)raf=requestAnimationFrame(loop)}
function run(){if(!raf&&!still()&&visible&&!document.hidden){last=performance.now();raf=requestAnimationFrame(loop)}else if(still())draw(0)}
function apply(reports){(reports||[]).forEach(function(r){agents.forEach(function(a){if(a.id===r.agent){a.stance=r.stance;a.confidence=Number(r.confidence)||0;a.glow=1;if(a.voter)send(a,hubs().c,COLOR[r.stance]||COLOR.idle,.8,3.5)}})});if(still())draw(0)}
var PLACED={paper_order_submitted:'Paper order',live_order_accepted:'Live order',live_order_filled:'Live fill'};
function row(name,text,order){var li=el('li',(order?'af-order ':'')+'af-new');li.appendChild(el('b',null,name));li.appendChild(el('span',null,text));return li}
function cycle(s){var latest=s.latest||null,live=s.mode==='bitget_live';active=s.enabled===true&&s.ready===true&&s.killSwitch!==true&&(!live||s.liveOrdersAllowed===true);
status.textContent=s.killSwitch?'Kill switch is on. Agents are stopped.':!s.enabled?'Agents are off.':!active?'Agents are blocked: '+((s.blockedReasons||[]).concat(s.liveBlockers||[]).join(', ')||'live gates are not ready').replace(/_/g,' '):'Agents are '+(live?'trading live':'trading in paper')+' on '+(s.symbols||[]).join(', ');
if(!latest||latest.at===seen){run();return}var first=!seen;seen=latest.at;while(feed.firstChild)feed.removeChild(feed.firstChild);
if(latest.skipped)feed.appendChild(row('Cycle',String(latest.skipped).replace(/_/g,' ')));
(latest.outcomes||[]).forEach(function(o,i){var placed=PLACED[o.status],why=o.reason||o.error||o.status;feed.appendChild(row(o.symbol||'',placed?placed+': '+(o.action||''):String(why).replace(/_/g,' '),!!placed));
var d=o.councilDiagnostics;if(d&&d.reports)setTimeout(function(){apply(d.reports)},i*700);if(placed&&!(first&&Date.now()-Date.parse(latest.at)>120000))setTimeout(function(){fire(o.action,o.symbol,placed)},i*700+300)});
feed.appendChild(row('Updated',new Date(latest.at).toLocaleTimeString()));run()}
function json(u){return fetch(u,{credentials:'same-origin',cache:'no-store'}).then(function(r){if(!r.ok)throw new Error('HTTP '+r.status);return r.json()})}
function poll(){if(document.hidden)return;json('/api/agents/autopilot').then(cycle).catch(function(e){active=false;status.textContent='Agent status unavailable ('+e.message+'). Retrying.';draw(0)})}
json('/api/agents').then(function(r){agents=(r.agents||[]).map(function(a,i){return{id:typeof a==='string'?a:(a.id||a.name),stance:'idle',confidence:0,phase:i}});resize();run();poll()}).catch(function(e){status.textContent='Agent list unavailable ('+e.message+').'});
document.addEventListener('eti:council',function(e){var d=e.detail||{};apply(d.reports);var x=d.decision;if(x&&x.action&&x.action!=='NO_TRADE')bursts.push({x:hubs().c.x,y:hubs().c.y,t:0,color:x.action==='SELL'?COLOR.bearish:COLOR.bullish,text:x.action+' proposed'});run()});
pause.onclick=function(){paused=!paused;pause.textContent=paused?'Resume motion':'Pause motion';pause.setAttribute('aria-pressed',String(paused));pulses=[];run()};
if(window.ResizeObserver)new ResizeObserver(resize).observe(canvas);else window.addEventListener('resize',resize);
if(window.IntersectionObserver)new IntersectionObserver(function(x){visible=x[0].isIntersecting;run()}).observe(canvas);
document.addEventListener('visibilitychange',function(){if(!document.hidden){poll();run()}});
if(reduced&&reduced.addEventListener)reduced.addEventListener('change',run);
setInterval(poll,15000);
})();`;
