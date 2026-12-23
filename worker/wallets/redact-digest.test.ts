import test from "node:test";
import assert from "node:assert/strict";
import { detectSecret, findSecret } from "./redact.ts";

test("a hex digest is not mistaken for a WIF key, while real detections remain", () => {
  const digest = "0" + "5" + "a".repeat(51) + "0".repeat(11);
  assert.equal(digest.length, 64);
  assert.equal(findSecret({ mac: digest }), null);
  assert.equal(detectSecret(digest), "wif");
  assert.equal(findSecret({ note: "K" + "x".repeat(51) })?.kind, "wif");
  assert.equal(findSecret({ note: "a".repeat(64) })?.kind, "hex_private_key");
});
