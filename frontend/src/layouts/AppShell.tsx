import {
  Activity,
  GitCompare,
  History,
  LayoutDashboard,
  Menu,
  Moon,
  ShieldAlert,
  ShieldCheck,
  SlidersHorizontal,
  Sun,
  X,
} from 'lucide-react';
import { useEffect, useState } from 'react';
import { Link, NavLink, Outlet, useLocation } from 'react-router';
import { apiClient } from '../api/client';
import type { KillSwitch, RunSummary } from '../api/contract';
import { useTheme } from '../context/ThemeContext';

const NAV_ITEMS = [
  { to: '/', label: '대시보드', icon: LayoutDashboard, end: true },
  { to: '/scenarios/ticketing/new', label: '실험 설정', icon: SlidersHorizontal },
  { to: '/runs', label: '실행 이력', icon: History },
  { to: '/compare', label: '실행 비교', icon: GitCompare },
  { to: '/admin', label: '관리자', icon: ShieldAlert },
];

export function AppShell() {
  const [activeRun, setActiveRun] = useState<RunSummary | null>(null);
  const [killSwitch, setKillSwitch] = useState<KillSwitch>({ engaged: false });
  const [mobileNavOpen, setMobileNavOpen] = useState(false);
  const location = useLocation();
  const { theme, toggleTheme } = useTheme();

  useEffect(() => {
    void location.pathname;
    setMobileNavOpen(false);
  }, [location.pathname]);

  useEffect(() => {
    if (!mobileNavOpen) return;
    function handleKeyDown(event: KeyboardEvent) {
      if (event.key === 'Escape') {
        setMobileNavOpen(false);
      }
    }
    window.addEventListener('keydown', handleKeyDown);
    return () => {
      window.removeEventListener('keydown', handleKeyDown);
    };
  }, [mobileNavOpen]);

  useEffect(() => {
    let cancelled = false;
    async function loadHeaderState() {
      const [runsPage, ks] = await Promise.all([apiClient.listRuns(0), apiClient.getKillSwitch()]);
      if (cancelled) return;
      const running = runsPage.items.find(
        (run) => run.state === 'RUNNING' || run.state === 'PREPARING' || run.state === 'VERIFYING',
      );
      setActiveRun(running ?? null);
      setKillSwitch(ks);
    }
    void loadHeaderState();

    function handleKillSwitchEvent(event: Event) {
      const custom = event as CustomEvent<KillSwitch>;
      if (custom.detail) {
        setKillSwitch(custom.detail);
        void loadHeaderState();
      }
    }
    window.addEventListener('traffic-lab:kill-switch', handleKillSwitchEvent);

    return () => {
      cancelled = true;
      window.removeEventListener('traffic-lab:kill-switch', handleKillSwitchEvent);
    };
  }, []);

  return (
    <div className="flex min-h-screen bg-slate-950 text-slate-100">
      <aside className="hidden w-60 shrink-0 flex-col border-r border-slate-800/80 bg-slate-900/50 md:flex">
        <div className="flex h-16 items-center gap-2.5 border-b border-slate-800/80 px-5">
          <div className="flex h-8 w-8 items-center justify-center rounded-lg bg-indigo-500/20 text-indigo-400 ring-1 ring-indigo-500/30">
            <Activity className="h-4 w-4" />
          </div>
          <div>
            <Link to="/" className="text-sm font-semibold tracking-tight text-white">
              Traffic Lab
            </Link>
            <p className="text-[11px] text-slate-400">트래픽 실험 플랫폼</p>
          </div>
        </div>

        <nav className="flex-1 space-y-1 p-3">
          {NAV_ITEMS.map(({ to, label, icon: Icon, end }) => (
            <NavLink
              key={to}
              to={to}
              end={end}
              className={({ isActive }) =>
                `flex items-center gap-2.5 rounded-lg px-3 py-2 text-sm font-medium transition ${
                  isActive
                    ? 'bg-indigo-500/15 text-indigo-300 ring-1 ring-indigo-500/30'
                    : 'text-slate-400 hover:bg-slate-800/70 hover:text-slate-100'
                }`
              }
            >
              <Icon className="h-4 w-4" />
              {label}
            </NavLink>
          ))}
        </nav>

        <div className="border-t border-slate-800/80 p-4">
          {apiClient.isMockMode && (
            <div className="rounded-lg border border-amber-500/25 bg-amber-500/10 px-3 py-2 text-xs text-amber-300">
              목업 데이터 모드
              <p className="mt-0.5 text-[11px] text-amber-200/70">
                백엔드 API 연동 전 계약 스키마 기반 데이터로 동작합니다.
              </p>
            </div>
          )}
        </div>
      </aside>

      {mobileNavOpen && (
        <div
          className="fixed inset-0 z-40 md:hidden"
          role="dialog"
          aria-modal="true"
          aria-label="내비게이션 메뉴"
          id="mobile-nav-drawer"
        >
          <div
            className="fixed inset-0 bg-slate-950/75 backdrop-blur-xs"
            onClick={() => setMobileNavOpen(false)}
            aria-hidden="true"
          />
          <aside className="fixed inset-y-0 left-0 z-50 flex w-72 max-w-[85vw] flex-col border-r border-slate-800 bg-slate-900 shadow-2xl">
            <div className="flex h-16 items-center justify-between border-b border-slate-800/80 px-5">
              <div className="flex items-center gap-2.5">
                <div className="flex h-8 w-8 items-center justify-center rounded-lg bg-indigo-500/20 text-indigo-400 ring-1 ring-indigo-500/30">
                  <Activity className="h-4 w-4" />
                </div>
                <div>
                  <Link
                    to="/"
                    onClick={() => setMobileNavOpen(false)}
                    className="text-sm font-semibold tracking-tight text-white"
                  >
                    Traffic Lab
                  </Link>
                  <p className="text-[11px] text-slate-400">트래픽 실험 플랫폼</p>
                </div>
              </div>
              <button
                type="button"
                onClick={() => setMobileNavOpen(false)}
                aria-label="메뉴 닫기"
                className="inline-flex h-8 w-8 items-center justify-center rounded-lg text-slate-400 transition hover:bg-slate-800 hover:text-white"
              >
                <X className="h-4 w-4" />
              </button>
            </div>

            <nav className="flex-1 space-y-1 p-3">
              {NAV_ITEMS.map(({ to, label, icon: Icon, end }) => (
                <NavLink
                  key={to}
                  to={to}
                  end={end}
                  onClick={() => setMobileNavOpen(false)}
                  className={({ isActive }) =>
                    `flex items-center gap-2.5 rounded-lg px-3 py-2 text-sm font-medium transition ${
                      isActive
                        ? 'bg-indigo-500/15 text-indigo-300 ring-1 ring-indigo-500/30'
                        : 'text-slate-400 hover:bg-slate-800/70 hover:text-slate-100'
                    }`
                  }
                >
                  <Icon className="h-4 w-4" />
                  {label}
                </NavLink>
              ))}
            </nav>

            <div className="border-t border-slate-800/80 p-4">
              {apiClient.isMockMode && (
                <div className="rounded-lg border border-amber-500/25 bg-amber-500/10 px-3 py-2 text-xs text-amber-300">
                  목업 데이터 모드
                  <p className="mt-0.5 text-[11px] text-amber-200/70">
                    백엔드 API 연동 전 계약 스키마 기반 데이터로 동작합니다.
                  </p>
                </div>
              )}
            </div>
          </aside>
        </div>
      )}

      <div className="flex min-w-0 flex-1 flex-col">
        <header className="sticky top-0 z-10 flex h-16 items-center justify-between gap-4 border-b border-slate-800/80 bg-slate-950/85 px-6 backdrop-blur">
          <div className="flex items-center gap-3">
            <button
              type="button"
              onClick={() => setMobileNavOpen(true)}
              aria-label="메뉴 열기"
              aria-expanded={mobileNavOpen}
              aria-controls="mobile-nav-drawer"
              className="inline-flex h-9 w-9 items-center justify-center rounded-lg border border-slate-800 bg-slate-900 text-slate-300 transition hover:border-slate-700 hover:text-white md:hidden"
            >
              <Menu className="h-4 w-4" />
            </button>
            <Link to="/" className="text-sm font-semibold text-white md:hidden">
              Traffic Lab
            </Link>
            {activeRun ? (
              <Link
                to={`/runs/${activeRun.runId}/monitor`}
                className="inline-flex items-center gap-2 rounded-full border border-indigo-500/30 bg-indigo-500/10 px-3 py-1 text-xs font-medium text-indigo-200 transition hover:bg-indigo-500/20"
              >
                <span className="h-2 w-2 animate-pulse rounded-full bg-indigo-400" />
                실행 중: {activeRun.scenarioId} ({activeRun.strategy.strategyId})
              </Link>
            ) : (
              <span className="inline-flex items-center gap-2 rounded-full border border-slate-800 bg-slate-900 px-3 py-1 text-xs text-slate-400">
                <span className="h-2 w-2 rounded-full bg-slate-500" />
                실행 중인 실험 없음
              </span>
            )}
          </div>

          <div className="flex items-center gap-3">
            <Link
              to="/admin"
              className={`inline-flex items-center gap-1.5 rounded-full border px-3 py-1 text-xs font-medium transition ${
                killSwitch.engaged
                  ? 'border-rose-500/40 bg-rose-500/15 text-rose-300'
                  : 'border-emerald-500/30 bg-emerald-500/10 text-emerald-300'
              }`}
            >
              {killSwitch.engaged ? (
                <>
                  <ShieldAlert className="h-3.5 w-3.5" />킬 스위치 활성화
                </>
              ) : (
                <>
                  <ShieldCheck className="h-3.5 w-3.5" />
                  안전장치 정상
                </>
              )}
            </Link>

            <button
              type="button"
              onClick={toggleTheme}
              aria-label={theme === 'dark' ? '라이트 테마로 전환' : '다크 테마로 전환'}
              title={theme === 'dark' ? '라이트 테마로 전환' : '다크 테마로 전환'}
              className="inline-flex h-8 w-8 items-center justify-center rounded-lg border border-slate-800 bg-slate-900 text-slate-300 transition hover:border-slate-700 hover:text-white"
            >
              {theme === 'dark' ? (
                <Sun className="h-4 w-4 text-amber-400" />
              ) : (
                <Moon className="h-4 w-4 text-indigo-400" />
              )}
            </button>
          </div>
        </header>

        <main className="flex-1 p-6 lg:p-8">
          <Outlet />
        </main>
      </div>
    </div>
  );
}
