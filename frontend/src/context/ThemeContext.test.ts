import { afterEach, describe, expect, it } from 'vitest';
import {
  THEME_STORAGE_KEY,
  applyThemeToDocument,
  resolveInitialTheme,
} from './ThemeContext';

const originalWindow = globalThis.window;
const originalDocument = globalThis.document;

function stubBrowser(options: { stored?: string | null; prefersLight?: boolean }) {
  const store = new Map<string, string>();
  if (options.stored !== undefined && options.stored !== null) {
    store.set(THEME_STORAGE_KEY, options.stored);
  }

  const dataset: Record<string, string> = {};
  const style: Record<string, string> = {};

  Object.defineProperty(globalThis, 'window', {
    configurable: true,
    value: {
      localStorage: {
        getItem: (key: string) => store.get(key) ?? null,
        setItem: (key: string, value: string) => store.set(key, value),
      },
      matchMedia: (query: string) => ({
        matches: query === '(prefers-color-scheme: light)' && Boolean(options.prefersLight),
      }),
    },
  });

  Object.defineProperty(globalThis, 'document', {
    configurable: true,
    value: {
      documentElement: { dataset, style },
    },
  });

  return { dataset, style };
}

afterEach(() => {
  Object.defineProperty(globalThis, 'window', { configurable: true, value: originalWindow });
  Object.defineProperty(globalThis, 'document', { configurable: true, value: originalDocument });
});

describe('ThemeContext helpers', () => {
  it('prefers stored light theme over system preference', () => {
    stubBrowser({ stored: 'light', prefersLight: false });
    expect(resolveInitialTheme()).toBe('light');
  });

  it('prefers stored dark theme over system preference', () => {
    stubBrowser({ stored: 'dark', prefersLight: true });
    expect(resolveInitialTheme()).toBe('dark');
  });

  it('falls back to system light preference when nothing is stored', () => {
    stubBrowser({ stored: null, prefersLight: true });
    expect(resolveInitialTheme()).toBe('light');
  });

  it('defaults to dark when nothing is stored and system prefers dark', () => {
    stubBrowser({ stored: null, prefersLight: false });
    expect(resolveInitialTheme()).toBe('dark');
  });

  it('applies dataset.theme and colorScheme on documentElement', () => {
    const { dataset, style } = stubBrowser({});
    applyThemeToDocument('light');
    expect(dataset.theme).toBe('light');
    expect(style.colorScheme).toBe('light');

    applyThemeToDocument('dark');
    expect(dataset.theme).toBe('dark');
    expect(style.colorScheme).toBe('dark');
  });
});
