import {
  AlertTriangle,
  ArrowUpDown,
  ChevronDown,
  ChevronLeft,
  ChevronRight,
  Film,
  Filter,
  GitCompareArrows,
  RotateCcw,
} from 'lucide-react';
import { useEffect, useMemo, useRef, useState } from 'react';
import { Link, useNavigate } from 'react-router';
import { apiClient, type RecordingMeta } from '../api/client';
import type { RunPage, RunState, RunSummary, ScenarioSummary } from '../api/contract';
import { RunStateBadge } from '../components/RunStateBadge';
import {
  addSeenStrategies,
  groupRunsByBatch,
  type HistoryChoice,
  type HistoryQuery,
  hasMixedScenarios,
  lastPageOf,
  MAX_COMPARE_RUNS,
  type PeriodFilter,
  pageToReadInstead,
  type RecordingFilter,
  type StrategiesByScenario,
  strategyOptions,
  toggleSelected,
  toRunFilter,
  withChoice,
} from '../lib/runHistoryHelpers';

type SortKey = 'latest' | 'successTps' | 'latencyP99' | 'errorRate';

const NO_CHOICE: HistoryChoice = {
  scenario: 'ALL',
  strategy: 'ALL',
  state: 'ALL',
  period: 'ALL',
};

const RUN_STATES: Array<{ value: RunState; label: string }> = [
  { value: 'QUEUED', label: '대기 중' },
  { value: 'PREPARING', label: '준비 중' },
  { value: 'RUNNING', label: '실행 중' },
  { value: 'VERIFYING', label: '검증 중' },
  { value: 'COMPLETED', label: '완료' },
  { value: 'CANCELLED', label: '취소됨' },
  { value: 'ABORTED', label: '강제 중단' },
  { value: 'FAILED', label: '실패' },
];

const PERIOD_OPTIONS: Array<{ value: PeriodFilter; label: string }> = [
  { value: 'ALL', label: '전체 기간' },
  { value: 'TODAY', label: '오늘' },
  { value: '7D', label: '최근 7일' },
  { value: '30D', label: '최근 30일' },
];

const RECORDING_OPTIONS: Array<{ value: RecordingFilter; label: string }> = [
  { value: 'ALL', label: '전체' },
  { value: 'RECORDED', label: '녹화됨' },
  { value: 'UNRECORDED', label: '미지정' },
];

const SORT_OPTIONS: Array<{ value: SortKey; label: string }> = [
  { value: 'latest', label: '최신순' },
  { value: 'successTps', label: '성공 TPS 높은순' },
  { value: 'latencyP99', label: '지연 p99 낮은순' },
  { value: 'errorRate', label: '에러율 높은순' },
];

function formatPercent(rate?: number): string {
  if (rate === undefined) return '-';
  return `${(rate * 100).toFixed(2)}%`;
}

function formatNumber(value?: number, digits = 1): string {
  if (value === undefined) return '-';
  return value.toLocaleString('ko-KR', { maximumFractionDigits: digits });
}

function formatTime(iso: string): string {
  return new Date(iso).toLocaleString('ko-KR', {
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
  });
}

export function RunHistoryPage() {
  const navigate = useNavigate();
  const [runPage, setRunPage] = useState<RunPage | null>(null);
  const [fetching, setFetching] = useState(true);
  const [failed, setFailed] = useState(false);
  const [reloadCount, setReloadCount] = useState(0);
  const [scenarios, setScenarios] = useState<ScenarioSummary[] | null>(null);
  const [scenariosFailed, setScenariosFailed] = useState(false);
  const [recordings, setRecordings] = useState<Record<string, RecordingMeta>>({});
  const [seenStrategies, setSeenStrategies] = useState<StrategiesByScenario>({});
  const [manifestStrategies, setManifestStrategies] = useState<StrategiesByScenario>({});
  const requestedManifests = useRef(new Set<string>());

  const [query, setQuery] = useState<HistoryQuery>({ choice: NO_CHOICE, page: 0 });
  const { choice, page } = query;
  const [requestedByFilter, setRequestedByFilter] = useState<string>('ALL');
  const [recordingFilter, setRecordingFilter] = useState<RecordingFilter>('ALL');
  const [sortBy, setSortBy] = useState<SortKey>('latest');
  const [selectedRuns, setSelectedRuns] = useState<RunSummary[]>([]);
  const [expandedBatches, setExpandedBatches] = useState<Set<string>>(() => new Set());

  function loadScenarios() {
    setScenariosFailed(false);
    apiClient
      .listScenarios()
      .then(setScenarios)
      .catch(() => setScenariosFailed(true));
  }

  // 시나리오 목록은 과부하 중에 수십 초 걸릴 수 있어 이력과 따로 한 번만 받는다. 실패하면 사용자가 다시 부른다.
  useEffect(loadScenarios, []);

  // biome-ignore lint/correctness/useExhaustiveDependencies: reloadCount 는 '다시 시도'로 같은 조건을 다시 읽게 한다.
  useEffect(() => {
    let cancelled = false;
    async function load() {
      setFetching(true);
      try {
        const [next, recordingMap] = await Promise.all([
          apiClient.listRuns(query.page, toRunFilter(query.choice)),
          apiClient.getRecordingMap(),
        ]);
        if (cancelled) return;
        const instead = pageToReadInstead(query.page, next);
        if (instead !== undefined) {
          setQuery({ ...query, page: instead });
          return;
        }
        setRunPage(next);
        setRecordings(recordingMap);
        setSeenStrategies((seen) => addSeenStrategies(seen, next.items));
        setFailed(false);
      } catch {
        if (cancelled) return;
        setFailed(true);
      }
      setFetching(false);
    }
    void load();
    return () => {
      cancelled = true;
    };
  }, [query, reloadCount]);

  // 고른 시나리오의 manifest 는 한 번만 받는다. 실패하면 다음에 그 시나리오를 고를 때 다시 받는다.
  useEffect(() => {
    const scenarioId = choice.scenario;
    if (scenarioId === 'ALL' || requestedManifests.current.has(scenarioId)) return;
    requestedManifests.current.add(scenarioId);
    void apiClient.getScenario(scenarioId).then((detail) => {
      if (!detail) {
        requestedManifests.current.delete(scenarioId);
        return;
      }
      const strategies = detail.manifest.axes.flatMap((axis) =>
        axis.strategies.map((strategy) => strategy.id),
      );
      setManifestStrategies((known) => ({ ...known, [scenarioId]: strategies }));
    });
  }, [choice.scenario]);

  const runs = useMemo(() => runPage?.items ?? [], [runPage]);
  const total = runPage?.total ?? 0;
  const pageSize = runPage?.size ?? 20;

  const scenarioNameMap = useMemo(
    () => new Map((scenarios ?? []).map((s) => [s.scenarioId, s.name])),
    [scenarios],
  );

  const availableStrategies = useMemo(
    () => strategyOptions(seenStrategies, manifestStrategies, choice.scenario),
    [seenStrategies, manifestStrategies, choice.scenario],
  );

  const availableRequesters = useMemo(() => {
    const requesters = new Set(runs.map((run) => run.requestedBy));
    if (requestedByFilter !== 'ALL') requesters.add(requestedByFilter);
    return Array.from(requesters).sort();
  }, [runs, requestedByFilter]);

  const filteredRuns = useMemo(() => {
    const result = runs.filter((run) => {
      if (requestedByFilter !== 'ALL' && run.requestedBy !== requestedByFilter) return false;
      if (recordingFilter !== 'ALL') {
        const isRecorded = Boolean(recordings[run.runId]?.recorded);
        if (recordingFilter === 'RECORDED' && !isRecorded) return false;
        if (recordingFilter === 'UNRECORDED' && isRecorded) return false;
      }
      return true;
    });

    return [...result].sort((a, b) => {
      switch (sortBy) {
        case 'latest':
          return new Date(b.createdAt).getTime() - new Date(a.createdAt).getTime();
        case 'successTps': {
          const av = a.summary?.avgSuccessTps ?? -1;
          const bv = b.summary?.avgSuccessTps ?? -1;
          return bv - av;
        }
        case 'latencyP99': {
          const av = a.summary?.latencyMillis?.p99 ?? Number.POSITIVE_INFINITY;
          const bv = b.summary?.latencyMillis?.p99 ?? Number.POSITIVE_INFINITY;
          return av - bv;
        }
        case 'errorRate': {
          const av = a.summary?.errorRate ?? -1;
          const bv = b.summary?.errorRate ?? -1;
          return bv - av;
        }
        default:
          return 0;
      }
    });
  }, [runs, requestedByFilter, recordingFilter, recordings, sortBy]);

  const batchGroups = useMemo(() => groupRunsByBatch(filteredRuns), [filteredRuns]);

  const selectedIds = useMemo(() => selectedRuns.map((run) => run.runId), [selectedRuns]);
  const isMixed = hasMixedScenarios(selectedRuns);
  const canCompare = selectedRuns.length >= 2 && !isMixed;

  function changeChoice(patch: Partial<HistoryChoice>) {
    setQuery((prev) => withChoice(prev, patch));
  }

  function changePage(next: number) {
    setQuery((prev) => ({ ...prev, page: next }));
  }

  function handleResetFilters() {
    changeChoice(NO_CHOICE);
    setRequestedByFilter('ALL');
    setRecordingFilter('ALL');
    setSortBy('latest');
  }

  function toggleBatchExpand(batchId: string) {
    setExpandedBatches((prev) => {
      const next = new Set(prev);
      if (next.has(batchId)) {
        next.delete(batchId);
      } else {
        next.add(batchId);
      }
      return next;
    });
  }

  const totalPages = lastPageOf(total, pageSize) + 1;
  const shownPage = runPage?.page ?? 0;
  const rangeStart = total === 0 ? 0 : shownPage * pageSize + 1;
  const rangeEnd = Math.min(total, shownPage * pageSize + runs.length);

  function handleCompare() {
    if (!canCompare) return;
    void navigate(`/compare?ids=${selectedIds.join(',')}`);
  }

  if (!runPage && !failed) {
    return (
      <div className="mx-auto max-w-6xl space-y-6">
        <div className="h-24 animate-pulse rounded-2xl bg-slate-900" />
        <div className="h-16 animate-pulse rounded-xl bg-slate-900" />
        <div className="h-72 animate-pulse rounded-xl bg-slate-900" />
      </div>
    );
  }

  return (
    <div className="mx-auto max-w-6xl space-y-6">
      {/* Header */}
      <section className="flex flex-col justify-between gap-4 rounded-2xl border border-slate-800/90 bg-gradient-to-br from-slate-900 via-slate-900 to-indigo-950/35 p-6 sm:flex-row sm:items-center">
        <div>
          <span className="inline-flex items-center rounded-md border border-indigo-500/30 bg-indigo-500/10 px-2 py-0.5 font-mono text-xs text-indigo-300">
            S-06 · RUN HISTORY
          </span>
          <h1 className="mt-2 text-2xl font-semibold tracking-tight text-white">실행 이력</h1>
          <p className="mt-1 text-sm text-slate-400">
            전체 실험 결과를 조건으로 거르고, 같은 시나리오의 실험 2~4개를 선택해 나란히 비교할 수
            있습니다.
          </p>
        </div>

        <div role="status" className="text-right text-xs text-slate-400">
          조건에 맞는{' '}
          <span className="font-mono text-sm font-semibold text-white">{failed ? '-' : total}</span>
          건 · 현재 페이지 표시{' '}
          <span className="font-mono text-sm font-semibold text-indigo-300">
            {failed ? '-' : filteredRuns.length}
          </span>
          건
        </div>
      </section>

      {/* Filters & Sort */}
      <section className="rounded-xl border border-slate-800 bg-slate-900/60 p-4">
        <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
          <div className="space-y-1">
            <label className="block space-y-1 text-xs text-slate-400">
              <span className="flex items-center gap-1 font-medium">
                <Filter className="h-3.5 w-3.5" />
                시나리오
              </span>
              <select
                value={choice.scenario}
                onChange={(e) => changeChoice({ scenario: e.target.value, strategy: 'ALL' })}
                className="w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 text-sm text-slate-200 focus:border-indigo-500 focus:outline-none"
              >
                <option value="ALL">전체 시나리오</option>
                {scenarios?.map((scenario) => (
                  <option key={scenario.scenarioId} value={scenario.scenarioId}>
                    {scenario.name} ({scenario.scenarioId})
                  </option>
                ))}
                {!scenarios && !scenariosFailed && <option disabled>불러오는 중</option>}
              </select>
            </label>
            {scenariosFailed && (
              <p
                role="alert"
                className="flex items-center justify-between gap-2 text-xs text-amber-300"
              >
                목록을 불러오지 못했습니다.
                <button
                  type="button"
                  onClick={loadScenarios}
                  className="shrink-0 underline hover:text-amber-200"
                >
                  다시 불러오기
                </button>
              </p>
            )}
          </div>

          <label className="space-y-1 text-xs text-slate-400">
            <span className="font-medium">전략</span>
            <select
              value={choice.strategy}
              onChange={(e) => changeChoice({ strategy: e.target.value })}
              className="w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 text-sm text-slate-200 focus:border-indigo-500 focus:outline-none"
            >
              <option value="ALL">전체 전략</option>
              {availableStrategies.map((strategyId) => (
                <option key={strategyId} value={strategyId}>
                  {strategyId}
                </option>
              ))}
            </select>
          </label>

          <label className="space-y-1 text-xs text-slate-400">
            <span className="font-medium">상태</span>
            <select
              value={choice.state}
              onChange={(e) => changeChoice({ state: e.target.value as HistoryChoice['state'] })}
              className="w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 text-sm text-slate-200 focus:border-indigo-500 focus:outline-none"
            >
              <option value="ALL">전체 상태</option>
              {RUN_STATES.map((st) => (
                <option key={st.value} value={st.value}>
                  {st.label} ({st.value})
                </option>
              ))}
            </select>
          </label>

          <label className="space-y-1 text-xs text-slate-400">
            <span className="font-medium">기간</span>
            <select
              value={choice.period}
              onChange={(e) => changeChoice({ period: e.target.value as PeriodFilter })}
              className="w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 text-sm text-slate-200 focus:border-indigo-500 focus:outline-none"
            >
              {PERIOD_OPTIONS.map((opt) => (
                <option key={opt.value} value={opt.value}>
                  {opt.label}
                </option>
              ))}
            </select>
          </label>

          <label className="space-y-1 text-xs text-slate-400">
            <span className="font-medium">실행자 (현재 페이지)</span>
            <select
              value={requestedByFilter}
              onChange={(e) => setRequestedByFilter(e.target.value)}
              className="w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 text-sm text-slate-200 focus:border-indigo-500 focus:outline-none"
            >
              <option value="ALL">전체 실행자</option>
              {availableRequesters.map((requester) => (
                <option key={requester} value={requester}>
                  {requester}
                </option>
              ))}
            </select>
          </label>

          <label className="space-y-1 text-xs text-slate-400">
            <span className="font-medium">녹화 여부 (현재 페이지)</span>
            <select
              value={recordingFilter}
              onChange={(e) => setRecordingFilter(e.target.value as RecordingFilter)}
              className="w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 text-sm text-slate-200 focus:border-indigo-500 focus:outline-none"
            >
              {RECORDING_OPTIONS.map((opt) => (
                <option key={opt.value} value={opt.value}>
                  {opt.label}
                </option>
              ))}
            </select>
          </label>

          <label className="space-y-1 text-xs text-slate-400">
            <span className="flex items-center gap-1 font-medium">
              <ArrowUpDown className="h-3.5 w-3.5" />
              정렬 (현재 페이지)
            </span>
            <select
              value={sortBy}
              onChange={(e) => setSortBy(e.target.value as SortKey)}
              className="w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 text-sm text-slate-200 focus:border-indigo-500 focus:outline-none"
            >
              {SORT_OPTIONS.map((opt) => (
                <option key={opt.value} value={opt.value}>
                  {opt.label}
                </option>
              ))}
            </select>
          </label>

          <div className="flex items-end">
            <button
              type="button"
              onClick={handleResetFilters}
              className="inline-flex w-full items-center justify-center gap-1.5 rounded-lg border border-slate-700 bg-slate-900 px-3 py-2 text-sm font-medium text-slate-300 transition hover:border-slate-600 hover:text-white"
            >
              <RotateCcw className="h-3.5 w-3.5" />
              필터 초기화
            </button>
          </div>
        </div>
      </section>

      {/* Compare Selection Bar */}
      <section className="rounded-xl border border-slate-800 bg-slate-900/70 p-4">
        <div className="flex flex-col justify-between gap-3 sm:flex-row sm:items-center">
          <div className="flex flex-wrap items-center gap-3">
            <span className="text-sm font-medium text-slate-200">
              비교 선택{' '}
              <span className="font-mono text-indigo-300">
                {selectedIds.length} / {MAX_COMPARE_RUNS}
              </span>
            </span>
            <span className="text-xs text-slate-400">
              {selectedIds.length < 2
                ? '같은 시나리오의 실험을 2~4개 선택하세요.'
                : selectedIds.length === MAX_COMPARE_RUNS
                  ? '최대 4개까지 선택되었습니다.'
                  : '비교 준비 완료'}
            </span>
          </div>

          <div className="flex items-center gap-2">
            {selectedIds.length > 0 && (
              <button
                type="button"
                onClick={() => setSelectedRuns([])}
                className="rounded-lg border border-slate-700 px-3 py-2 text-xs font-medium text-slate-300 transition hover:border-slate-600 hover:text-white"
              >
                선택 해제
              </button>
            )}
            <button
              type="button"
              disabled={!canCompare}
              onClick={handleCompare}
              className={`inline-flex items-center gap-2 rounded-lg px-4 py-2 text-sm font-medium transition ${
                canCompare
                  ? 'bg-indigo-500 text-white hover:bg-indigo-400'
                  : 'cursor-not-allowed bg-slate-800 text-slate-500'
              }`}
            >
              <GitCompareArrows className="h-4 w-4" />
              선택한 실험 비교
            </button>
          </div>
        </div>

        {isMixed && (
          <div
            role="alert"
            className="mt-3 flex items-center gap-2 rounded-lg border border-amber-500/30 bg-amber-500/10 px-3 py-2 text-xs text-amber-200"
          >
            <AlertTriangle className="h-4 w-4 shrink-0 text-amber-400" />
            <span>
              서로 다른 시나리오(
              <span className="font-mono">
                {Array.from(new Set(selectedRuns.map((run) => run.scenarioId))).join(', ')}
              </span>
              )가 함께 선택되었습니다. 같은 시나리오의 실험만 비교할 수 있습니다.
            </span>
          </div>
        )}
      </section>

      {/* Runs Table */}
      <section
        aria-busy={fetching}
        className={`overflow-x-auto rounded-xl border border-slate-800 bg-slate-900/60 transition-opacity ${
          fetching ? 'opacity-50' : ''
        }`}
      >
        {failed ? (
          <div role="alert" className="space-y-3 p-10 text-center text-sm text-slate-300">
            <p>
              {fetching
                ? '실행 이력을 다시 불러오는 중입니다.'
                : '실행 이력을 불러오지 못했습니다.'}
            </p>
            <button
              type="button"
              aria-disabled={fetching}
              onClick={() => {
                if (!fetching) setReloadCount((count) => count + 1);
              }}
              className="rounded-lg border border-slate-700 px-3 py-2 text-xs font-medium text-slate-200 transition hover:border-slate-600 hover:text-white aria-disabled:cursor-not-allowed"
            >
              다시 시도
            </button>
          </div>
        ) : filteredRuns.length === 0 ? (
          <div className="p-10 text-center text-sm text-slate-400">
            {runs.length === 0
              ? '조건에 맞는 실행 이력이 없습니다.'
              : '이 페이지에는 고른 실행자 · 녹화 조건에 맞는 실험이 없습니다.'}
          </div>
        ) : (
          <table className="w-full min-w-[820px] border-collapse text-left text-sm">
            <thead>
              <tr className="border-b border-slate-800 text-xs font-medium text-slate-400">
                <th className="w-12 px-4 py-3 text-center">비교</th>
                <th className="px-4 py-3">상태</th>
                <th className="px-4 py-3">시나리오 / 전략</th>
                <th className="px-4 py-3 text-right">성공 TPS</th>
                <th className="px-4 py-3 text-right">지연 p99</th>
                <th className="px-4 py-3 text-right">에러율</th>
                <th className="px-4 py-3">실행자</th>
                <th className="px-4 py-3 text-right">요청 시각</th>
                <th className="px-4 py-3 text-right">상세</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-800/70">
              {batchGroups.flatMap((group) => {
                const isExpanded = expandedBatches.has(group.batchId);
                const rowsToRender = group.isBatch
                  ? isExpanded
                    ? [group.runs[0], ...group.runs.slice(1)]
                    : [group.runs[0]]
                  : group.runs;

                return rowsToRender.map((run, idx) => {
                  const isChildRow = group.isBatch && idx > 0;
                  const isSelected = selectedIds.includes(run.runId);
                  const disableCheckbox = !isSelected && selectedIds.length >= MAX_COMPARE_RUNS;
                  const isLive =
                    run.state === 'QUEUED' ||
                    run.state === 'PREPARING' ||
                    run.state === 'RUNNING' ||
                    run.state === 'VERIFYING';
                  const isRecorded = Boolean(recordings[run.runId]?.recorded);

                  return (
                    <tr
                      key={run.runId}
                      className={`transition hover:bg-slate-800/40 ${
                        isSelected ? 'bg-indigo-500/10' : ''
                      } ${isChildRow ? 'bg-slate-950/50' : ''}`}
                    >
                      <td className="px-4 py-3 text-center">
                        <input
                          type="checkbox"
                          checked={isSelected}
                          disabled={disableCheckbox}
                          onChange={() => setSelectedRuns((prev) => toggleSelected(prev, run))}
                          aria-label={`${run.scenarioId} ${run.strategy.strategyId} 선택`}
                          className="h-4 w-4 cursor-pointer rounded border-slate-600 bg-slate-900 text-indigo-500 focus:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-40"
                        />
                      </td>
                      <td className="px-4 py-3">
                        <div className="flex items-center gap-2">
                          <RunStateBadge state={run.state} />
                          {run.state === 'QUEUED' && run.queuePosition !== undefined && (
                            <span className="text-xs text-slate-500">#{run.queuePosition}</span>
                          )}
                        </div>
                      </td>
                      <td className={`px-4 py-3 ${isChildRow ? 'pl-8' : ''}`}>
                        <div className="flex flex-wrap items-center gap-2">
                          {group.isBatch && idx === 0 && (
                            <button
                              type="button"
                              onClick={() => toggleBatchExpand(group.batchId)}
                              className="inline-flex items-center gap-1 rounded border border-indigo-500/30 bg-indigo-500/10 px-1.5 py-0.5 text-[11px] font-medium text-indigo-300 transition hover:bg-indigo-500/20"
                            >
                              {isExpanded ? (
                                <ChevronDown className="h-3 w-3" />
                              ) : (
                                <ChevronRight className="h-3 w-3" />
                              )}
                              반복 {group.runs.length}회
                            </button>
                          )}
                          {isChildRow && (
                            <span className="font-mono text-xs text-slate-500">
                              #{(run.batchIndex ?? idx) + 1}
                            </span>
                          )}
                          <Link
                            to={isLive ? `/runs/${run.runId}/monitor` : `/runs/${run.runId}`}
                            className="group inline-flex items-center gap-2"
                          >
                            <span className="font-medium text-slate-100 group-hover:text-indigo-300">
                              {scenarioNameMap.get(run.scenarioId) ?? run.scenarioId}
                            </span>
                            <span className="rounded bg-slate-800 px-1.5 py-0.5 font-mono text-xs text-slate-400">
                              {run.strategy.strategyId}
                            </span>
                          </Link>
                          {isRecorded && (
                            <span className="inline-flex items-center gap-1 rounded border border-amber-500/30 bg-amber-500/10 px-1.5 py-0.5 text-[11px] text-amber-300">
                              <Film className="h-3 w-3" />
                              녹화
                            </span>
                          )}
                        </div>
                      </td>
                      <td className="px-4 py-3 text-right font-mono tabular-nums text-slate-200">
                        {formatNumber(run.summary?.avgSuccessTps)}
                      </td>
                      <td className="px-4 py-3 text-right font-mono tabular-nums text-slate-200">
                        {run.summary?.latencyMillis?.p99 !== undefined
                          ? `${run.summary.latencyMillis.p99} ms`
                          : '-'}
                      </td>
                      <td className="px-4 py-3 text-right font-mono tabular-nums text-slate-200">
                        {formatPercent(run.summary?.errorRate)}
                      </td>
                      <td className="px-4 py-3 text-slate-400">{run.requestedBy}</td>
                      <td className="px-4 py-3 text-right text-xs tabular-nums text-slate-400">
                        {formatTime(run.createdAt)}
                      </td>
                      <td className="px-4 py-3 text-right">
                        <Link
                          to={`/runs/${run.runId}`}
                          className="text-xs font-medium text-indigo-400 transition hover:text-indigo-300"
                        >
                          결과 보기
                        </Link>
                      </td>
                    </tr>
                  );
                });
              })}
            </tbody>
          </table>
        )}
      </section>

      {/* Pagination */}
      {!failed && (
        <section className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-slate-800 bg-slate-900/60 px-4 py-3 text-xs text-slate-400">
          <span>
            총 <span className="font-mono text-slate-200">{total}</span>건 중{' '}
            <span className="font-mono text-slate-200">
              {rangeStart}~{rangeEnd}
            </span>
            표시 (페이지 {shownPage + 1} / {totalPages})
          </span>
          <div className="flex items-center gap-2">
            <button
              type="button"
              disabled={fetching || page <= 0}
              onClick={() => changePage(page - 1)}
              className="inline-flex items-center gap-1 rounded-lg border border-slate-700 px-3 py-1.5 font-medium text-slate-200 transition hover:border-slate-600 disabled:cursor-not-allowed disabled:opacity-40"
            >
              <ChevronLeft className="h-3.5 w-3.5" />
              이전
            </button>
            <button
              type="button"
              disabled={fetching || page + 1 >= totalPages}
              onClick={() => changePage(page + 1)}
              className="inline-flex items-center gap-1 rounded-lg border border-slate-700 px-3 py-1.5 font-medium text-slate-200 transition hover:border-slate-600 disabled:cursor-not-allowed disabled:opacity-40"
            >
              다음
              <ChevronRight className="h-3.5 w-3.5" />
            </button>
          </div>
        </section>
      )}
    </div>
  );
}
