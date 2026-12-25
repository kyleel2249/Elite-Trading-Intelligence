/**
 * Bitget refuses requests (HTTP 403) from servers inside its Prohibited Jurisdictions, whoever owns the account.
 * The account holder is in Ghana, so the server that talks to Bitget must also sit somewhere Bitget serves.
 * Source: https://www.bitget.com/terms/legal/12560603875153 (read 2026-12-25; Bitget may change it at any time).
 */
export const ACCOUNT_REGION = "GH";

export const PROHIBITED_COUNTRIES: ReadonlySet<string> = new Set(
  ("AF AT BY BE BG CA CF CU HR CZ CY CD DK EE FI FR DE GR GW HT HK HU IS IR IQ IE IT JP KZ LV LB LY LI LT LU MY MT NL KP NO " +
    "PL PT RO RU SG SK SI SO SS SD ES SE TH AE US PR GU VI AS MP UM YE").split(" "),
);

export interface Egress { colo: string | null; country: string | null; permitted: boolean | null }

/** Where this Worker's outbound requests appear to come from. Unknown stays null rather than being guessed. */
export async function readEgress(fetchImpl: typeof fetch = fetch): Promise<Egress> {
  try {
    const res = await fetchImpl("https://www.cloudflare.com/cdn-cgi/trace", { signal: AbortSignal.timeout(4_000) });
    if (!res.ok) throw new Error("trace_unavailable");
    const text = await res.text();
    const colo = /^colo=([A-Z]{3})$/m.exec(text)?.[1] ?? null;
    const country = /^loc=([A-Z]{2})$/m.exec(text)?.[1] ?? null;
    return { colo, country, permitted: country ? !PROHIBITED_COUNTRIES.has(country) : null };
  } catch {
    return { colo: null, country: null, permitted: null };
  }
}
