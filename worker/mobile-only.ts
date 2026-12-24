/**
 * The production client is the native Kotlin Android application.
 * Keep API, JSON, binary reports and other non-HTML responses available to it,
 * but never serve a browser-rendered application shell from the Worker.
 */
export function enforceMobileOnly(response: Response): Response {
  const contentType = response.headers.get("content-type") ?? "";
  if (!/^text\/html(?:\s*;|$)/i.test(contentType)) return response;

  const headers = new Headers(response.headers);
  headers.set("content-type", "application/json; charset=utf-8");
  headers.set("cache-control", "no-store");
  headers.set("x-content-type-options", "nosniff");
  headers.delete("content-length");
  headers.delete("content-encoding");
  headers.delete("etag");

  return new Response(JSON.stringify({
    error: "MOBILE_APP_ONLY",
    message: "Sigmael Auto Trade is available through the native Android application. Use the in-app API connection for trading and intelligence services."
  }), { status: 404, headers });
}
