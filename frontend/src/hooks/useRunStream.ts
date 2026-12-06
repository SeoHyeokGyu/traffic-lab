import { useCallback, useEffect, useRef, useState } from 'react';
import { apiClient } from '../api/client';
import type {
  EndReason,
  MetricSample,
  Phase,
  RunState,
  RunStateEvent,
  RunStreamEventName,
  RunStreamEvents,
  SafetyAlert,
  ScenarioEvent,
} from '../api/contract';

export interface UseRunStreamOptions {
  mock?: boolean;
  initialState?: RunState;
}

export interface UseRunStreamResult {
  state: RunState;
  queuePosition: number | undefined;
  endReason: EndReason | undefined;
  samples: MetricSample[];
  latestSample: MetricSample | null;
  alerts: SafetyAlert[];
  scenarioEvents: ScenarioEvent[];
  stateHistory: RunStateEvent[];
  connected: boolean;
  lastEventId: string | null;
  error: string | null;
  isCancelling: boolean;
  cancel: () => Promise<void>;
}

const TERMINAL_STATES = new Set<RunState>(['COMPLETED', 'CANCELLED', 'ABORTED', 'FAILED']);
const CANCELLABLE_STATES = new Set<RunState>(['QUEUED', 'PREPARING', 'RUNNING']);

function isTerminalState(state: RunState): boolean {
  return TERMINAL_STATES.has(state);
}

export function isCancellableState(state: RunState): boolean {
  return CANCELLABLE_STATES.has(state);
}

function parseEventData<K extends RunStreamEventName>(raw: string): RunStreamEvents[K] | null {
  try {
    return JSON.parse(raw) as RunStreamEvents[K];
  } catch {
    return null;
  }
}

function createMockSample(runId: string, second: number): MetricSample {
  let phase: Phase = 'HOLD';
  if (second <= 7) {
    phase = 'RAMP';
  } else if (second <= 23) {
    phase = 'HOLD';
  } else {
    phase = 'POSTPROCESS';
  }

  const faultActive = second >= 13 && second <= 18;
  const wave = Math.sin(second * 0.7) * 18 + Math.cos(second * 1.3) * 10;

  let activeVirtualUsers = 200;
  let baseTps = 620;
  let baseP50 = 22;
  let baseP95 = 56;
  let baseP99 = 88;
  let rejectionRatio = 0.04;
  let contentionRatio = 0.03;
  let failureRatio = 0.005;

  if (phase === 'RAMP') {
    const ratio = (second + 1) / 8;
    activeVirtualUsers = Math.round(25 + ratio * 175);
    baseTps = Math.round(90 + ratio * 520 + wave * 0.6);
    baseP50 = Math.round(14 + ratio * 8);
    baseP95 = Math.round(32 + ratio * 22);
    baseP99 = Math.round(48 + ratio * 38);
    rejectionRatio = 0.02;
    contentionRatio = 0.015;
    failureRatio = 0.002;
  } else if (phase === 'HOLD') {
    activeVirtualUsers = 200;
    if (faultActive) {
      const faultDepth = Math.sin(((second - 13) / 5) * Math.PI);
      baseTps = Math.round(390 - faultDepth * 90 + wave);
      baseP50 = Math.round(68 + faultDepth * 48);
      baseP95 = Math.round(195 + faultDepth * 110);
      baseP99 = Math.round(310 + faultDepth * 135);
      rejectionRatio = 0.07;
      contentionRatio = 0.14 + faultDepth * 0.06;
      failureRatio = 0.11 + faultDepth * 0.07;
    } else {
      baseTps = Math.round(625 + wave);
      baseP50 = Math.round(22 + Math.abs(wave) * 0.2);
      baseP95 = Math.round(54 + Math.abs(wave) * 0.5);
      baseP99 = Math.round(86 + Math.abs(wave) * 0.8);
      rejectionRatio = 0.045;
      contentionRatio = 0.035;
      failureRatio = 0.006;
    }
  } else {
    const drainStep = second - 23;
    const drainRatio = Math.max(0.12, 1 - drainStep * 0.22);
    activeVirtualUsers = Math.round(200 * drainRatio);
    baseTps = Math.max(40, Math.round(540 * drainRatio + wave * 0.4));
    baseP50 = Math.round(18 + drainRatio * 6);
    baseP95 = Math.round(40 + drainRatio * 18);
    baseP99 = Math.round(62 + drainRatio * 28);
    rejectionRatio = 0.02;
    contentionRatio = 0.01;
    failureRatio = 0.002;
  }

  const totalTps = Math.max(10, baseTps);
  const failure = Math.round(totalTps * failureRatio);
  const contention = Math.round(totalTps * contentionRatio);
  const rejected = Math.round(totalTps * rejectionRatio);
  const success = Math.max(0, totalTps - failure - contention - rejected);

  return {
    runId,
    second,
    phase,
    faultActive,
    outcomes: {
      success,
      rejected,
      contention,
      failure,
    },
    tps: totalTps,
    successTps: success,
    latencyMillis: {
      p50: baseP50,
      p95: baseP95,
      p99: baseP99,
    },
    errorRate: Number((failure / totalTps).toFixed(4)),
    rejectionRate: Number((rejected / totalTps).toFixed(4)),
    contentionRate: Number((contention / totalTps).toFixed(4)),
    activeVirtualUsers,
    dbActiveConnections: faultActive ? 46 : Math.min(36, Math.round(activeVirtualUsers * 0.16)),
    targetCpu: Number(
      Math.min(0.95, faultActive ? 0.84 : 0.25 + (totalTps / 800) * 0.48).toFixed(2),
    ),
    scenario: {
      remainingSeats: Math.max(0, 5000 - second * 175),
    },
  };
}

export function useRunStream(runId: string, options?: UseRunStreamOptions): UseRunStreamResult {
  const useMock = options?.mock ?? apiClient.isMockMode;
  const initialState: RunState = options?.initialState ?? 'QUEUED';

  const [state, setState] = useState<RunState>(initialState);
  const [queuePosition, setQueuePosition] = useState<number | undefined>(
    initialState === 'QUEUED' ? 2 : undefined,
  );
  const [endReason, setEndReason] = useState<EndReason | undefined>(undefined);
  const [samples, setSamples] = useState<MetricSample[]>([]);
  const [alerts, setAlerts] = useState<SafetyAlert[]>([]);
  const [scenarioEvents, setScenarioEvents] = useState<ScenarioEvent[]>([]);
  const [stateHistory, setStateHistory] = useState<RunStateEvent[]>([]);
  const [connected, setConnected] = useState<boolean>(false);
  const [lastEventId, setLastEventId] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [isCancelling, setIsCancelling] = useState<boolean>(false);

  const lastEventIdRef = useRef<string | null>(null);
  const timerRef = useRef<number | null>(null);
  const eventSourceRef = useRef<EventSource | null>(null);
  const stateRef = useRef<RunState>(initialState);

  useEffect(() => {
    stateRef.current = state;
  }, [state]);

  // Sync state when runId or initialState changes
  useEffect(() => {
    void runId;
    void useMock;
    setState(initialState);
    setQueuePosition(initialState === 'QUEUED' ? 2 : undefined);
    setEndReason(undefined);
    setSamples([]);
    setAlerts([]);
    setScenarioEvents([]);
    setStateHistory([]);
    setLastEventId(null);
    lastEventIdRef.current = null;
    setError(null);
    setIsCancelling(false);
    stateRef.current = initialState;
  }, [runId, initialState, useMock]);

  // Mock 1-second SSE stream simulation
  useEffect(() => {
    if (!useMock || !runId) return;
    if (isTerminalState(initialState)) {
      setConnected(false);
      return;
    }

    setConnected(true);

    const recordState = (
      nextState: RunState,
      extra?: { queuePosition?: number; endReason?: EndReason },
    ) => {
      const ev: RunStateEvent = {
        runId,
        state: nextState,
        at: new Date().toISOString(),
        queuePosition: extra?.queuePosition,
        endReason: extra?.endReason,
      };
      setState(nextState);
      stateRef.current = nextState;
      setQueuePosition(extra?.queuePosition);
      if (extra?.endReason) {
        setEndReason(extra.endReason);
      }
      setStateHistory((prev) => [...prev, ev]);
    };

    // Starting tick index depends on initialState
    // 0..1: QUEUED, 2..3: PREPARING, 4..31: RUNNING (seconds 0..27), 32..33: VERIFYING, 34: COMPLETED
    let tick = 0;
    if (initialState === 'PREPARING') tick = 2;
    if (initialState === 'RUNNING') tick = 4;
    if (initialState === 'VERIFYING') tick = 32;

    if (tick === 0) {
      recordState('QUEUED', { queuePosition: 2 });
    } else if (tick === 2) {
      recordState('PREPARING');
    } else if (tick === 4) {
      recordState('RUNNING');
    } else if (tick === 32) {
      recordState('VERIFYING');
    }

    const intervalId = window.setInterval(() => {
      if (isTerminalState(stateRef.current)) {
        window.clearInterval(intervalId);
        timerRef.current = null;
        setConnected(false);
        return;
      }

      tick += 1;

      if (tick === 1) {
        recordState('QUEUED', { queuePosition: 1 });
        return;
      }

      if (tick === 2) {
        recordState('PREPARING');
        return;
      }

      if (tick === 3) {
        return;
      }

      if (tick === 4) {
        recordState('RUNNING');
      }

      if (tick >= 4 && tick <= 31) {
        const second = tick - 4;
        const sample = createMockSample(runId, second);
        const eventId = String(second);
        lastEventIdRef.current = eventId;
        setLastEventId(eventId);
        setSamples((prev) => [...prev, sample]);

        if (second === 13) {
          setScenarioEvents((prev) => [
            ...prev,
            {
              runId,
              eventId: 'fault_latency_injected',
              second,
              at: new Date().toISOString(),
              attributes: { target: 'payment-gateway', latencyMillis: '250' },
            },
          ]);
        }

        if (second === 15) {
          setAlerts((prev) => [
            ...prev,
            {
              runId,
              kind: 'MEMORY_WARNING',
              at: new Date().toISOString(),
              message: '대상 서비스 힙 메모리 사용률이 82%에 도달했습니다 (장애 주입 구간).',
            },
          ]);
        }

        if (second === 19) {
          setScenarioEvents((prev) => [
            ...prev,
            {
              runId,
              eventId: 'fault_recovered',
              second,
              at: new Date().toISOString(),
              attributes: { target: 'payment-gateway' },
            },
          ]);
        }
        return;
      }

      if (tick === 32) {
        recordState('VERIFYING');
        return;
      }

      if (tick === 33) {
        return;
      }

      if (tick >= 34) {
        recordState('COMPLETED', {
          endReason: {
            code: 'COMPLETED',
            message: '부하 실행 및 정합성 검증이 정상 완료되었습니다.',
          },
        });
        window.clearInterval(intervalId);
        timerRef.current = null;
        setConnected(false);
      }
    }, 1000);

    timerRef.current = intervalId;

    return () => {
      window.clearInterval(intervalId);
      timerRef.current = null;
      setConnected(false);
    };
  }, [runId, initialState, useMock]);

  // Real EventSource SSE stream
  useEffect(() => {
    if (useMock || !runId) return;
    if (isTerminalState(initialState)) {
      setConnected(false);
      return;
    }

    let disposed = false;
    let reconnectTimer: number | null = null;

    const connect = () => {
      if (disposed || isTerminalState(stateRef.current)) return;

      const baseUrl = `/api/runs/${encodeURIComponent(runId)}/stream`;
      const url = lastEventIdRef.current
        ? `${baseUrl}?lastEventId=${encodeURIComponent(lastEventIdRef.current)}`
        : baseUrl;

      const es = new EventSource(url);
      eventSourceRef.current = es;

      es.onopen = () => {
        if (disposed) return;
        setConnected(true);
        setError(null);
      };

      const handleState = (event: MessageEvent<string>) => {
        const payload = parseEventData<'state'>(event.data);
        if (!payload) return;
        setState(payload.state);
        stateRef.current = payload.state;
        setQueuePosition(payload.queuePosition);
        if (payload.endReason) {
          setEndReason(payload.endReason);
        }
        setStateHistory((prev) => [...prev, payload]);
      };

      const handleMetrics = (event: MessageEvent<string>) => {
        const payload = parseEventData<'metrics'>(event.data);
        if (!payload) return;
        const nextId = event.lastEventId || String(payload.second);
        lastEventIdRef.current = nextId;
        setLastEventId(nextId);
        setSamples((prev) => {
          const existingIndex = prev.findIndex((item) => item.second === payload.second);
          if (existingIndex === -1) {
            return [...prev, payload];
          }
          const copy = prev.slice();
          copy[existingIndex] = payload;
          return copy;
        });
      };

      const handleAlert = (event: MessageEvent<string>) => {
        const payload = parseEventData<'alert'>(event.data);
        if (!payload) return;
        setAlerts((prev) => [...prev, payload]);
      };

      const handleScenarioEvent = (event: MessageEvent<string>) => {
        const payload = parseEventData<'scenario-event'>(event.data);
        if (!payload) return;
        setScenarioEvents((prev) => [...prev, payload]);
      };

      const handleEnd = (event: MessageEvent<string>) => {
        const payload = parseEventData<'end'>(event.data);
        if (payload) {
          setState(payload.state);
          stateRef.current = payload.state;
          setQueuePosition(payload.queuePosition);
          if (payload.endReason) {
            setEndReason(payload.endReason);
          }
          setStateHistory((prev) => [...prev, payload]);
        }
        setConnected(false);
        es.close();
        eventSourceRef.current = null;
      };

      es.addEventListener('state', handleState as EventListener);
      es.addEventListener('metrics', handleMetrics as EventListener);
      es.addEventListener('alert', handleAlert as EventListener);
      es.addEventListener('scenario-event', handleScenarioEvent as EventListener);
      es.addEventListener('end', handleEnd as EventListener);

      es.onerror = () => {
        if (disposed || isTerminalState(stateRef.current)) {
          es.close();
          return;
        }
        setConnected(false);
        setError('SSE 연결이 일시적으로 끊겼습니다. 재연결을 시도합니다...');
        if (es.readyState === EventSource.CLOSED) {
          es.close();
          eventSourceRef.current = null;
          reconnectTimer = window.setTimeout(connect, 2000);
        }
      };
    };

    connect();

    return () => {
      disposed = true;
      if (reconnectTimer !== null) {
        window.clearTimeout(reconnectTimer);
      }
      if (eventSourceRef.current) {
        eventSourceRef.current.close();
        eventSourceRef.current = null;
      }
      setConnected(false);
    };
  }, [runId, initialState, useMock]);

  const cancel = useCallback(async () => {
    if (!isCancellableState(stateRef.current)) return;

    if (useMock) {
      if (timerRef.current !== null) {
        window.clearInterval(timerRef.current);
        timerRef.current = null;
      }
      const reason: EndReason = {
        code: 'CANCELLED_BY_USER',
        message: '사용자가 실험을 취소했습니다.',
      };
      const event: RunStateEvent = {
        runId,
        state: 'CANCELLED',
        at: new Date().toISOString(),
        endReason: reason,
      };
      setState('CANCELLED');
      stateRef.current = 'CANCELLED';
      setQueuePosition(undefined);
      setEndReason(reason);
      setStateHistory((prev) => [...prev, event]);
      setConnected(false);
      return;
    }

    setIsCancelling(true);
    setError(null);
    try {
      const response = await fetch(`/api/runs/${encodeURIComponent(runId)}/cancel`, {
        method: 'POST',
      });
      if (!response.ok) {
        throw new Error(`실험 취소 요청 실패 (${response.status})`);
      }
    } catch (err) {
      setError(err instanceof Error ? err.message : '실험 취소 요청 중 오류가 발생했습니다.');
    } finally {
      setIsCancelling(false);
    }
  }, [runId, useMock]);

  const latestSample = samples.length > 0 ? samples[samples.length - 1] : null;

  return {
    state,
    queuePosition,
    endReason,
    samples,
    latestSample,
    alerts,
    scenarioEvents,
    stateHistory,
    connected,
    lastEventId,
    error,
    isCancelling,
    cancel,
  };
}
