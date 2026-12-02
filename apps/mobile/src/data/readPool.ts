type Entry<T> = { request: Promise<T>; expiresAt: number };

/** Concurrent callers share a read. Results are scoped to an authenticated account generation. */
export function createReadPool(now = Date.now) {
  const entries = new Map<string, Entry<unknown>>();
  let scope: number | undefined;
  return function read<T>(generation: number, path: string, load: () => Promise<T>, force = false): Promise<T> {
    if (scope !== generation) {
      scope = generation;
      entries.clear();
    }
    const current = entries.get(path) as Entry<T> | undefined;
    if (current && (current.expiresAt === Infinity || (!force && current.expiresAt > now()))) return current.request;
    for (const [key, entry] of entries) {
      if (entry.expiresAt <= now()) entries.delete(key);
    }
    const entry = { request: Promise.resolve().then(load), expiresAt: Infinity };
    entries.set(path, entry);
    entry.request.then(
      () => { entry.expiresAt = now() + 45_000; },
      () => { entry.expiresAt = now() + 20_000; },
    );
    return entry.request;
  };
}
