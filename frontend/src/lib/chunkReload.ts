const CHUNK_RELOAD_KEY = 'traffic-lab:chunk-reload-at';
const CHUNK_RELOAD_COOLDOWN_MS = 10_000;

const CHUNK_ERROR_PATTERNS = [
  'Failed to fetch dynamically imported module',
  'Importing a module script failed',
  'error loading dynamically imported module',
];

export function isChunkLoadError(error: unknown): boolean {
  if (!(error instanceof Error)) {
    return false;
  }
  return CHUNK_ERROR_PATTERNS.some((pattern) => error.message.includes(pattern));
}

export function reloadOnceForChunkError(
  storage: Pick<Storage, 'getItem' | 'setItem'> | undefined = typeof window !== 'undefined'
    ? window.sessionStorage
    : undefined,
  reload: () => void = () => window.location.reload(),
  now: number = Date.now(),
): boolean {
  if (!storage) {
    return false;
  }
  try {
    const raw = storage.getItem(CHUNK_RELOAD_KEY);
    const lastReloadAt = raw ? Number(raw) : Number.NaN;
    if (!Number.isNaN(lastReloadAt) && now - lastReloadAt < CHUNK_RELOAD_COOLDOWN_MS) {
      return false;
    }
    storage.setItem(CHUNK_RELOAD_KEY, String(now));
  } catch {
    // sessionStorage 접근이 차단된 환경에서도 무한 리로드를 막기 위해 자동 새로고침을 건너뛴다.
    return false;
  }
  reload();
  return true;
}
