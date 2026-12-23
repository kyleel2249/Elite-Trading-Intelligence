/**
 * Output for the Cloudflare Pages project connected to this repository.
 * The application runs on the Worker (see wrangler.jsonc); Pages only forwards visitors to it, so it never serves a second copy.
 */
import { mkdir, writeFile } from "node:fs/promises";

const target = new URL(process.env.ETI_PUBLIC_URL || "https://sigmael-auto-trade.cintexatechnologies.workers.dev").origin;
await mkdir("dist", { recursive: true });
await writeFile("dist/_redirects", `/* ${target}/:splat 302\n`);
await writeFile("dist/index.html", `<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="robots" content="noindex"><meta http-equiv="refresh" content="0;url=${target}/"><title>Sigmael Auto Trade</title></head><body><p><a href="${target}/">Open Sigmael Auto Trade</a></p></body></html>\n`);
console.log("Pages redirect written to dist/ ->", target);
