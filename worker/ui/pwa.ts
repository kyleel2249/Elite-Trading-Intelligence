/** Installable ETI web-app shell for Android, iOS and desktop browsers. */
export const PWA_MANIFEST = JSON.stringify({
  id: "/",
  name: "Sigmael Auto Trade",
  short_name: "Sigmael",
  description: "Live market intelligence, chart analysis and trading risk tools.",
  start_url: "/",
  scope: "/",
  display: "standalone",
  display_override: ["standalone", "minimal-ui"],
  orientation: "any",
  background_color: "#080d16",
  theme_color: "#080d16",
  categories: ["finance", "productivity"],
  icons: [{ src: "/app-icon.svg", sizes: "any", type: "image/svg+xml", purpose: "any maskable" }]
});
export const PWA_ICON = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 512 512" role="img" aria-label="Sigmael Auto Trade">
<defs>
 <linearGradient id="bg" x1="0" y1="0" x2="1" y2="1"><stop stop-color="#071b3b"/><stop offset="1" stop-color="#020711"/></linearGradient>
 <radialGradient id="glow"><stop stop-color="#0879e8" stop-opacity=".55"/><stop offset="1" stop-color="#00142d" stop-opacity="0"/></radialGradient>
 <linearGradient id="silver" x1="0" y1="0" x2="1" y2="1"><stop stop-color="#fff"/><stop offset=".5" stop-color="#aeb9c9"/><stop offset="1" stop-color="#f5f7fb"/></linearGradient>
 <linearGradient id="gold" x1="0" y1="0" x2="1" y2="1"><stop stop-color="#fff18a"/><stop offset=".45" stop-color="#ffc400"/><stop offset="1" stop-color="#a85b00"/></linearGradient>
</defs>
<rect width="512" height="512" rx="112" fill="url(#bg)"/><circle cx="256" cy="230" r="205" fill="url(#glow)"/>
<circle cx="256" cy="230" r="177" fill="none" stroke="#087cff" stroke-width="7" opacity=".9"/>
<path d="M105 229c28-73 83-118 151-118s123 45 151 118M105 229c28 73 83 118 151 118s123-45 151-118" fill="none" stroke="#168bff" stroke-width="2" opacity=".4"/>
<g stroke-linecap="round"><path d="M130 290V215m24 75V177m24 113V195m24 95V155m24 135V211m24 79V166m24 124V185m24 105V148m24 142V190m24 100V164m24 126V205m24 85V175" stroke="#06a6ff" stroke-width="8"/><path d="M130 252h0m48-25h0m48 12h0m48-35h0m48 18h0m48-24h0" stroke="#26e58a" stroke-width="12"/></g>
<path d="M145 120h174l-45 45H185l42 43-40 40-65-67c-19-20-13-61 23-61z" fill="url(#silver)" stroke="#fff" stroke-width="3"/>
<path d="M200 182h120l-46 45 82 82-43 42-111-112c-17-17-17-40-2-57z" fill="url(#gold)" stroke="#ffe17a" stroke-width="3"/>
<path d="M76 350c102-10 205-48 319-154l-7 62 65-105-112 16 43 18C271 293 160 322 76 350z" fill="url(#gold)" stroke="#ffe17a" stroke-width="5" stroke-linejoin="round"/>
<path d="M95 397h322" stroke="#168bff" stroke-width="5" opacity=".7"/>
</svg>`;
export const PWA_HEAD = `<link rel="manifest" href="/manifest.webmanifest">
<meta name="theme-color" content="#080d16">
<meta name="mobile-web-app-capable" content="yes">
<meta name="apple-mobile-web-app-capable" content="yes">
<meta name="apple-mobile-web-app-status-bar-style" content="black-translucent">
<meta name="apple-mobile-web-app-title" content="Sigmael">
<link rel="icon" type="image/svg+xml" href="/app-icon.svg">\n<link rel="apple-touch-icon" href="/app-icon.svg">`;
export const PWA_CSS = `<style id="eti-pwa-css">
.eti-install-app{display:inline-flex;align-items:center;justify-content:center;gap:7px;min-height:36px;padding:7px 12px;border:1px solid rgba(83,170,255,.55);border-radius:8px;background:linear-gradient(135deg,#123e73,#0c263f);color:#f3f8ff;font:700 12px system-ui,sans-serif;white-space:nowrap;cursor:pointer}
.eti-install-app[hidden]{display:none!important}
.eti-pwa-toast{position:fixed;z-index:10000;left:12px;right:12px;bottom:calc(14px + env(safe-area-inset-bottom));max-width:560px;margin:auto;padding:12px 15px;border:1px solid #426386;border-radius:10px;background:#0c1c2d;color:#edf5ff;box-shadow:0 12px 36px rgba(0,0,0,.45);font:13px/1.45 system-ui,sans-serif}
html{scroll-padding-top:12px}
body{padding-bottom:max(12px,env(safe-area-inset-bottom))}
@media(max-width:760px){
 header{display:flex;flex-direction:column;align-items:stretch;gap:9px;padding-top:max(12px,env(safe-area-inset-top))}
 header>div:first-child{min-width:0}
 header>div:nth-child(2){width:100%;max-width:100%;display:flex;flex-wrap:nowrap!important;align-items:center;gap:9px;overflow-x:auto;overscroll-behavior-x:contain;padding-bottom:5px}
 header>div:nth-child(2)>a{flex:0 0 auto;white-space:nowrap}
 main{padding:12px!important}
 .panel{min-width:0;padding:12px}
 .lower,.sigcharts,.execution-grid,.calcgrid{grid-template-columns:minmax(0,1fr)!important}
 .toolbar{display:flex;flex-wrap:wrap;gap:8px}
 .toolbar>*{min-width:0;max-width:100%}
 .chart{height:clamp(230px,55vh,420px)!important}
 #stack{max-width:100%;overflow-x:auto;overscroll-behavior-x:contain}
 .scroll{overflow-x:auto}
 input,select,button{min-height:44px;font-size:16px}
 .eti-indicator-bar,.eti-smc-bar{gap:6px;padding:8px}
 .eti-indicator-bar label,.eti-smc-bar label{min-height:36px}
 .eti-install-app{min-height:42px}
}
@media(max-width:420px){
 header h1{font-size:21px}
 .toolbar>select,.toolbar>input{flex:1 1 100%;width:100%}
 .meta{gap:7px;flex-wrap:wrap}
}
@media(prefers-reduced-motion:reduce){.eti-pwa-toast{scroll-behavior:auto}}
</style>`;
export const PWA_JS = String.raw`<script id="eti-pwa-js">
(function(){
"use strict";
try{
var standalone=!!(window.matchMedia&&window.matchMedia("(display-mode: standalone)").matches)||!!navigator.standalone;
var ios=/iphone|ipad|ipod/i.test(navigator.userAgent||"");
var host=document.querySelector("header>div:nth-child(2)")||document.querySelector("header")||document.body;
var button=document.createElement("button");button.type="button";button.id="eti-install-app";button.className="eti-install-app";button.textContent="Install Sigmael";button.hidden=standalone;button.setAttribute("aria-label","Install Sigmael as an app");
host.appendChild(button);
var deferred=null,toastTimer=0;
function toast(message){
 var old=document.getElementById("eti-pwa-toast");if(old)old.remove();
 var el=document.createElement("div");el.id="eti-pwa-toast";el.className="eti-pwa-toast";el.setAttribute("role","status");el.textContent=message;document.body.appendChild(el);
 clearTimeout(toastTimer);toastTimer=setTimeout(function(){el.remove();},7000);
}
if(ios&&!standalone)button.hidden=false;
window.addEventListener("beforeinstallprompt",function(event){event.preventDefault();deferred=event;button.hidden=false;});
window.addEventListener("appinstalled",function(){deferred=null;button.hidden=true;toast("Sigmael has been installed on this device.");});
button.addEventListener("click",async function(){
 if(deferred){deferred.prompt();var choice=await deferred.userChoice;deferred=null;if(choice&&choice.outcome==="accepted")button.hidden=true;return;}
 if(ios){toast("To install Sigmael on iPhone or iPad: tap Share in Safari, then choose Add to Home Screen.");return;}
 toast("Open your browser menu and choose Install app or Add to Home Screen to install Sigmael.");
});
var ready=Promise.resolve(null);
if("serviceWorker" in navigator&&location.protocol==="https:"){
 ready=navigator.serviceWorker.register("/sw.js",{scope:"/"}).then(function(reg){return reg;}).catch(function(err){if(window.console)console.warn("Sigmael offline shell registration failed",err&&err.message);return null;});
}
window.etiPwa={standalone:standalone,install:function(){button.click();},serviceWorker:ready,showInstallButton:function(){button.hidden=false;}};
}catch(e){if(window.console)console.warn("Sigmael PWA layer unavailable",e&&e.message);}
})();
</script>`;
export const PWA_SERVICE_WORKER = String.raw`"use strict";
const CACHE_NAME="sigmael-shell-v1";
const SHELL_URL="/";
self.addEventListener("install",event=>{
 event.waitUntil((async()=>{const cache=await caches.open(CACHE_NAME);try{await cache.add(new Request(SHELL_URL,{cache:"reload"}));}catch(_){}await self.skipWaiting();})());
});
self.addEventListener("activate",event=>{
 event.waitUntil((async()=>{const keys=await caches.keys();await Promise.all(keys.filter(k=>k.startsWith("eti-shell-")&&k!==CACHE_NAME).map(k=>caches.delete(k)));await self.clients.claim();})());
});
self.addEventListener("fetch",event=>{
 const request=event.request,url=new URL(request.url);
 if(request.method!=="GET"||url.origin!==self.location.origin||url.pathname.startsWith("/api/")||url.pathname.startsWith("/socket"))return;
 if(request.mode==="navigate"){
  event.respondWith(fetch(request).then(response=>{if(response.ok)caches.open(CACHE_NAME).then(cache=>cache.put(SHELL_URL,response.clone()));return response;}).catch(async()=>await caches.match(SHELL_URL)||new Response("Sigmael is offline. Reconnect to refresh live market data and trading services.",{status:503,headers:{"content-type":"text/plain; charset=utf-8"}})));
  return;
 }
 if(url.pathname==="/manifest.webmanifest"||url.pathname==="/app-icon.svg"){
  event.respondWith(caches.match(request).then(cached=>cached||fetch(request).then(response=>{if(response.ok)caches.open(CACHE_NAME).then(cache=>cache.put(request,response.clone()));return response;})));
 }
});
self.addEventListener("push",event=>{
 let payload={title:"Sigmael market alert",body:"A new trading intelligence alert is available.",url:"/"};
 if(event.data){try{payload=Object.assign(payload,event.data.json());}catch(_){payload.body=event.data.text()||payload.body;}}
 const show=async()=>{
  if(!event.data){for(const mode of ["live","demo"]){try{const r=await fetch("/api/trade-desk/notifications?mode="+mode,{cache:"no-store"});if(!r.ok)continue;const n=(await r.json()).items[0];if(n&&Date.now()-n.at<300000&&!(payload.at>n.at))payload={title:n.title,body:n.body,url:"/terminal",tag:n.id,at:n.at};}catch(_){}}}
  return self.registration.showNotification(payload.title||"Sigmael alert",{body:payload.body||"Open ETI to review this alert.",icon:"/app-icon.svg",badge:"/app-icon.svg",tag:payload.tag||"eti-market-alert",data:{url:payload.url||"/"}});
 };
 event.waitUntil(show());
});
self.addEventListener("notificationclick",event=>{
 event.notification.close();
 const target=new URL(event.notification.data&&event.notification.data.url||"/",self.location.origin);
 if(target.origin!==self.location.origin)return;
 event.waitUntil(self.clients.matchAll({type:"window",includeUncontrolled:true}).then(async clients=>{
  const existing=clients.find(client=>client.url.startsWith(self.location.origin));
  if(existing){await existing.navigate(target.href);return existing.focus();}
  return self.clients.openWindow(target.href);
 }));
});`;
export function withPwa(page: string): string {
  if (!page.includes("</head>") || !page.includes("</body>")) return page;
  return page.replace("</head>", PWA_CSS + PWA_HEAD + "</head>").replace("</body>", PWA_JS + "</body>");
}
