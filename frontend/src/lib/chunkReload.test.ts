import { describe, expect, it, vi } from 'vitest';
import { isChunkLoadError, reloadOnceForChunkError } from './chunkReload';

function memoryStorage() {
  const map = new Map<string, string>();
  return {
    getItem: (key: string) => map.get(key) ?? null,
    setItem: (key: string, value: string) => {
      map.set(key, value);
    },
  };
}

describe('chunkReload', () => {
  it('detects dynamic import chunk load errors', () => {
    expect(
      isChunkLoadError(
        new TypeError(
          'Failed to fetch dynamically imported module: https://example.com/assets/Page-123.js',
        ),
      ),
    ).toBe(true);
    expect(isChunkLoadError(new Error('Importing a module script failed.'))).toBe(true);
    expect(isChunkLoadError(new Error('Network request failed'))).toBe(false);
    expect(isChunkLoadError('string error')).toBe(false);
  });

  it('reloads once within cooldown window and allows again after 10 seconds', () => {
    const storage = memoryStorage();
    const reload = vi.fn();

    expect(reloadOnceForChunkError(storage, reload, 1_000)).toBe(true);
    expect(reload).toHaveBeenCalledTimes(1);

    // 10초 이내 재호출은 무한 루프 방지를 위해 건너뛴다.
    expect(reloadOnceForChunkError(storage, reload, 5_000)).toBe(false);
    expect(reload).toHaveBeenCalledTimes(1);

    // 10초 경과 후에는 다시 새로고침을 허용한다.
    expect(reloadOnceForChunkError(storage, reload, 11_000)).toBe(true);
    expect(reload).toHaveBeenCalledTimes(2);
  });
});
