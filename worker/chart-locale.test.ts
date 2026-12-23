import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";

test("every chart validates the browser locale before formatting dates", () => {
  for (const file of ["./ui/trading-terminal.ts", "./index.ts"]) {
    const source = readFileSync(new URL(file, import.meta.url), "utf8");
    const charts = source.match(/createChart\([A-Za-z]+,\s*\{/g) ?? [];
    const guarded = source.match(/createChart\([A-Za-z]+,\s*\{localization:\{locale:/g) ?? [];
    assert.ok(charts.length > 0, file);
    assert.equal(guarded.length, charts.length, file);
  }
});
