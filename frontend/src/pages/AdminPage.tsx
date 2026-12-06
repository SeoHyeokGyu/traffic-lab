import {
  AlertTriangle,
  Eye,
  EyeOff,
  Film,
  Gauge,
  Power,
  ShieldAlert,
  ShieldCheck,
  Star,
  Trash2,
  X,
} from 'lucide-react';
import { useCallback, useEffect, useState } from 'react';
import { Link } from 'react-router';
import { apiClient, type RecordingMeta, type SafetyHistoryEvent } from '../api/client';
import type { KillSwitch, RunSummary } from '../api/contract';
import { RunStateBadge } from '../components/RunStateBadge';
import { COMMON_LIMITS } from '../lib/runValidation';

const EXECUTION_LIMIT_CARDS = [
  {
    label: '초당 요청 수 (RPS)',
    value: `${COMMON_LIMITS.requestsPerSecond.min} ~ ${COMMON_LIMITS.requestsPerSecond.max.toLocaleString('ko-KR')}`,
    note: '초당 요청 수 고정 모드',
  },
  {
    label: '가상 사용자 수 (VU)',
    value: `${COMMON_LIMITS.virtualUsers.min} ~ ${COMMON_LIMITS.virtualUsers.max.toLocaleString('ko-KR')}명`,
    note: '기준 측정 전 임시 상한',
  },
  {
    label: '증가 / 지속 시간',
    value: `${COMMON_LIMITS.rampSeconds.max}초 / ${COMMON_LIMITS.holdSeconds.max}초`,
    note: `지속 최소 ${COMMON_LIMITS.holdSeconds.min}초`,
  },
  {
    label: '반복 횟수 / 대기열 / 일 상한',
    value: `${COMMON_LIMITS.repeat.max}회 · 대기 3건 · 일 30회`,
    note: '실행자 1명 기준',
  },
  {
    label: '자동 중단 임계치',
    value: '호스트 메모리 ≥ 90%',
    note: '3초 연속 초과 시 ABORTED',
  },
];

function formatDateTime(iso?: string): string {
  if (!iso) return '-';
  return new Date(iso).toLocaleString('ko-KR', {
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
  });
}

export function AdminPage() {
  const [killSwitch, setKillSwitch] = useState<KillSwitch>({ engaged: false });
  const [safetyHistory, setSafetyHistory] = useState<SafetyHistoryEvent[]>([]);
  const [runs, setRuns] = useState<RunSummary[]>([]);
  const [recordings, setRecordings] = useState<Record<string, RecordingMeta>>({});
  const [loading, setLoading] = useState(true);
  const [errorMessage, setErrorMessage] = useState<string | null>(null);

  // 이중 확인 모달 상태
  const [killModalMode, setKillModalMode] = useState<'engage' | 'release' | null>(null);
  const [deleteTargetRun, setDeleteTargetRun] = useState<RunSummary | null>(null);
  const [processing, setProcessing] = useState(false);

  const loadAll = useCallback(async () => {
    const [ks, history, runPage, recMap] = await Promise.all([
      apiClient.getKillSwitch(),
      apiClient.listSafetyHistory(),
      apiClient.listRuns(0),
      apiClient.getRecordingMap(),
    ]);
    setKillSwitch(ks);
    setSafetyHistory(history);
    setRuns(runPage.items);
    setRecordings(recMap);
    setLoading(false);
  }, []);

  useEffect(() => {
    void loadAll();
  }, [loadAll]);

  const activeOrQueuedCount = runs.filter(
    (r) =>
      r.state === 'QUEUED' ||
      r.state === 'PREPARING' ||
      r.state === 'RUNNING' ||
      r.state === 'VERIFYING',
  ).length;

  async function handleConfirmKillSwitch() {
    if (!killModalMode || processing) return;
    setProcessing(true);
    setErrorMessage(null);
    try {
      if (killModalMode === 'engage') {
        await apiClient.engageKillSwitch();
      } else {
        await apiClient.releaseKillSwitch();
      }
      await loadAll();
      setKillModalMode(null);
    } catch (err) {
      setErrorMessage(err instanceof Error ? err.message : '킬 스위치 처리에 실패했습니다.');
    } finally {
      setProcessing(false);
    }
  }

  async function handleRecordingPatch(runId: string, patch: Partial<RecordingMeta>) {
    setErrorMessage(null);
    try {
      const updated = await apiClient.updateRecording(runId, patch);
      setRecordings(updated);
    } catch (err) {
      setErrorMessage(err instanceof Error ? err.message : '녹화 설정 변경에 실패했습니다.');
    }
  }

  async function handleConfirmDelete() {
    if (!deleteTargetRun || processing) return;
    setProcessing(true);
    setErrorMessage(null);
    try {
      await apiClient.deleteRun(deleteTargetRun.runId);
      await loadAll();
      setDeleteTargetRun(null);
    } catch (err) {
      setErrorMessage(err instanceof Error ? err.message : '실험 삭제에 실패했습니다.');
    } finally {
      setProcessing(false);
    }
  }

  if (loading) {
    return (
      <div className="mx-auto max-w-6xl space-y-6">
        <div className="h-24 animate-pulse rounded-2xl bg-slate-900" />
        <div className="h-56 animate-pulse rounded-xl bg-slate-900" />
      </div>
    );
  }

  return (
    <div className="mx-auto max-w-6xl space-y-8">
      <section className="flex flex-col justify-between gap-4 sm:flex-row sm:items-end">
        <div>
          <span className="inline-flex items-center rounded-md border border-indigo-500/30 bg-indigo-500/10 px-2 py-0.5 font-mono text-xs text-indigo-300">
            S-10 · ADMIN
          </span>
          <h1 className="mt-2 text-2xl font-semibold tracking-tight text-white">관리자</h1>
          <p className="mt-1 text-sm text-slate-400">
            킬 스위치 제어, 실행 상한 현황, 녹화 지정·공개 설정 및 결과 삭제를 관리합니다.
          </p>
        </div>
      </section>

      {errorMessage && (
        <div className="flex items-center justify-between gap-3 rounded-xl border border-rose-500/40 bg-rose-500/10 px-4 py-3 text-sm text-rose-300">
          <div className="flex items-center gap-2">
            <AlertTriangle className="h-4 w-4 shrink-0" />
            <span>{errorMessage}</span>
          </div>
          <button
            type="button"
            onClick={() => setErrorMessage(null)}
            aria-label="오류 닫기"
            className="text-rose-300 hover:text-rose-200"
          >
            <X className="h-4 w-4" />
          </button>
        </div>
      )}

      {/* 1. 킬 스위치 */}
      <section className="rounded-xl border border-slate-800 bg-slate-900/60 p-6">
        <div className="flex flex-col justify-between gap-4 sm:flex-row sm:items-center">
          <div className="flex items-start gap-3">
            <div
              className={`mt-0.5 flex h-10 w-10 shrink-0 items-center justify-center rounded-xl border ${
                killSwitch.engaged
                  ? 'border-rose-500/40 bg-rose-500/15 text-rose-400'
                  : 'border-emerald-500/30 bg-emerald-500/10 text-emerald-400'
              }`}
            >
              {killSwitch.engaged ? (
                <ShieldAlert className="h-5 w-5" />
              ) : (
                <ShieldCheck className="h-5 w-5" />
              )}
            </div>
            <div>
              <div className="flex items-center gap-2">
                <h2 className="text-base font-semibold text-white">킬 스위치 (전체 강제 중단)</h2>
                <span
                  className={`rounded-full border px-2.5 py-0.5 text-xs font-medium ${
                    killSwitch.engaged
                      ? 'border-rose-500/40 bg-rose-500/15 text-rose-300'
                      : 'border-emerald-500/30 bg-emerald-500/10 text-emerald-300'
                  }`}
                >
                  {killSwitch.engaged ? '활성화됨 (신규 실행 차단)' : '정상 운영 중'}
                </span>
              </div>
              <p className="mt-1 text-xs leading-relaxed text-slate-400">
                활성화하면 끝나지 않은 모든 실험(대기·준비·실행·검증)을 즉시 중단하고 장애 조건을
                해제합니다. 다시 열기 전까지 새 실험 요청은 거절됩니다.
              </p>
              {killSwitch.engaged && (
                <p className="mt-1.5 text-xs text-rose-300">
                  활성화 시각: {formatDateTime(killSwitch.engagedAt)} (실행자:{' '}
                  {killSwitch.engagedBy ?? 'admin'})
                </p>
              )}
            </div>
          </div>

          {killSwitch.engaged ? (
            <button
              type="button"
              onClick={() => setKillModalMode('release')}
              className="inline-flex shrink-0 items-center justify-center gap-2 rounded-lg bg-emerald-600 px-4 py-2.5 text-sm font-medium text-white transition hover:bg-emerald-500"
            >
              <Power className="h-4 w-4" />킬 스위치 해제 (다시 열기)
            </button>
          ) : (
            <button
              type="button"
              onClick={() => setKillModalMode('engage')}
              className="inline-flex shrink-0 items-center justify-center gap-2 rounded-lg bg-rose-600 px-4 py-2.5 text-sm font-medium text-white transition hover:bg-rose-500"
            >
              <ShieldAlert className="h-4 w-4" />킬 스위치 켜기
              {activeOrQueuedCount > 0 ? ` (${activeOrQueuedCount}건 중단)` : ''}
            </button>
          )}
        </div>

        <div className="mt-6 border-t border-slate-800/80 pt-4">
          <h3 className="text-xs font-semibold uppercase tracking-wider text-slate-400">
            자동 중단 · 킬 스위치 이력
          </h3>
          {safetyHistory.length === 0 ? (
            <p className="mt-2 text-xs text-slate-500">기록된 안전장치 이력이 없습니다.</p>
          ) : (
            <ul className="mt-3 divide-y divide-slate-800/60">
              {safetyHistory.map((item) => (
                <li
                  key={item.id}
                  className="flex flex-wrap items-center justify-between gap-2 py-2.5 text-xs"
                >
                  <div className="flex items-center gap-2.5">
                    <span
                      className={`rounded px-1.5 py-0.5 font-mono text-[10px] font-medium ${
                        item.kind === 'KILL_SWITCH_RELEASED'
                          ? 'bg-emerald-500/15 text-emerald-300'
                          : 'bg-rose-500/15 text-rose-300'
                      }`}
                    >
                      {item.kind}
                    </span>
                    <span className="text-slate-200">{item.detail}</span>
                  </div>
                  <span className="font-mono tabular-nums text-slate-400">
                    {item.actor} · {formatDateTime(item.at)}
                  </span>
                </li>
              ))}
            </ul>
          )}
        </div>
      </section>

      {/* 2. 실행 상한 현황 (읽기 전용) */}
      <section className="space-y-4">
        <div className="flex items-center justify-between">
          <div className="flex items-center gap-2">
            <Gauge className="h-4 w-4 text-indigo-400" />
            <h2 className="text-lg font-semibold text-white">실행 상한 현황</h2>
          </div>
          <span className="text-xs text-slate-400">읽기 전용 · 변경은 Config Server 설정 사용</span>
        </div>

        <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-5">
          {EXECUTION_LIMIT_CARDS.map((card) => (
            <div
              key={card.label}
              className="rounded-xl border border-slate-800 bg-slate-900/60 p-4"
            >
              <p className="text-xs text-slate-400">{card.label}</p>
              <p className="mt-2 font-mono text-sm font-semibold tabular-nums text-white">
                {card.value}
              </p>
              <p className="mt-1 text-[11px] text-slate-500">{card.note}</p>
            </div>
          ))}
        </div>
      </section>

      {/* 3. 녹화 관리 및 결과 삭제 */}
      <section className="space-y-4">
        <div className="flex flex-col justify-between gap-2 sm:flex-row sm:items-end">
          <div>
            <div className="flex items-center gap-2">
              <Film className="h-4 w-4 text-indigo-400" />
              <h2 className="text-lg font-semibold text-white">녹화 관리 및 결과 삭제</h2>
            </div>
            <p className="mt-1 text-xs text-slate-400">
              완료(COMPLETED)된 실험만 녹화로 지정할 수 있으며, 녹화로 지정된 실험은 지정 해제
              후에만 삭제할 수 있습니다.
            </p>
          </div>
        </div>

        <div className="overflow-x-auto rounded-xl border border-slate-800 bg-slate-900/60">
          <table className="w-full min-w-[780px] border-collapse text-left text-sm">
            <thead>
              <tr className="border-b border-slate-800 text-xs font-medium text-slate-400">
                <th className="px-4 py-3">상태</th>
                <th className="px-4 py-3">시나리오 / 전략</th>
                <th className="px-4 py-3">요청 시각</th>
                <th className="px-4 py-3 text-center">녹화 지정</th>
                <th className="px-4 py-3 text-center">공개 여부</th>
                <th className="px-4 py-3 text-center">대표 녹화</th>
                <th className="px-4 py-3 text-right">삭제</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-800/70">
              {runs.map((run) => {
                const isCompleted = run.state === 'COMPLETED';
                const rec: RecordingMeta = recordings[run.runId] ?? {
                  recorded: false,
                  isPublic: false,
                  featured: false,
                };
                const canDelete = !rec.recorded;

                return (
                  <tr key={run.runId} className="transition hover:bg-slate-800/40">
                    <td className="px-4 py-3">
                      <RunStateBadge state={run.state} />
                    </td>
                    <td className="px-4 py-3">
                      <Link
                        to={`/runs/${run.runId}`}
                        className="font-medium text-slate-100 hover:text-indigo-300"
                      >
                        {run.scenarioId}
                      </Link>
                      <span className="ml-2 rounded bg-slate-800 px-1.5 py-0.5 font-mono text-xs text-slate-400">
                        {run.strategy.strategyId}
                      </span>
                    </td>
                    <td className="px-4 py-3 text-xs tabular-nums text-slate-400">
                      {formatDateTime(run.createdAt)}
                    </td>
                    <td className="px-4 py-3 text-center">
                      <button
                        type="button"
                        disabled={!isCompleted}
                        onClick={() => handleRecordingPatch(run.runId, { recorded: !rec.recorded })}
                        className={`inline-flex items-center gap-1 rounded-md border px-2.5 py-1 text-xs font-medium transition ${
                          rec.recorded
                            ? 'border-indigo-500/40 bg-indigo-500/15 text-indigo-300'
                            : 'border-slate-700 bg-slate-900 text-slate-400 hover:text-slate-200'
                        } disabled:cursor-not-allowed disabled:opacity-35`}
                      >
                        <Film className="h-3.5 w-3.5" />
                        {rec.recorded ? '지정됨' : '지정'}
                      </button>
                    </td>
                    <td className="px-4 py-3 text-center">
                      <button
                        type="button"
                        disabled={!rec.recorded}
                        onClick={() => handleRecordingPatch(run.runId, { isPublic: !rec.isPublic })}
                        className={`inline-flex items-center gap-1 rounded-md border px-2.5 py-1 text-xs font-medium transition ${
                          rec.isPublic
                            ? 'border-emerald-500/40 bg-emerald-500/15 text-emerald-300'
                            : 'border-slate-700 bg-slate-900 text-slate-400 hover:text-slate-200'
                        } disabled:cursor-not-allowed disabled:opacity-35`}
                      >
                        {rec.isPublic ? (
                          <>
                            <Eye className="h-3.5 w-3.5" />
                            공개
                          </>
                        ) : (
                          <>
                            <EyeOff className="h-3.5 w-3.5" />
                            비공개
                          </>
                        )}
                      </button>
                    </td>
                    <td className="px-4 py-3 text-center">
                      <button
                        type="button"
                        disabled={!rec.recorded}
                        onClick={() => handleRecordingPatch(run.runId, { featured: !rec.featured })}
                        aria-label="대표 녹화 토글"
                        className={`inline-flex items-center gap-1 rounded-md border px-2.5 py-1 text-xs font-medium transition ${
                          rec.featured
                            ? 'border-amber-500/40 bg-amber-500/15 text-amber-300'
                            : 'border-slate-700 bg-slate-900 text-slate-400 hover:text-slate-200'
                        } disabled:cursor-not-allowed disabled:opacity-35`}
                      >
                        <Star className={`h-3.5 w-3.5 ${rec.featured ? 'fill-current' : ''}`} />
                        {rec.featured ? '대표' : '일반'}
                      </button>
                    </td>
                    <td className="px-4 py-3 text-right">
                      <button
                        type="button"
                        disabled={!canDelete}
                        onClick={() => setDeleteTargetRun(run)}
                        title={
                          canDelete
                            ? '실험 결과 삭제'
                            : '녹화로 지정된 실험은 지정 해제 후에만 삭제할 수 있습니다.'
                        }
                        className="inline-flex items-center gap-1 rounded-md border border-slate-800 px-2.5 py-1 text-xs font-medium text-rose-400 transition hover:border-rose-500/40 hover:bg-rose-500/10 disabled:cursor-not-allowed disabled:text-slate-600 disabled:hover:border-slate-800 disabled:hover:bg-transparent"
                      >
                        <Trash2 className="h-3.5 w-3.5" />
                        삭제
                      </button>
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      </section>

      {/* 킬 스위치 이중 확인 모달 */}
      {killModalMode && (
        <div
          role="dialog"
          aria-modal="true"
          aria-labelledby="kill-modal-title"
          className="fixed inset-0 z-50 flex items-center justify-center bg-slate-950/75 p-4 backdrop-blur-xs"
        >
          <div className="w-full max-w-md rounded-2xl border border-slate-800 bg-slate-900 p-6 shadow-2xl">
            <h3 id="kill-modal-title" className="text-base font-semibold text-white">
              {killModalMode === 'engage'
                ? '정말 킬 스위치를 켜시겠습니까?'
                : '킬 스위치를 해제하시겠습니까?'}
            </h3>
            <p className="mt-2 text-sm leading-relaxed text-slate-400">
              {killModalMode === 'engage'
                ? `진행 중이거나 대기 중인 실험(${activeOrQueuedCount}건)이 유예 시간 없이 즉시 ABORTED 처리되며, 다시 해제할 때까지 새 실험 요청이 차단됩니다.`
                : '킬 스위치를 해제하면 새 실험 실행 요청을 다시 받을 수 있게 됩니다.'}
            </p>
            <div className="mt-6 flex justify-end gap-2">
              <button
                type="button"
                disabled={processing}
                onClick={() => setKillModalMode(null)}
                className="rounded-lg border border-slate-700 px-4 py-2 text-xs font-medium text-slate-300 transition hover:bg-slate-800"
              >
                취소
              </button>
              <button
                type="button"
                disabled={processing}
                onClick={handleConfirmKillSwitch}
                className={`rounded-lg px-4 py-2 text-xs font-medium text-white transition ${
                  killModalMode === 'engage'
                    ? 'bg-rose-600 hover:bg-rose-500'
                    : 'bg-emerald-600 hover:bg-emerald-500'
                }`}
              >
                {processing
                  ? '처리 중...'
                  : killModalMode === 'engage'
                    ? '확인 · 킬 스위치 켜기'
                    : '확인 · 다시 열기'}
              </button>
            </div>
          </div>
        </div>
      )}

      {/* 결과 삭제 확인 모달 */}
      {deleteTargetRun && (
        <div
          role="dialog"
          aria-modal="true"
          aria-labelledby="delete-modal-title"
          className="fixed inset-0 z-50 flex items-center justify-center bg-slate-950/75 p-4 backdrop-blur-xs"
        >
          <div className="w-full max-w-md rounded-2xl border border-slate-800 bg-slate-900 p-6 shadow-2xl">
            <h3 id="delete-modal-title" className="text-base font-semibold text-white">
              실험 결과를 삭제하시겠습니까?
            </h3>
            <p className="mt-2 text-sm text-slate-400">
              <span className="font-mono text-slate-200">{deleteTargetRun.scenarioId}</span> (
              {deleteTargetRun.strategy.strategyId}) 실행 결과가 목록에서 영구 삭제됩니다.
            </p>
            <div className="mt-6 flex justify-end gap-2">
              <button
                type="button"
                disabled={processing}
                onClick={() => setDeleteTargetRun(null)}
                className="rounded-lg border border-slate-700 px-4 py-2 text-xs font-medium text-slate-300 transition hover:bg-slate-800"
              >
                취소
              </button>
              <button
                type="button"
                disabled={processing}
                onClick={handleConfirmDelete}
                className="rounded-lg bg-rose-600 px-4 py-2 text-xs font-medium text-white transition hover:bg-rose-500"
              >
                {processing ? '삭제 중...' : '삭제'}
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
