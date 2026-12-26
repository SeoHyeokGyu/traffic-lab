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
import { useEffect, useMemo, useState } from 'react';
import { Link, useNavigate } from 'react-router';
import { apiClient, type RecordingMeta } from '../api/client';
import type { RunState, RunSummary, ScenarioSummary } from '../api/contract';
import { RunStateBadge } from '../components/RunStateBadge';
import {
  groupRunsByBatch,
  matchesPeriod,
  type PeriodFilter,
  type RecordingFilter,
} from '../lib/runHistoryHelpers';

type SortKey = 'latest' | 'successTps' | 'latencyP99' | 'errorRate';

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
  const [runs, setRuns] = useState<RunSummary[]>([]);
  const [scenarios, setScenarios] = useState<ScenarioSummary[]>([]);
  const [recordings, setRecordings] = useState<Record<string, RecordingMeta>>({});
  const [page, setPage] = useState(0);
  const [pageSize, setPageSize] = useState(20);
  const [total, setTotal] = useState(0);
  const [loading, setLoading] = useState(true);

  const [scenarioFilter, setScenarioFilter] = useState<string>('ALL');
  const [strategyFilter, setStrategyFilter] = useState<string>('ALL');
  const [stateFilter, setStateFilter] = useState<string>('ALL');
  const [periodFilter, setPeriodFilter] = useState<PeriodFilter>('ALL');
  const [requestedByFilter, setRequestedByFilter] = useState<string>('ALL');
  const [recordingFilter, setRecordingFilter] = useState<RecordingFilter>('ALL');
  const [sortBy, setSortBy] = useState<SortKey>('latest');
  const [selectedIds, setSelectedIds] = useState<string[]>([]);
  const [expandedBatches, setExpandedBatches] = useState<Set<string>>(() => new Set());

  useEffect(() => {
    let cancelled = false;
    async function load() {
      setLoading(true);
      const [runPage, scenarioList, recordingMap] = await Promise.all([
        apiClient.listRuns(page),
        apiClient.listScenarios(),
        apiClient.getRecordingMap(),
      ]);
      if (cancelled) return;
      setRuns(runPage.items);
      setPageSize(runPage.size || 20);
      setTotal(runPage.total);
      setScenarios(scenarioList);
      setRecordings(recordingMap);
      setLoading(false);
    }
    void load();
    return () => {
      cancelled = true;
    };
  }, [page]);

  const scenarioNameMap = useMemo(
    () => new Map(scenarios.map((s) => [s.scenarioId, s.name])),
    [scenarios],
  );

  const availableStrategies = useMemo(() => {
    const scoped =
      scenarioFilter === 'ALL' ? runs : runs.filter((run) => run.scenarioId === scenarioFilter);
    return Array.from(new Set(scoped.map((run) => run.strategy.strategyId))).sort();
  }, [runs, scenarioFilter]);

  const availableRequesters = useMemo(
    () => Array.from(new Set(runs.map((run) => run.requestedBy))).sort(),
    [runs],
  );

  const filteredRuns = useMemo(() => {
    const result = runs.filter((run) => {
      if (scenarioFilter !== 'ALL' && run.scenarioId !== scenarioFilter) return false;
      if (strategyFilter !== 'ALL' && run.strategy.strategyId !== strategyFilter) return false;
      if (stateFilter !== 'ALL' && run.state !== stateFilter) return false;
      if (!matchesPeriod(run.createdAt, periodFilter)) return false;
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
  }, [
    runs,
    scenarioFilter,
    strategyFilter,
    stateFilter,
    periodFilter,
    requestedByFilter,
    recordingFilter,
    recordings,
    sortBy,
  ]);

  const batchGroups = useMemo(() => groupRunsByBatch(filteredRuns), [filteredRuns]);

  const selectedRuns = useMemo(() => {
    const idSet = new Set(selectedIds);
    return runs.filter((run) => idSet.has(run.runId));
  }, [runs, selectedIds]);

  const selectedScenarioIds = useMemo(
    () => Array.from(new Set(selectedRuns.map((run) => run.scenarioId))),
    [selectedRuns],
  );

  const hasMixedScenarios = selectedScenarioIds.length > 1;
  const canCompare = selectedIds.length >= 2 && selectedIds.length <= 4 && !hasMixedScenarios;

  function toggleSelect(runId: string) {
    setSelectedIds((prev) => {
      if (prev.includes(runId)) {
        return prev.filter((id) => id !== runId);
      }
      if (prev.length >= 4) {
        return prev;
      }
      return [...prev, runId];
    });
  }

  function handleScenarioFilterChange(nextScenario: string) {
    setScenarioFilter(nextScenario);
    setStrategyFilter('ALL');
  }

  function handleResetFilters() {
    setScenarioFilter('ALL');
    setStrategyFilter('ALL');
    setStateFilter('ALL');
    setPeriodFilter('ALL');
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

  const totalPages = Math.max(1, Math.ceil(total / pageSize));
  const rangeStart = total === 0 ? 0 : page * pageSize + 1;
  const rangeEnd = Math.min(total, page * pageSize + runs.length);

  function handleCompare() {
    if (!canCompare) return;
    void navigate(`/compare?ids=${selectedIds.join(',')}`);
  }

  if (loading) {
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
            전체 실험 결과를 필터링·정렬하고, 같은 시나리오의 실험 2~4개를 선택해 나란히 비교할 수
            있습니다.
          </p>
        </div>

        <div className="text-right text-xs text-slate-400">
          전체 <span className="font-mono text-sm font-semibold text-white">{total}</span>건 · 현재
          페이지 표시{' '}
          <span className="font-mono text-sm font-semibold text-indigo-300">
            {filteredRuns.length}
          </span>
          건
        </div>
      </section>

      {/* Filters & Sort */}
      <section className="rounded-xl border border-slate-800 bg-slate-900/60 p-4">
        <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
          <label className="space-y-1 text-xs text-slate-400">
            <span className="flex items-center gap-1 font-medium">
              <Filter className="h-3.5 w-3.5" />
              시나리오
            </span>
            <select
              value={scenarioFilter}
              onChange={(e) => handleScenarioFilterChange(e.target.value)}
              className="w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 text-sm text-slate-200 focus:border-indigo-500 focus:outline-none"
            >
              <option value="ALL">전체 시나리오</option>
              {scenarios.map((scenario) => (
                <option key={scenario.scenarioId} value={scenario.scenarioId}>
                  {scenario.name} ({scenario.scenarioId})
                </option>
              ))}
            </select>
          </label>

          <label className="space-y-1 text-xs text-slate-400">
            <span className="font-medium">전략</span>
            <select
              value={strategyFilter}
              onChange={(e) => setStrategyFilter(e.target.value)}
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
              value={stateFilter}
              onChange={(e) => setStateFilter(e.target.value)}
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
              value={periodFilter}
              onChange={(e) => setPeriodFilter(e.target.value as PeriodFilter)}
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
            <span className="font-medium">실행자</span>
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
            <span className="font-medium">녹화 여부</span>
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
              정렬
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
              비교 선택 <span className="font-mono text-indigo-300">{selectedIds.length} / 4</span>
            </span>
            <span className="text-xs text-slate-400">
              {selectedIds.length < 2
                ? '같은 시나리오의 실험을 2~4개 선택하세요.'
                : selectedIds.length === 4
                  ? '최대 4개까지 선택되었습니다.'
                  : '비교 준비 완료'}
            </span>
          </div>

          <div className="flex items-center gap-2">
            {selectedIds.length > 0 && (
              <button
                type="button"
                onClick={() => setSelectedIds([])}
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

        {hasMixedScenarios && (
          <div
            role="alert"
            className="mt-3 flex items-center gap-2 rounded-lg border border-amber-500/30 bg-amber-500/10 px-3 py-2 text-xs text-amber-200"
          >
            <AlertTriangle className="h-4 w-4 shrink-0 text-amber-400" />
            <span>
              서로 다른 시나리오(
              <span className="font-mono">{selectedScenarioIds.join(', ')}</span>)가 함께
              선택되었습니다. 같은 시나리오의 실험만 비교할 수 있습니다.
            </span>
          </div>
        )}
      </section>

      {/* Runs Table */}
      <section className="overflow-x-auto rounded-xl border border-slate-800 bg-slate-900/60">
        {filteredRuns.length === 0 ? (
          <div className="p-10 text-center text-sm text-slate-400">
            조건에 맞는 실행 이력이 없습니다.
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
                  const disableCheckbox = !isSelected && selectedIds.length >= 4;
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
                          onChange={() => toggleSelect(run.runId)}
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
      <section className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-slate-800 bg-slate-900/60 px-4 py-3 text-xs text-slate-400">
        <span>
          총 <span className="font-mono text-slate-200">{total}</span>건 중{' '}
          <span className="font-mono text-slate-200">
            {rangeStart}~{rangeEnd}
          </span>
          표시 (페이지 {page + 1} / {totalPages})
        </span>
        <div className="flex items-center gap-2">
          <button
            type="button"
            disabled={page <= 0}
            onClick={() => setPage((p) => Math.max(0, p - 1))}
            className="inline-flex items-center gap-1 rounded-lg border border-slate-700 px-3 py-1.5 font-medium text-slate-200 transition hover:border-slate-600 disabled:cursor-not-allowed disabled:opacity-40"
          >
            <ChevronLeft className="h-3.5 w-3.5" />
            이전
          </button>
          <button
            type="button"
            disabled={page + 1 >= totalPages}
            onClick={() => setPage((p) => p + 1)}
            className="inline-flex items-center gap-1 rounded-lg border border-slate-700 px-3 py-1.5 font-medium text-slate-200 transition hover:border-slate-600 disabled:cursor-not-allowed disabled:opacity-40"
          >
            다음
            <ChevronRight className="h-3.5 w-3.5" />
          </button>
        </div>
      </section>
    </div>
  );
}
