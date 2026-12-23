/**
 * In-process trust for the Worker's own agents. A Request created here is recognised by object identity,
 * so nothing arriving over HTTP (headers, body, URL) can claim to be an agent. Never call this with
 * a URL, method or body taken from an outside caller unless that caller was already authorised.
 */
const trusted = new WeakSet<Request>();
export function internalRequest(url: string, init?: RequestInit): Request {
  const request = new Request(url, init);
  trusted.add(request);
  return request;
}
export const isInternal = (request: Request): boolean => trusted.has(request);
