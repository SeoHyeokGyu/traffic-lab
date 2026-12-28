import { AlertTriangle, CheckCircle2, Info, Loader2, Play, Sparkles } from 'lucide-react';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useLocation, useNavigate, useParams } from 'react-router';
import { apiClient } from '../api/client';
import type {
  CreateRunsRequest,
  RunDetail,
  ScenarioDetail,
  ScenarioSummary,
} from '../api/contract';
import { type FaultCondition, FaultConditionsEditor } from '../components/FaultConditionsEditor';
import { SubmitErrorBox } from '../components/SubmitErrorBox';
import {
  getScenarioSettingPresets,
  LOAD_PRESETS,
  type LoadMode,
  type LoadPreset,
  matchesLoadPreset,
  matchesScenarioSettingPreset,
  type ScenarioSettingPreset,
} from '../lib/runPresets';

/** 공통 설정 허용 범위 (기능 명세 §4.1, 기준 측정 전 보수적 상한 적용) */
const COMMON_LIMITS = {
  requestsPerSecond: { min: 10, max: 2000 },
  virtualUsers: { min: 10, max: 1000 },
  rampSeconds: { min: 0, max: 60 },
  holdSeconds: { min: 10, max: 180 },
  thinkTimeMillis: { min: 0, max: 5000 },
  repeat: { min: 1, max: 5 },
} as const;

type LoadShape = 'RAMP_HOLD' | 'DEADLINE_SURGE';

interface ValidationError {
  field: string;
  message: string;
}

interface RerunLocationState {
  rerunFrom?: {
    runId: string;
    strategy: RunDetail['strategy'];
    settings: RunDetail['settings'];
    faults?: FaultCondition[];
  };
}

export function NewRunPage() {
  const { scenarioId = 'ticketing' } = useParams();
  const navigate = useNavigate();
  const location = useLocation();
  const rerunFrom = (location.state as RerunLocationState | null)?.rerunFrom;

  const [scenarios, setScenarios] = useState<ScenarioSummary[]>([]);
  const [detail, setDetail] = useState<ScenarioDetail | null>(null);
  const [initialLoading, setInitialLoading] = useState(true);
  const [switching, setSwitching] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [submitError, setSubmitError] = useState<unknown>(null);

  const scenarioCacheRef = useRef<Map<string, ScenarioDetail>>(new Map());
  const hasLoadedDetailRef = useRef(false);

  // 전략 선택
  const [axisId, setAxisId] = useState('');
  const [strategyId, setStrategyId] = useState('');

  // 공통 부하 설정 (§4.1)
  const [mode, setMode] = useState<LoadMode>('FIXED_RATE');
  const [shape, setShape] = useState<LoadShape>('RAMP_HOLD');
  const [requestsPerSecond, setRequestsPerSecond] = useState(200);
  const [virtualUsers, setVirtualUsers] = useState(300);
  const [rampSeconds, setRampSeconds] = useState(10);
  const [holdSeconds, setHoldSeconds] = useState(60);
  const [thinkTimeMillis, setThinkTimeMillis] = useState(0);
  const [repeat, setRepeat] = useState(1);

  // 시나리오별 설정
  const [scenarioSettings, setScenarioSettings] = useState<Record<string, string | number>>({});

  // 장애 조건 주입 (선택)
  const [faults, setFaults] = useState<FaultCondition[]>([]);

  const applyScenarioDetail = useCallback(
    (current: ScenarioDetail) => {
      const firstAxis = current.manifest.axes[0];
      if (rerunFrom) {
        setAxisId(rerunFrom.strategy.axisId);
        setStrategyId(rerunFrom.strategy.strategyId);
        setMode(rerunFrom.settings.load.mode);
        setShape(rerunFrom.settings.load.shape);
        if (rerunFrom.settings.load.requestsPerSecond !== undefined) {
          setRequestsPerSecond(rerunFrom.settings.load.requestsPerSecond);
        }
        setVirtualUsers(rerunFrom.settings.load.virtualUsers);
        setRampSeconds(rerunFrom.settings.load.rampSeconds);
        setHoldSeconds(rerunFrom.settings.load.holdSeconds);
        setThinkTimeMillis(rerunFrom.settings.load.thinkTimeMillis);

        const restored: Record<string, string | number> = {};
        for (const [k, v] of Object.entries(rerunFrom.settings.settings ?? {})) {
          if (typeof v === 'number' || typeof v === 'string') {
            restored[k] = v;
          }
        }
        setScenarioSettings(restored);
        setFaults(rerunFrom.faults ?? []);
      } else {
        if (firstAxis) {
          setAxisId(firstAxis.id);
          setStrategyId(firstAxis.strategies[0]?.id ?? '');
        }
        setShape(current.manifest.loadShapes[0] ?? 'RAMP_HOLD');

        const defaults: Record<string, string | number> = {};
        for (const item of current.manifest.settings) {
          if (typeof item.defaultValue === 'number' || typeof item.defaultValue === 'string') {
            defaults[item.id] = item.defaultValue;
          }
        }
        setScenarioSettings(defaults);
        setFaults([]);
      }
      setSubmitError(null);
    },
    [rerunFrom],
  );

  // 시나리오 목록은 마운트 시 한 번만 조회한다.
  useEffect(() => {
    let cancelled = false;
    async function loadScenarios() {
      const list = await apiClient.listScenarios();
      if (!cancelled) {
        setScenarios(list);
      }
    }
    void loadScenarios();
    return () => {
      cancelled = true;
    };
  }, []);

  useEffect(() => {
    const cached = scenarioCacheRef.current.get(scenarioId);
    if (cached) {
      hasLoadedDetailRef.current = true;
      setDetail(cached);
      applyScenarioDetail(cached);
      setInitialLoading(false);
      setSwitching(false);
      return;
    }

    let cancelled = false;
    async function loadDetail() {
      if (hasLoadedDetailRef.current) {
        setSwitching(true);
      } else {
        setInitialLoading(true);
      }

      try {
        const current = await apiClient.getScenario(scenarioId);
        if (cancelled) return;
        if (current) {
          scenarioCacheRef.current.set(scenarioId, current);
          hasLoadedDetailRef.current = true;
          setDetail(current);
          applyScenarioDetail(current);
        } else {
          setDetail(null);
        }
      } finally {
        if (!cancelled) {
          setInitialLoading(false);
          setSwitching(false);
        }
      }
    }
    void loadDetail();
    return () => {
      cancelled = true;
    };
  }, [scenarioId, applyScenarioDetail]);

  const selectedAxis = useMemo(
    () => detail?.manifest.axes.find((a) => a.id === axisId) ?? detail?.manifest.axes[0],
    [detail, axisId],
  );

  const selectedStrategy = useMemo(
    () => selectedAxis?.strategies.find((s) => s.id === strategyId),
    [selectedAxis, strategyId],
  );

  const visibleScenarioSettings = useMemo(() => {
    if (!detail) return [];
    return detail.manifest.settings.filter(
      (item) =>
        !item.appliesTo || item.appliesTo.length === 0 || item.appliesTo.includes(strategyId),
    );
  }, [detail, strategyId]);

  const scenarioPresets = useMemo(
    () => getScenarioSettingPresets(detail?.manifest.scenarioId ?? ''),
    [detail],
  );

  const visibleScenarioSettingIds = useMemo(
    () => visibleScenarioSettings.map((item) => item.id),
    [visibleScenarioSettings],
  );

  function applyLoadPreset(preset: LoadPreset) {
    const { values } = preset;
    setMode(values.mode);
    setRequestsPerSecond(values.requestsPerSecond);
    setVirtualUsers(values.virtualUsers);
    setRampSeconds(values.rampSeconds);
    setHoldSeconds(values.holdSeconds);
    setThinkTimeMillis(values.thinkTimeMillis);
    setRepeat(values.repeat);

    if (values.mode === 'FIXED_USERS') {
      setShape('RAMP_HOLD');
    } else if (detail && !detail.manifest.loadShapes.includes(shape)) {
      setShape(detail.manifest.loadShapes[0] ?? 'RAMP_HOLD');
    }
  }

  function applyScenarioPreset(preset: ScenarioSettingPreset) {
    setScenarioSettings((prev) => ({
      ...prev,
      ...preset.values,
    }));
  }

  const errors = useMemo<ValidationError[]>(() => {
    const list: ValidationError[] = [];

    if (mode === 'FIXED_RATE') {
      if (
        Number.isNaN(requestsPerSecond) ||
        requestsPerSecond < COMMON_LIMITS.requestsPerSecond.min ||
        requestsPerSecond > COMMON_LIMITS.requestsPerSecond.max
      ) {
        list.push({
          field: 'requestsPerSecond',
          message: `초당 요청 수는 ${COMMON_LIMITS.requestsPerSecond.min}~${COMMON_LIMITS.requestsPerSecond.max} 범위여야 합니다.`,
        });
      }
    }

    if (mode === 'FIXED_USERS' && shape === 'DEADLINE_SURGE') {
      list.push({
        field: 'shape',
        message: '마감 몰림 모양은 초당 요청 수 고정 방식에서만 선택할 수 있습니다.',
      });
    }

    if (
      Number.isNaN(virtualUsers) ||
      virtualUsers < COMMON_LIMITS.virtualUsers.min ||
      virtualUsers > COMMON_LIMITS.virtualUsers.max
    ) {
      list.push({
        field: 'virtualUsers',
        message: `가상 사용자 수는 ${COMMON_LIMITS.virtualUsers.min}~${COMMON_LIMITS.virtualUsers.max}명 범위여야 합니다.`,
      });
    }

    if (
      Number.isNaN(rampSeconds) ||
      rampSeconds < COMMON_LIMITS.rampSeconds.min ||
      rampSeconds > COMMON_LIMITS.rampSeconds.max
    ) {
      list.push({
        field: 'rampSeconds',
        message: `증가 시간은 ${COMMON_LIMITS.rampSeconds.min}~${COMMON_LIMITS.rampSeconds.max}초 범위여야 합니다.`,
      });
    }

    if (
      Number.isNaN(holdSeconds) ||
      holdSeconds < COMMON_LIMITS.holdSeconds.min ||
      holdSeconds > COMMON_LIMITS.holdSeconds.max
    ) {
      list.push({
        field: 'holdSeconds',
        message: `지속 시간은 ${COMMON_LIMITS.holdSeconds.min}~${COMMON_LIMITS.holdSeconds.max}초 범위여야 합니다.`,
      });
    }

    if (
      Number.isNaN(thinkTimeMillis) ||
      thinkTimeMillis < COMMON_LIMITS.thinkTimeMillis.min ||
      thinkTimeMillis > COMMON_LIMITS.thinkTimeMillis.max
    ) {
      list.push({
        field: 'thinkTimeMillis',
        message: `요청 간격은 ${COMMON_LIMITS.thinkTimeMillis.min}~${COMMON_LIMITS.thinkTimeMillis.max}ms 범위여야 합니다.`,
      });
    }

    if (
      Number.isNaN(repeat) ||
      repeat < COMMON_LIMITS.repeat.min ||
      repeat > COMMON_LIMITS.repeat.max
    ) {
      list.push({
        field: 'repeat',
        message: `반복 횟수는 ${COMMON_LIMITS.repeat.min}~${COMMON_LIMITS.repeat.max}회 범위여야 합니다.`,
      });
    }

    for (const item of visibleScenarioSettings) {
      if (item.type === 'INTEGER' || item.type === 'NUMBER') {
        const raw = Number(scenarioSettings[item.id]);
        if (Number.isNaN(raw)) {
          list.push({ field: item.id, message: `${item.name} 값을 입력해 주세요.` });
          continue;
        }
        if (item.minimum != null && raw < item.minimum) {
          list.push({
            field: item.id,
            message: `${item.name}은(는) ${item.minimum}${item.unit ?? ''} 이상이어야 합니다.`,
          });
        }
        if (item.maximum != null && raw > item.maximum) {
          list.push({
            field: item.id,
            message: `${item.name}은(는) ${item.maximum}${item.unit ?? ''} 이하여야 합니다.`,
          });
        }
      }
    }

    // 시나리오 특화 교차 검증 예시 (티켓 예매: 점유 유지 시간 < 지속 시간)
    if (scenarioId === 'ticketing') {
      const holdTtl = Number(scenarioSettings.holdTtlSeconds);
      if (!Number.isNaN(holdTtl) && holdTtl >= holdSeconds) {
        list.push({
          field: 'holdTtlSeconds',
          message: '점유 유지 시간은 실험 지속 시간보다 짧아야 합니다.',
        });
      }
    }

    // 공모주 청약 교차 검증: 백엔드 SettingsValidator 와 동일한 기준 적용
    if (scenarioId === 'subscription') {
      const normalRps = Number(scenarioSettings.normalRps);
      const peakRps = Number(scenarioSettings.peakRps);
      if (!Number.isNaN(normalRps) && !Number.isNaN(peakRps) && peakRps < normalRps) {
        list.push({
          field: 'peakRps',
          message: '최고 초당 요청 수는 평소 초당 요청 수보다 크거나 같아야 합니다.',
        });
      }
      const surgeStart = Number(scenarioSettings.surgeStartBeforeDeadlineSeconds);
      const deadlineSeconds = Number(scenarioSettings.deadlineSeconds);
      if (
        !Number.isNaN(surgeStart) &&
        !Number.isNaN(deadlineSeconds) &&
        surgeStart >= deadlineSeconds
      ) {
        list.push({
          field: 'surgeStartBeforeDeadlineSeconds',
          message: '몰림 시작 시점은 마감 시각보다 짧아야 합니다.',
        });
      }
    }

    // 장애 조건 기본 검증
    faults.forEach((fault, idx) => {
      if (Number.isNaN(fault.startAtSecond) || fault.startAtSecond < 0) {
        list.push({
          field: `faults.${idx}.startAtSecond`,
          message: `장애 조건 #${idx + 1}의 시작 시점은 0초 이상이어야 합니다.`,
        });
      }
      if (
        fault.durationSeconds !== undefined &&
        (Number.isNaN(fault.durationSeconds) || fault.durationSeconds < 1)
      ) {
        list.push({
          field: `faults.${idx}.durationSeconds`,
          message: `장애 조건 #${idx + 1}의 유지 시간은 1초 이상이어야 합니다.`,
        });
      }
      if (
        fault.kind === 'LATENCY' &&
        (fault.latencyMillis === undefined ||
          Number.isNaN(fault.latencyMillis) ||
          fault.latencyMillis < 0)
      ) {
        list.push({
          field: `faults.${idx}.latencyMillis`,
          message: `장애 조건 #${idx + 1}의 지연 시간은 0ms 이상이어야 합니다.`,
        });
      }
      if (
        fault.kind === 'ERROR_RATE' &&
        (fault.errorRatePercent === undefined ||
          Number.isNaN(fault.errorRatePercent) ||
          fault.errorRatePercent < 0 ||
          fault.errorRatePercent > 100)
      ) {
        list.push({
          field: `faults.${idx}.errorRatePercent`,
          message: `장애 조건 #${idx + 1}의 에러 비율은 0~100% 범위여야 합니다.`,
        });
      }
    });

    return list;
  }, [
    mode,
    shape,
    requestsPerSecond,
    virtualUsers,
    rampSeconds,
    holdSeconds,
    thinkTimeMillis,
    repeat,
    visibleScenarioSettings,
    scenarioSettings,
    scenarioId,
    faults,
  ]);

  const estimatedTotalRequests = useMemo(() => {
    if (mode !== 'FIXED_RATE') return null;
    const perRun = Math.round(
      rampSeconds * requestsPerSecond * 0.5 + holdSeconds * requestsPerSecond,
    );
    return perRun * repeat;
  }, [mode, rampSeconds, holdSeconds, requestsPerSecond, repeat]);

  const maxBatchDurationSeconds = (rampSeconds + holdSeconds) * repeat;

  async function handleSubmit(event: React.FormEvent) {
    event.preventDefault();
    if (!detail || errors.length > 0 || submitting) return;

    setSubmitting(true);
    setSubmitError(null);
    try {
      const payload: CreateRunsRequest = {
        scenarioId: detail.manifest.scenarioId,
        repeat,
        run: {
          manifestVersion: detail.manifest.version,
          strategy: {
            axisId,
            strategyId,
          },
          settings: scenarioSettings,
          load: {
            mode,
            shape,
            requestsPerSecond: mode === 'FIXED_RATE' ? requestsPerSecond : undefined,
            virtualUsers,
            rampSeconds,
            holdSeconds,
            thinkTimeMillis,
          },
        },
        faults,
      };

      const batch = await apiClient.createRuns(payload);
      const firstRunId = batch.runs[0]?.runId;
      if (firstRunId) {
        navigate(`/runs/${firstRunId}/monitor`);
      }
    } catch (err) {
      setSubmitError(err);
    } finally {
      setSubmitting(false);
    }
  }

  if (initialLoading) {
    return (
      <div className="mx-auto max-w-6xl animate-pulse space-y-4">
        <div className="h-20 rounded-xl bg-slate-900" />
        <div className="h-96 rounded-xl bg-slate-900" />
      </div>
    );
  }

  if (!detail) {
    return (
      <div className="mx-auto max-w-3xl rounded-xl border border-slate-800 bg-slate-900 p-6">
        <p className="text-sm text-rose-300">시나리오({scenarioId})를 찾을 수 없습니다.</p>
      </div>
    );
  }

  const fieldError = (field: string) => errors.find((e) => e.field === field)?.message;

  return (
    <form onSubmit={handleSubmit} className="mx-auto max-w-6xl space-y-6">
      <div>
        <span className="inline-flex items-center rounded-md border border-indigo-500/30 bg-indigo-500/10 px-2 py-0.5 font-mono text-xs text-indigo-300">
          S-03 · EXPERIMENT SETTINGS
        </span>
        <h1 className="mt-2 text-2xl font-semibold tracking-tight text-white">
          실험 설정 — {detail.manifest.name}
        </h1>
        <p className="mt-1 text-sm text-slate-400">
          시나리오 전략과 공통 부하 조건을 입력하고 대기열에 실행을 등록합니다.
        </p>
      </div>

      {/* 0. 대상 시나리오 선택 */}
      <section className="rounded-xl border border-slate-800 bg-slate-900/60 p-6">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div>
            <h2 className="text-base font-semibold text-white">0. 대상 시나리오</h2>
            <p className="mt-1 text-xs text-slate-400">
              실험할 시나리오를 선택하면 해당 시나리오의 전략과 기본 설정이 불러와집니다.
            </p>
          </div>
          {switching && (
            <span className="inline-flex items-center gap-1.5 rounded-full border border-indigo-500/30 bg-indigo-500/10 px-2.5 py-1 text-xs text-indigo-300">
              <Loader2 className="h-3.5 w-3.5 animate-spin" />
              시나리오 불러오는 중...
            </span>
          )}
        </div>

        <div className="mt-4 grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
          {scenarios.map((item) => {
            const selected = item.scenarioId === detail.manifest.scenarioId;
            return (
              <button
                key={item.scenarioId}
                type="button"
                onClick={() => navigate(`/scenarios/${item.scenarioId}/new`)}
                className={`rounded-xl border p-4 text-left transition ${
                  selected
                    ? 'border-indigo-500 bg-indigo-500/15 ring-1 ring-indigo-500/40'
                    : 'border-slate-800 bg-slate-950/60 hover:border-slate-700'
                }`}
              >
                <div className="flex items-start justify-between gap-2">
                  <span className="text-sm font-semibold text-white">{item.name}</span>
                  {selected && (
                    <span className="inline-flex shrink-0 items-center gap-1 rounded bg-indigo-500/20 px-1.5 py-0.5 text-[10px] font-medium text-indigo-200">
                      <CheckCircle2 className="h-3 w-3 text-indigo-400" />
                      선택됨
                    </span>
                  )}
                </div>
                <p className="mt-1 text-xs text-slate-400">{item.problemType}</p>
                <div className="mt-3 flex flex-wrap items-center gap-2 text-[11px]">
                  <span
                    className={`rounded px-1.5 py-0.5 font-medium ${
                      item.available
                        ? 'bg-emerald-500/15 text-emerald-300'
                        : 'bg-rose-500/15 text-rose-300'
                    }`}
                  >
                    {item.available ? '실행 가능' : '서비스 중지'}
                  </span>
                  <span className="text-slate-400">전략 {item.strategyCount}종 제공</span>
                </div>
              </button>
            );
          })}
        </div>
      </section>

      <div
        className={`grid gap-6 transition-opacity lg:grid-cols-3 ${
          switching ? 'pointer-events-none opacity-60' : ''
        }`}
      >
        <div className="space-y-6 lg:col-span-2">
          {rerunFrom && (
            <div className="flex items-center gap-2 rounded-xl border border-indigo-500/30 bg-indigo-500/10 px-4 py-3 text-xs text-indigo-200">
              <Info className="h-4 w-4 shrink-0 text-indigo-400" />
              <span>
                이전 실험(<span className="font-mono">{rerunFrom.runId.slice(0, 8)}</span>)의
                전략·부하·시나리오 설정을 불러왔습니다.
              </span>
            </div>
          )}
          {/* 1. 비교 축 및 전략 선택 */}
          <section className="rounded-xl border border-slate-800 bg-slate-900/60 p-6">
            <h2 className="text-base font-semibold text-white">1. 비교 축 및 전략</h2>
            <p className="mt-1 text-xs text-slate-400">
              한 실험에서는 하나의 비교 축만 선택하며, 나머지 축은 고정 전략으로 유지됩니다.
            </p>

            {detail.manifest.axes.length > 1 && (
              <div className="mt-4 flex flex-wrap gap-2">
                {detail.manifest.axes.map((axis) => (
                  <button
                    key={axis.id}
                    type="button"
                    onClick={() => {
                      setAxisId(axis.id);
                      setStrategyId(axis.strategies[0]?.id ?? '');
                    }}
                    className={`rounded-lg px-3 py-1.5 text-xs font-medium transition ${
                      axis.id === axisId
                        ? 'bg-slate-100 text-slate-950'
                        : 'border border-slate-700 bg-slate-900 text-slate-300 hover:border-slate-600'
                    }`}
                  >
                    축: {axis.name}
                  </button>
                ))}
              </div>
            )}

            <div className="mt-4 grid gap-3 sm:grid-cols-2">
              {selectedAxis?.strategies.map((strategy) => {
                const active = strategy.id === strategyId;
                return (
                  <button
                    key={strategy.id}
                    type="button"
                    onClick={() => setStrategyId(strategy.id)}
                    className={`rounded-xl border p-4 text-left transition ${
                      active
                        ? 'border-indigo-500 bg-indigo-500/10'
                        : 'border-slate-800 bg-slate-950/60 hover:border-slate-700'
                    }`}
                  >
                    <div className="flex flex-wrap items-center gap-1.5">
                      <span className="text-sm font-semibold text-white">{strategy.name}</span>
                      {strategy.baseline && (
                        <span className="rounded bg-slate-800 px-1.5 py-0.5 text-[10px] font-medium text-slate-300">
                          기준선
                        </span>
                      )}
                      {strategy.verificationExpectedToFail && (
                        <span className="rounded bg-amber-500/15 px-1.5 py-0.5 text-[10px] font-medium text-amber-300">
                          실패 예상
                        </span>
                      )}
                    </div>
                    <p className="mt-1.5 text-xs leading-relaxed text-slate-400">
                      {strategy.description}
                    </p>
                  </button>
                );
              })}
            </div>
          </section>

          {/* 2. 공통 부하 설정 (§4.1) */}
          <section className="rounded-xl border border-slate-800 bg-slate-900/60 p-6">
            <h2 className="text-base font-semibold text-white">2. 공통 부하 설정</h2>
            <p className="mt-1 text-xs text-slate-400">
              허용 범위를 벗어난 값은 화면과 서버 API 양쪽에서 차단됩니다.
            </p>

            <div className="mt-4 rounded-xl border border-slate-800/80 bg-slate-950/50 p-3.5">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <span className="inline-flex items-center gap-1.5 text-xs font-medium text-indigo-300">
                  <Sparkles className="h-3.5 w-3.5" />
                  프리셋
                </span>
                <span className="text-[11px] text-slate-500">
                  선택 시 아래 부하 설정값이 자동으로 채워집니다.
                </span>
              </div>
              <div className="mt-2.5 grid gap-2 sm:grid-cols-2">
                {LOAD_PRESETS.map((preset) => {
                  const matched = matchesLoadPreset(preset, {
                    mode,
                    requestsPerSecond,
                    virtualUsers,
                    rampSeconds,
                    holdSeconds,
                    thinkTimeMillis,
                    repeat,
                  });
                  return (
                    <button
                      key={preset.id}
                      type="button"
                      onClick={() => applyLoadPreset(preset)}
                      className={`rounded-lg border px-3 py-2 text-left transition ${
                        matched
                          ? 'border-indigo-500 bg-indigo-500/15 text-indigo-100 ring-1 ring-indigo-500/40'
                          : 'border-slate-800 bg-slate-950/80 text-slate-300 hover:border-slate-700'
                      }`}
                    >
                      <div className="flex items-center justify-between gap-2">
                        <span className="text-xs font-semibold text-white">{preset.name}</span>
                        {matched && (
                          <span className="rounded bg-indigo-500/25 px-1.5 py-0.5 text-[10px] font-medium text-indigo-200">
                            적용됨
                          </span>
                        )}
                      </div>
                      <p className="mt-0.5 font-mono text-[11px] text-slate-400">
                        {preset.description}
                      </p>
                    </button>
                  );
                })}
              </div>
            </div>

            <div className="mt-5 grid gap-4 sm:grid-cols-2">
              <div>
                <span className="block text-xs font-medium text-slate-300">부하 방식</span>
                <div className="mt-1.5 grid grid-cols-2 gap-2">
                  <button
                    type="button"
                    onClick={() => setMode('FIXED_RATE')}
                    className={`rounded-lg border px-3 py-2 text-xs font-medium transition ${
                      mode === 'FIXED_RATE'
                        ? 'border-indigo-500 bg-indigo-500/15 text-indigo-200'
                        : 'border-slate-800 bg-slate-950 text-slate-400 hover:border-slate-700'
                    }`}
                  >
                    초당 요청 수 고정
                  </button>
                  <button
                    type="button"
                    onClick={() => {
                      setMode('FIXED_USERS');
                      setShape('RAMP_HOLD');
                    }}
                    className={`rounded-lg border px-3 py-2 text-xs font-medium transition ${
                      mode === 'FIXED_USERS'
                        ? 'border-indigo-500 bg-indigo-500/15 text-indigo-200'
                        : 'border-slate-800 bg-slate-950 text-slate-400 hover:border-slate-700'
                    }`}
                  >
                    가상 사용자 수 고정
                  </button>
                </div>
                {mode === 'FIXED_USERS' && (
                  <p className="mt-1.5 flex items-start gap-1 text-[11px] text-amber-300">
                    <Info className="mt-0.5 h-3.5 w-3.5 shrink-0" />
                    느린 전략일수록 요청 수가 줄어드는 coordinated omission이 발생할 수 있습니다.
                  </p>
                )}
              </div>

              <div>
                <span className="block text-xs font-medium text-slate-300">부하 모양</span>
                <div className="mt-1.5 grid grid-cols-2 gap-2">
                  {(['RAMP_HOLD', 'DEADLINE_SURGE'] as const).map((option) => {
                    const allowed =
                      detail.manifest.loadShapes.includes(option) &&
                      !(option === 'DEADLINE_SURGE' && mode === 'FIXED_USERS');
                    return (
                      <button
                        key={option}
                        type="button"
                        disabled={!allowed}
                        onClick={() => setShape(option)}
                        className={`rounded-lg border px-3 py-2 text-xs font-medium transition ${
                          shape === option
                            ? 'border-indigo-500 bg-indigo-500/15 text-indigo-200'
                            : 'border-slate-800 bg-slate-950 text-slate-400 hover:border-slate-700'
                        } disabled:cursor-not-allowed disabled:opacity-40`}
                      >
                        {option === 'RAMP_HOLD' ? '증가 → 유지' : '마감 몰림'}
                      </button>
                    );
                  })}
                </div>
              </div>

              {mode === 'FIXED_RATE' && (
                <div>
                  <label htmlFor="rps" className="block text-xs font-medium text-slate-300">
                    목표 초당 요청 수 (RPS)
                  </label>
                  <input
                    id="rps"
                    type="number"
                    value={requestsPerSecond}
                    onChange={(e) => setRequestsPerSecond(Number(e.target.value))}
                    className="mt-1.5 w-full rounded-lg border border-slate-800 bg-slate-950 px-3 py-2 font-mono text-sm text-white focus:border-indigo-500 focus:outline-none"
                  />
                  <p className="mt-1 text-[11px] text-slate-500">
                    허용: {COMMON_LIMITS.requestsPerSecond.min} ~{' '}
                    {COMMON_LIMITS.requestsPerSecond.max} req/s
                  </p>
                  {fieldError('requestsPerSecond') && (
                    <p className="mt-1 text-xs text-rose-400">{fieldError('requestsPerSecond')}</p>
                  )}
                </div>
              )}

              <div>
                <label htmlFor="vu" className="block text-xs font-medium text-slate-300">
                  {mode === 'FIXED_RATE' ? '가상 사용자 수 상한 (VU)' : '목표 가상 사용자 수 (VU)'}
                </label>
                <input
                  id="vu"
                  type="number"
                  value={virtualUsers}
                  onChange={(e) => setVirtualUsers(Number(e.target.value))}
                  className="mt-1.5 w-full rounded-lg border border-slate-800 bg-slate-950 px-3 py-2 font-mono text-sm text-white focus:border-indigo-500 focus:outline-none"
                />
                <p className="mt-1 text-[11px] text-slate-500">
                  허용: {COMMON_LIMITS.virtualUsers.min} ~ {COMMON_LIMITS.virtualUsers.max}명 (기준
                  측정 전 임시 상한)
                </p>
                {fieldError('virtualUsers') && (
                  <p className="mt-1 text-xs text-rose-400">{fieldError('virtualUsers')}</p>
                )}
              </div>

              <div>
                <label htmlFor="ramp" className="block text-xs font-medium text-slate-300">
                  증가 시간 (초)
                </label>
                <input
                  id="ramp"
                  type="number"
                  value={rampSeconds}
                  onChange={(e) => setRampSeconds(Number(e.target.value))}
                  className="mt-1.5 w-full rounded-lg border border-slate-800 bg-slate-950 px-3 py-2 font-mono text-sm text-white focus:border-indigo-500 focus:outline-none"
                />
                <p className="mt-1 text-[11px] text-slate-500">
                  허용: {COMMON_LIMITS.rampSeconds.min} ~ {COMMON_LIMITS.rampSeconds.max}초
                </p>
                {fieldError('rampSeconds') && (
                  <p className="mt-1 text-xs text-rose-400">{fieldError('rampSeconds')}</p>
                )}
              </div>

              <div>
                <label htmlFor="hold" className="block text-xs font-medium text-slate-300">
                  지속 시간 (초)
                </label>
                <input
                  id="hold"
                  type="number"
                  value={holdSeconds}
                  onChange={(e) => setHoldSeconds(Number(e.target.value))}
                  className="mt-1.5 w-full rounded-lg border border-slate-800 bg-slate-950 px-3 py-2 font-mono text-sm text-white focus:border-indigo-500 focus:outline-none"
                />
                <p className="mt-1 text-[11px] text-slate-500">
                  허용: {COMMON_LIMITS.holdSeconds.min} ~ {COMMON_LIMITS.holdSeconds.max}초
                </p>
                {fieldError('holdSeconds') && (
                  <p className="mt-1 text-xs text-rose-400">{fieldError('holdSeconds')}</p>
                )}
              </div>

              <div>
                <label htmlFor="think" className="block text-xs font-medium text-slate-300">
                  요청 간격 (ms)
                </label>
                <input
                  id="think"
                  type="number"
                  value={thinkTimeMillis}
                  onChange={(e) => setThinkTimeMillis(Number(e.target.value))}
                  className="mt-1.5 w-full rounded-lg border border-slate-800 bg-slate-950 px-3 py-2 font-mono text-sm text-white focus:border-indigo-500 focus:outline-none"
                />
                <p className="mt-1 text-[11px] text-slate-500">
                  허용: {COMMON_LIMITS.thinkTimeMillis.min} ~ {COMMON_LIMITS.thinkTimeMillis.max}ms
                </p>
                {fieldError('thinkTimeMillis') && (
                  <p className="mt-1 text-xs text-rose-400">{fieldError('thinkTimeMillis')}</p>
                )}
              </div>

              <div>
                <label htmlFor="repeat" className="block text-xs font-medium text-slate-300">
                  반복 횟수
                </label>
                <input
                  id="repeat"
                  type="number"
                  value={repeat}
                  onChange={(e) => setRepeat(Number(e.target.value))}
                  className="mt-1.5 w-full rounded-lg border border-slate-800 bg-slate-950 px-3 py-2 font-mono text-sm text-white focus:border-indigo-500 focus:outline-none"
                />
                <p className="mt-1 text-[11px] text-slate-500">
                  허용: {COMMON_LIMITS.repeat.min} ~ {COMMON_LIMITS.repeat.max}회 (연속 묶음 실행)
                </p>
                {fieldError('repeat') && (
                  <p className="mt-1 text-xs text-rose-400">{fieldError('repeat')}</p>
                )}
              </div>
            </div>
          </section>

          {/* 3. 시나리오별 설정 (manifest 기반) */}
          <section className="rounded-xl border border-slate-800 bg-slate-900/60 p-6">
            <h2 className="text-base font-semibold text-white">
              3. 시나리오 설정 ({detail.manifest.name})
            </h2>
            <p className="mt-1 text-xs text-slate-400">
              선택한 전략({selectedStrategy?.name ?? strategyId})에 적용되는 manifest 항목입니다.
            </p>

            {scenarioPresets.length > 0 && (
              <div className="mt-4 rounded-xl border border-slate-800/80 bg-slate-950/50 p-3.5">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <span className="inline-flex items-center gap-1.5 text-xs font-medium text-indigo-300">
                    <Sparkles className="h-3.5 w-3.5" />
                    프리셋
                  </span>
                  <span className="text-[11px] text-slate-500">
                    선택 시 시나리오 설정값이 자동으로 채워집니다.
                  </span>
                </div>
                <div className="mt-2.5 grid gap-2 sm:grid-cols-2">
                  {scenarioPresets.map((preset) => {
                    const matched = matchesScenarioSettingPreset(
                      preset,
                      scenarioSettings,
                      visibleScenarioSettingIds,
                    );
                    return (
                      <button
                        key={preset.id}
                        type="button"
                        onClick={() => applyScenarioPreset(preset)}
                        className={`rounded-lg border px-3 py-2 text-left transition ${
                          matched
                            ? 'border-indigo-500 bg-indigo-500/15 text-indigo-100 ring-1 ring-indigo-500/40'
                            : 'border-slate-800 bg-slate-950/80 text-slate-300 hover:border-slate-700'
                        }`}
                      >
                        <div className="flex items-center justify-between gap-2">
                          <span className="text-xs font-semibold text-white">{preset.name}</span>
                          {matched && (
                            <span className="rounded bg-indigo-500/25 px-1.5 py-0.5 text-[10px] font-medium text-indigo-200">
                              적용됨
                            </span>
                          )}
                        </div>
                        <p className="mt-0.5 font-mono text-[11px] text-slate-400">
                          {preset.description}
                        </p>
                      </button>
                    );
                  })}
                </div>
              </div>
            )}

            <div className="mt-5 grid gap-4 sm:grid-cols-2">
              {visibleScenarioSettings.map((item) => (
                <div key={item.id}>
                  <label htmlFor={item.id} className="block text-xs font-medium text-slate-300">
                    {item.name}
                    {item.unit ? ` (${item.unit})` : ''}
                  </label>
                  {item.type === 'ENUM' && item.options ? (
                    <select
                      id={item.id}
                      value={String(scenarioSettings[item.id] ?? '')}
                      onChange={(e) =>
                        setScenarioSettings((prev) => ({ ...prev, [item.id]: e.target.value }))
                      }
                      className="mt-1.5 w-full rounded-lg border border-slate-800 bg-slate-950 px-3 py-2 text-sm text-white focus:border-indigo-500 focus:outline-none"
                    >
                      {item.options.map((opt) => (
                        <option key={opt.value} value={opt.value}>
                          {opt.label}
                        </option>
                      ))}
                    </select>
                  ) : (
                    <input
                      id={item.id}
                      type="number"
                      value={scenarioSettings[item.id] ?? ''}
                      onChange={(e) =>
                        setScenarioSettings((prev) => ({
                          ...prev,
                          [item.id]: Number(e.target.value),
                        }))
                      }
                      className="mt-1.5 w-full rounded-lg border border-slate-800 bg-slate-950 px-3 py-2 font-mono text-sm text-white focus:border-indigo-500 focus:outline-none"
                    />
                  )}
                  {(item.minimum != null || item.maximum != null) && (
                    <p className="mt-1 text-[11px] text-slate-500">
                      허용: {item.minimum ?? '-'} ~ {item.maximum ?? '-'}
                      {item.unit ?? ''}
                      {item.constraintNote ? ` · ${item.constraintNote}` : ''}
                    </p>
                  )}
                  {fieldError(item.id) && (
                    <p className="mt-1 text-xs text-rose-400">{fieldError(item.id)}</p>
                  )}
                </div>
              ))}
            </div>
          </section>

          {/* 4. 장애 조건 주입 (선택) */}
          <FaultConditionsEditor
            faults={faults}
            onChange={setFaults}
            scenarioId={detail.manifest.scenarioId}
          />
        </div>

        {/* 우측 요약 및 실행 패널 */}
        <aside className="space-y-4">
          <div className="sticky top-24 rounded-xl border border-slate-800 bg-slate-900/80 p-5">
            <div className="flex items-center justify-between gap-2">
              <h3 className="text-sm font-semibold text-white">실행 요약</h3>
              <span className="rounded-md border border-indigo-500/30 bg-indigo-500/10 px-2 py-0.5 text-xs font-medium text-indigo-200">
                {detail.manifest.name}
              </span>
            </div>

            <dl className="mt-4 space-y-3 text-sm">
              <div className="flex justify-between gap-2">
                <dt className="text-slate-400">시나리오</dt>
                <dd className="font-medium text-white">{detail.manifest.name}</dd>
              </div>
              <div className="flex justify-between gap-2">
                <dt className="text-slate-400">전략</dt>
                <dd className="font-medium text-indigo-300">{selectedStrategy?.name ?? '-'}</dd>
              </div>
              <div className="flex justify-between gap-2">
                <dt className="text-slate-400">예상 총 요청 수</dt>
                <dd className="font-mono tabular-nums text-white">
                  {estimatedTotalRequests !== null
                    ? `${estimatedTotalRequests.toLocaleString('ko-KR')} 건`
                    : '계산 불가'}
                </dd>
              </div>
              <div className="flex justify-between gap-2">
                <dt className="text-slate-400">묶음 최대 소요 시간</dt>
                <dd className="font-mono tabular-nums text-white">
                  약 {maxBatchDurationSeconds}초 ({repeat}회)
                </dd>
              </div>
              <div className="flex justify-between gap-2">
                <dt className="text-slate-400">장애 주입</dt>
                <dd
                  className={`font-mono tabular-nums ${
                    faults.length > 0 ? 'font-medium text-amber-300' : 'text-slate-400'
                  }`}
                >
                  {faults.length > 0 ? `${faults.length}건` : '없음'}
                </dd>
              </div>
            </dl>

            <div className="mt-5 border-t border-slate-800 pt-4">
              {errors.length > 0 ? (
                <div className="rounded-lg border border-rose-500/30 bg-rose-500/10 p-3">
                  <div className="flex items-center gap-1.5 text-xs font-medium text-rose-300">
                    <AlertTriangle className="h-4 w-4" />
                    입력 오류 {errors.length}건
                  </div>
                  <ul className="mt-2 list-disc space-y-1 pl-4 text-xs text-rose-200/90">
                    {errors.map((err) => (
                      <li key={`${err.field}-${err.message}`}>{err.message}</li>
                    ))}
                  </ul>
                </div>
              ) : submitError !== null ? (
                <SubmitErrorBox error={submitError} />
              ) : (
                <div className="flex items-center gap-1.5 rounded-lg border border-emerald-500/25 bg-emerald-500/10 px-3 py-2 text-xs text-emerald-300">
                  <CheckCircle2 className="h-4 w-4" />
                  모든 설정이 허용 범위 안에 있습니다.
                </div>
              )}
            </div>

            <button
              type="submit"
              disabled={errors.length > 0 || submitting}
              className="mt-4 inline-flex w-full items-center justify-center gap-2 rounded-lg bg-indigo-500 px-4 py-2.5 text-sm font-medium text-white transition hover:bg-indigo-400 disabled:cursor-not-allowed disabled:bg-slate-800 disabled:text-slate-500"
            >
              <Play className="h-4 w-4" />
              {submitting ? '대기열 등록 중...' : '실험 대기열에 추가'}
            </button>
          </div>
        </aside>
      </div>
    </form>
  );
}
