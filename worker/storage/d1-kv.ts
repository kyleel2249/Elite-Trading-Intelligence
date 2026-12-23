/** D1-backed compatibility adapter for legacy KV-style features. The Worker no longer needs a Cloudflare KV binding. */
type Stmt = { bind(...values: unknown[]): Stmt; first<T = any>(): Promise<T | null>; all<T = any>(): Promise<{ results: T[] }>; run(): Promise<unknown> };
type DB = { prepare(sql: string): Stmt };
export class D1KvAdapter {
  private db: DB; private ready: Promise<void> | null = null;
  constructor(db: DB) { this.db = db; }
  private ensure(): Promise<void> {
    if (!this.ready) this.ready = this.db.prepare("CREATE TABLE IF NOT EXISTS eti_kv (key TEXT PRIMARY KEY, value TEXT NOT NULL, expires_at INTEGER)").run().then(() => undefined);
    return this.ready;
  }
  async get(key: string): Promise<string | null> {
    await this.ensure();
    const row = await this.db.prepare("SELECT value, expires_at FROM eti_kv WHERE key = ?").bind(key).first<{ value: string; expires_at: number | null }>();
    if (!row) return null;
    if (row.expires_at !== null && row.expires_at <= Date.now()) { await this.delete(key); return null; }
    return row.value;
  }
  async put(key: string, value: string, options?: { expirationTtl?: number }): Promise<void> {
    await this.ensure();
    const ttl = Number(options?.expirationTtl);
    const expires = Number.isFinite(ttl) && ttl > 0 ? Date.now() + Math.floor(ttl * 1000) : null;
    await this.db.prepare("INSERT INTO eti_kv (key, value, expires_at) VALUES (?, ?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value, expires_at = excluded.expires_at").bind(key, value, expires).run();
  }
  async delete(key: string): Promise<void> { await this.ensure(); await this.db.prepare("DELETE FROM eti_kv WHERE key = ?").bind(key).run(); }
  async list(options: { prefix: string; limit?: number; cursor?: string }): Promise<{ keys: { name: string }[]; list_complete: boolean; cursor?: string }> {
    await this.ensure();
    const limit = Math.max(1, Math.min(1000, Math.floor(options.limit ?? 1000)));
    const offset = Math.max(0, Number.parseInt(options.cursor ?? "0", 10) || 0);
    const rows = await this.db.prepare("SELECT key FROM eti_kv WHERE substr(key, 1, ?) = ? AND (expires_at IS NULL OR expires_at > ?) ORDER BY key LIMIT ? OFFSET ?").bind(options.prefix.length, options.prefix, Date.now(), limit + 1, offset).all<{ key: string }>();
    const more = rows.results.length > limit;
    return { keys: rows.results.slice(0, limit).map(row => ({ name: row.key })), list_complete: !more, ...(more ? { cursor: String(offset + limit) } : {}) };
  }
}
const adapters = new WeakMap<object, D1KvAdapter>();
export function withD1KvCompatibility<T extends Record<string, any>>(env: T): T {
  const db = env.ETI_PORTFOLIO_DB;
  if (!db || typeof db.prepare !== "function") return env;
  let adapter = adapters.get(db as object);
  if (!adapter) { adapter = new D1KvAdapter(db); adapters.set(db as object, adapter); }
  return new Proxy(env, { get(target, property, receiver) { if (property === "ETI_EXECUTION_LOG") return adapter; return Reflect.get(target, property, receiver); } });
}