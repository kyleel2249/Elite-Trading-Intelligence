import test from "node:test";
import assert from "node:assert/strict";
import app from "../main.ts";

const pages = [
  { path: "/agents", label: "AI Agents", expected: ["max-width:1920px", "eti-nav", "href='/alpha'", "href='/journal'"] },
  { path: "/gainz", label: "GainzAlgo Intelligence", expected: ["max-width:1920px"] },
  { path: "/alpha", label: "Global Alpha Center", expected: ["max-width:1920px"] },
  { path: "/journal", label: "Execution Log PDF", expected: ["width:min(92vw,520px)", "Download execution log (PDF)"] },
  { path: "/pro", label: "ETI Pro", expected: ["max-width:1700px", "1920px"] },
  { path: "/terminal", label: "Pro Terminal", expected: ["max-width:1920px", "tt-shell"] }
];

test("browser dashboard routes are disabled in the native Android deployment", async () => {
  const response = await app.fetch(new Request("https://eti.test/"), {} as any);
  assert.equal(response.status, 404);
  assert.equal((await response.json() as any).error, "MOBILE_APP_ONLY");
});

test("all standalone browser workspaces are disabled while API services remain separate", async () => {
  for (const page of pages) {
    const response = await app.fetch(new Request("https://eti.test" + page.path), {} as any);
    assert.equal(response.status, 404, page.label + " must not expose a browser workspace");
    assert.equal((await response.json() as any).error, "MOBILE_APP_ONLY", page.label);
  }
});
