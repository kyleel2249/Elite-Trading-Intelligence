# Infrastructure: Redis, task queue, models, 3D view

What was built, what it is verified against, and what it is not.

## Redis, cache, locks, rate limits (`app/infra/`)
`redis_client.py` is a dependency-free RESP2 client (the `redis` package cannot be installed here). `cache.py` adds a JSON cache that degrades to "miss" on outage, token-checked distributed locks, and a fixed-window rate limiter (fail-open). Set `REDIS_URL` to enable; nothing changes when it is blank. Tests run against a real `redis-server` started on a free port.

## Task queue (`app/infra/taskqueue.py`, `app/tasks/`)
Celery-style semantics without the Celery package: `@task`, `.delay()`, `countdown`/`eta`, retries with exponential backoff, dead-letter list, stored results, crash recovery of messages whose worker died, and a `Beat` scheduler (one enqueue per period even with several schedulers). **At-least-once delivery: tasks must be idempotent.** Run a worker with `REDIS_URL=redis://host:6379/0 python -m app.infra.worker --queues default --beat`; `docker compose --profile queue up` starts Redis and a worker. Tasks: `research.forecast`, `research.vector_index` (serialised by a Redis lock), `system.ping`.

## Models and vector storage (`app/research/`)
* `neural.py`: a numpy MLP forecaster (PyTorch is not installable here), backprop verified against finite differences, judged by the same leak-free walk-forward MASE as every other model. On a random walk it correctly shows no edge. Opt in with `forecast(..., models=with_neural())` or `neural=True` on the task.
* `vector_store.py`: durable vector database on SQLite (WAL, transactional batch insert, multi-process safe) with the same interface as `VectorMemory`. Exact cosine search; suited to up to a few hundred thousand notes. pgvector/Qdrant are not included (no server available to verify against).

## 3D depth surface (`worker/viz3d/`)
A raw-WebGL surface of cumulative order-book depth over time (bids green, asks red), rotate/zoom by mouse, touch or keyboard, with a clear message when WebGL is unavailable. It replaces React Three Fiber for this one view; no build step.

## Not built
* **Next.js / React / Tailwind frontend:** needs `npm install` and a build, which this environment cannot do; code that cannot be compiled or run here would be unverified. The Worker-served dashboard remains the UI.
* **docker-compose queue profile:** written but not run here (no Docker); the worker command itself is tested as a subprocess against a real Redis.
* **Celery, PyTorch, pgvector** as packages/servers, for the same reason; the equivalents above are tested substitutes, not those products.
