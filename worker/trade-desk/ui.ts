/**
 * The former browser-based trade desk has been retired.
 * Order entry and agent controls are provided by the native Kotlin Android application only.
 */
export const TRADE_DESK_CSS = `
.td-retired{margin:8px 0;padding:16px;background:#12161c;border:1px solid #2b3139;border-radius:8px;color:#e5e7eb;display:grid;gap:8px}
.td-retired h2{font-size:15px;margin:0}.td-retired p{font-size:13px;line-height:1.5;margin:0;color:#aab3bf}
`;

export const TRADE_DESK_JS = `(function(){
"use strict";
function mount(){
  if(document.getElementById("trade-desk-retired"))return;
  var anchor=document.querySelector(".tt-ticker");
  if(!anchor)return;
  var box=document.createElement("section");
  box.className="td-retired";
  box.id="trade-desk-retired";
  box.innerHTML="<h2>Use the Sigmael Android app for trading</h2><p>Browser order entry and browser-based agent controls have been retired. The production trading universe is fixed to Gold (XAUUSDT), GBP (GBPUSDUSDT) and EUR (EURUSDUSDT).</p><p>Each portfolio has one LONG day trader (15m) and one SHORT scalper (1m), using its assigned strategy. The server enforces these assignments independently of the client.</p>";
  anchor.after(box);
}
if(document.readyState==="loading")document.addEventListener("DOMContentLoaded",mount);else mount();
})();`;
