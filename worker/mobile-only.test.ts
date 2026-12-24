import test from "node:test";
import assert from "node:assert/strict";
import { enforceMobileOnly } from "./mobile-only.ts";

test("browser HTML shells are rejected in the mobile-only deployment", async () => {
  const response = enforceMobileOnly(new Response("<html><body>dashboard</body></html>", {
    headers: { "content-type": "text/html; charset=utf-8" }
  }));
  assert.equal(response.status, 404);
  assert.match(response.headers.get("content-type") ?? "", /application\/json/);
  assert.equal((await response.json()).error, "MOBILE_APP_ONLY");
});

test("native app API JSON responses remain available", async () => {
  const original = new Response(JSON.stringify({ ok: true }), {
    headers: { "content-type": "application/json" }
  });
  const response = enforceMobileOnly(original);
  assert.equal(response, original);
  assert.deepEqual(await response.json(), { ok: true });
});

test("PDF and other binary reports remain available to Android downloads", () => {
  const original = new Response(new Uint8Array([37, 80, 68, 70]), {
    headers: { "content-type": "application/pdf" }
  });
  assert.equal(enforceMobileOnly(original), original);
});
