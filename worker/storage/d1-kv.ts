/** D1-backed compatibility adapter for legacy KV-style features. Schema is installed by migrations-agent/0001_kv.sql. */
type Stmt = { bind(...values: unknown[]): Stmt; first<T = any>(): Promise<T | null>; all<T = any>(): Promise<{ results: T[] }> ; run(): Promise<unknown> };
type DB = { prepare(sql: string): Stmt };
export class D1KvAdapter {
  private db: DB;
  constructor(db: DB) { this.db = db; }
  async get(key: string): Promise<string | null> {
    const row = await this.db.prepare("SELECT value, expires_at FROM eti_kv WHERE key = ?").bind(key).first<{ value: string; expires_at: number | null }>();
    if (!row) return null;
    if (row.expires_at !== null && row.expires_at <= Date.now()) return null;
    return row.value;
  }
  async put(key: string, value: string, options?: { expirationTtl?: number }): Promise<void> {
    const ttl = Number(options?.expirationTtl);
    const expires = Number.isFinite(ttl) && ttl > 0 ? Date.now() + Math.floor(ttl * 1000) : null;
    await this.db.prepare("INSERT INTO eti_kv (key, value, expires_at) VALUES (?, ?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value, expires_at = excluded.expires_at").bind(key, value, expires).run();
  }
  async delete(key: string): Promise<void> {
    await this.db.prepare("DELETE FROM eti_kv WHERE key = ?").bind(key).run();
  }
  /** Batch expired-key housekeeping once per day from the minute dispatcher; never on reads. */
  async pruneExpired(now = Date.now()): Promise<number> {
    const result = await this.db.prepare("DELETE FROM eti_kv WHERE expires_at IS NOT NULL AND expires_at <= ?").bind(now).run() as { meta?: { changes?: number } };
    return result.meta?.changes ?? 0;
  }
  async list(options: { prefix: string; limit?: number; cursor?: string }): Promise<{ keys: { name: string }[]; list_complete: boolean; cursor?: string }> {
    const limit = Math.max(1, Math.min(1000, Math.floor(options.limit ?? 1000)));
    const prefix = options.prefix;
    // Keyset pagination and a bounded range scan keep D1 from scanning earlier keys on every page.
    const rows = await this.db.prepare(
      "SELECT key FROM eti_kv WHERE key >= ? AND key < ? AND (? = '' OR key > ?) AND (expires_at IS NULL OR expires_at > ?) ORDER BY key LIMIT ?",
    ).bind(prefix, prefix + "\uffff", options.cursor ? "1" : "", options.cursor ?? "", Date.now(), limit + 1).all<{ key: string }>();
    const more = rows.results.length > limit;
    const page = rows.results.slice(0, limit);
    return { keys: page.map(row => ({ name: row.key })), list_complete: !more, ...(more && page.length ? { cursor: page[page.length - 1].key } : {}) };
  }
}
const adapters = new WeakMap<object, D1KvAdapter>();
export function withD1KvCompatibility<T extends Record<string, any>>(env: T): T {
  const db = env.ETI_AGENT_DB ?? env.ETI_PORTFOLIO_DB;
  if (!db || typeof db.prepare !== "function") return env;
  let adapter = adapters.get(db as object);
  if (!adapter) { adapter = new D1KvAdapter(db); adapters.set(db as object, adapter); }
  return new Proxy(env, { get(target, property, receiver) { if (property === "ETI_EXECUTION_LOG") return adapter; return Reflect.get(target, property, receiver); } });
}
