import { Plus, Trash2, Zap } from 'lucide-react';
import type { components } from '../api/contract';

export type FaultCondition = components['schemas']['FaultCondition'];
export type FaultKind = FaultCondition['kind'];
export type FaultTarget = 'payment-api' | 'target-db' | 'redis' | 'kafka';

interface FaultConditionsEditorProps {
  faults: FaultCondition[];
  onChange: (next: FaultCondition[]) => void;
  scenarioId: string;
}

const FAULT_KIND_OPTIONS: ReadonlyArray<{ value: FaultKind; label: string; hint: string }> = [
  {
    value: 'LATENCY',
    label: '지연 주입 (LATENCY)',
    hint: '응답 지연 및 지터(jitter)를 추가합니다.',
  },
  {
    value: 'ERROR_RATE',
    label: '에러율 주입 (ERROR_RATE)',
    hint: '일정 비율의 요청에 오류를 반환합니다.',
  },
  {
    value: 'DISCONNECT',
    label: '연결 끊김 (DISCONNECT)',
    hint: '대상과의 네트워크 연결을 차단합니다.',
  },
];

const FAULT_TARGET_OPTIONS: ReadonlyArray<{ value: FaultTarget; label: string }> = [
  { value: 'payment-api', label: '외부 결제 API (payment-api)' },
  { value: 'target-db', label: '대상 DB (target-db)' },
  { value: 'redis', label: 'Redis (redis)' },
  { value: 'kafka', label: 'Kafka (kafka)' },
];

function defaultTargetForScenario(scenarioId: string): FaultTarget {
  if (scenarioId === 'delivery') return 'payment-api';
  if (scenarioId === 'subscription') return 'kafka';
  return 'target-db';
}

function createDefaultFault(scenarioId: string): FaultCondition {
  return {
    kind: 'LATENCY',
    target: defaultTargetForScenario(scenarioId),
    startAtSecond: 15,
    durationSeconds: 30,
    latencyMillis: 500,
    jitterMillis: 50,
  };
}

export function FaultConditionsEditor({
  faults,
  onChange,
  scenarioId,
}: FaultConditionsEditorProps) {
  function handleAdd() {
    onChange([...faults, createDefaultFault(scenarioId)]);
  }

  function handleRemove(index: number) {
    onChange(faults.filter((_, idx) => idx !== index));
  }

  function handleUpdate(index: number, patch: Partial<FaultCondition>) {
    onChange(
      faults.map((item, idx) => {
        if (idx !== index) return item;
        return { ...item, ...patch };
      }),
    );
  }

  function handleKindChange(index: number, nextKind: FaultKind) {
    onChange(
      faults.map((item, idx) => {
        if (idx !== index) return item;
        const base: FaultCondition = {
          kind: nextKind,
          target: item.target,
          startAtSecond: item.startAtSecond,
          ...(item.durationSeconds !== undefined ? { durationSeconds: item.durationSeconds } : {}),
        };
        if (nextKind === 'LATENCY') {
          return {
            ...base,
            latencyMillis: item.latencyMillis ?? 500,
            jitterMillis: item.jitterMillis ?? 50,
          };
        }
        if (nextKind === 'ERROR_RATE') {
          return {
            ...base,
            errorRatePercent: item.errorRatePercent ?? 30,
          };
        }
        return base;
      }),
    );
  }

  return (
    <section className="rounded-xl border border-slate-800 bg-slate-900/60 p-6">
      <div className="flex flex-col justify-between gap-3 sm:flex-row sm:items-start">
        <div>
          <div className="flex items-center gap-2">
            <h2 className="text-base font-semibold text-white">4. 장애 조건 주입 (선택)</h2>
            {faults.length > 0 && (
              <span className="rounded-md border border-amber-500/30 bg-amber-500/10 px-2 py-0.5 font-mono text-[11px] font-medium text-amber-300">
                {faults.length}건 설정됨
              </span>
            )}
          </div>
          <p className="mt-1 text-xs text-slate-400">
            실험 도중 Toxiproxy를 통해 외부 API·DB·캐시·브로커에 지연, 오류 또는 연결 끊김을
            주입합니다.
          </p>
        </div>

        <button
          type="button"
          onClick={handleAdd}
          className="inline-flex shrink-0 items-center gap-1.5 rounded-lg border border-indigo-500/40 bg-indigo-500/15 px-3 py-1.5 text-xs font-medium text-indigo-200 transition hover:bg-indigo-500/25"
        >
          <Plus className="h-3.5 w-3.5" />
          장애 조건 추가
        </button>
      </div>

      {faults.length === 0 ? (
        <div className="mt-4 flex flex-col items-center justify-center rounded-xl border border-dashed border-slate-800 bg-slate-950/50 px-4 py-6 text-center">
          <Zap className="h-5 w-5 text-slate-500" />
          <p className="mt-2 text-xs font-medium text-slate-300">설정된 장애 조건이 없습니다.</p>
          <p className="mt-1 text-[11px] text-slate-500">
            정상 환경 실험은 그대로 진행하거나, 위 버튼으로 장애 주입 시나리오를 추가할 수 있습니다.
          </p>
        </div>
      ) : (
        <div className="mt-5 space-y-4">
          {faults.map((fault, index) => {
            const kindMeta = FAULT_KIND_OPTIONS.find((opt) => opt.value === fault.kind);
            const faultKey = `${fault.kind}-${fault.target}-${fault.startAtSecond}-${fault.durationSeconds ?? 'end'}-${fault.latencyMillis ?? ''}-${fault.errorRatePercent ?? ''}`;
            return (
              <div
                key={faultKey}
                className="rounded-xl border border-slate-800 bg-slate-950/70 p-4"
              >
                <div className="flex items-center justify-between gap-2 border-b border-slate-800/80 pb-3">
                  <div className="flex items-center gap-2">
                    <span className="inline-flex h-5 w-5 items-center justify-center rounded bg-amber-500/15 font-mono text-[11px] font-semibold text-amber-300">
                      {index + 1}
                    </span>
                    <span className="text-xs font-semibold text-slate-200">
                      장애 조건 #{index + 1}
                    </span>
                    {kindMeta && (
                      <span className="hidden text-[11px] text-slate-500 sm:inline">
                        · {kindMeta.hint}
                      </span>
                    )}
                  </div>

                  <button
                    type="button"
                    onClick={() => handleRemove(index)}
                    aria-label={`장애 조건 ${index + 1} 삭제`}
                    className="inline-flex items-center gap-1 rounded-md border border-slate-800 px-2 py-1 text-[11px] font-medium text-slate-400 transition hover:border-rose-500/40 hover:bg-rose-500/10 hover:text-rose-300"
                  >
                    <Trash2 className="h-3.5 w-3.5" />
                    삭제
                  </button>
                </div>

                <div className="mt-4 grid gap-4 sm:grid-cols-2">
                  <div>
                    <label
                      htmlFor={`fault-kind-${index}`}
                      className="block text-xs font-medium text-slate-300"
                    >
                      장애 유형
                    </label>
                    <select
                      id={`fault-kind-${index}`}
                      value={fault.kind}
                      onChange={(e) => handleKindChange(index, e.target.value as FaultKind)}
                      className="mt-1.5 w-full rounded-lg border border-slate-800 bg-slate-950 px-3 py-2 text-sm text-white focus:border-indigo-500 focus:outline-none"
                    >
                      {FAULT_KIND_OPTIONS.map((opt) => (
                        <option key={opt.value} value={opt.value}>
                          {opt.label}
                        </option>
                      ))}
                    </select>
                  </div>

                  <div>
                    <label
                      htmlFor={`fault-target-${index}`}
                      className="block text-xs font-medium text-slate-300"
                    >
                      장애 대상
                    </label>
                    <select
                      id={`fault-target-${index}`}
                      value={fault.target}
                      onChange={(e) => handleUpdate(index, { target: e.target.value })}
                      className="mt-1.5 w-full rounded-lg border border-slate-800 bg-slate-950 px-3 py-2 text-sm text-white focus:border-indigo-500 focus:outline-none"
                    >
                      {FAULT_TARGET_OPTIONS.map((opt) => (
                        <option key={opt.value} value={opt.value}>
                          {opt.label}
                        </option>
                      ))}
                    </select>
                  </div>

                  <div>
                    <label
                      htmlFor={`fault-start-${index}`}
                      className="block text-xs font-medium text-slate-300"
                    >
                      시작 시점 (초)
                    </label>
                    <input
                      id={`fault-start-${index}`}
                      type="number"
                      min={0}
                      value={fault.startAtSecond}
                      onChange={(e) =>
                        handleUpdate(index, {
                          startAtSecond: Math.max(0, Number(e.target.value)),
                        })
                      }
                      className="mt-1.5 w-full rounded-lg border border-slate-800 bg-slate-950 px-3 py-2 font-mono text-sm text-white focus:border-indigo-500 focus:outline-none"
                    />
                    <p className="mt-1 text-[11px] text-slate-500">
                      0초 입력 시 PREPARING 단계부터 즉시 적용됩니다.
                    </p>
                  </div>

                  <div>
                    <label
                      htmlFor={`fault-duration-${index}`}
                      className="block text-xs font-medium text-slate-300"
                    >
                      유지 시간 (초, 선택)
                    </label>
                    <input
                      id={`fault-duration-${index}`}
                      type="number"
                      min={1}
                      placeholder="비우면 실험 종료까지 유지"
                      value={fault.durationSeconds ?? ''}
                      onChange={(e) => {
                        const raw = e.target.value.trim();
                        handleUpdate(index, {
                          durationSeconds: raw === '' ? undefined : Math.max(1, Number(raw)),
                        });
                      }}
                      className="mt-1.5 w-full rounded-lg border border-slate-800 bg-slate-950 px-3 py-2 font-mono text-sm text-white placeholder:font-sans placeholder:text-xs placeholder:text-slate-600 focus:border-indigo-500 focus:outline-none"
                    />
                    <p className="mt-1 text-[11px] text-slate-500">
                      비워 두면 실험이 끝날 때까지 장애가 유지됩니다.
                    </p>
                  </div>

                  {fault.kind === 'LATENCY' && (
                    <>
                      <div>
                        <label
                          htmlFor={`fault-latency-${index}`}
                          className="block text-xs font-medium text-slate-300"
                        >
                          지연 시간 (ms)
                        </label>
                        <input
                          id={`fault-latency-${index}`}
                          type="number"
                          min={0}
                          value={fault.latencyMillis ?? 0}
                          onChange={(e) =>
                            handleUpdate(index, {
                              latencyMillis: Math.max(0, Number(e.target.value)),
                            })
                          }
                          className="mt-1.5 w-full rounded-lg border border-slate-800 bg-slate-950 px-3 py-2 font-mono text-sm text-white focus:border-indigo-500 focus:outline-none"
                        />
                        <p className="mt-1 text-[11px] text-slate-500">
                          대상 응답에 추가할 고정 지연 시간입니다.
                        </p>
                      </div>

                      <div>
                        <label
                          htmlFor={`fault-jitter-${index}`}
                          className="block text-xs font-medium text-slate-300"
                        >
                          지터 (ms, 선택)
                        </label>
                        <input
                          id={`fault-jitter-${index}`}
                          type="number"
                          min={0}
                          value={fault.jitterMillis ?? 0}
                          onChange={(e) => {
                            const raw = e.target.value.trim();
                            handleUpdate(index, {
                              jitterMillis: raw === '' ? undefined : Math.max(0, Number(raw)),
                            });
                          }}
                          className="mt-1.5 w-full rounded-lg border border-slate-800 bg-slate-950 px-3 py-2 font-mono text-sm text-white focus:border-indigo-500 focus:outline-none"
                        />
                        <p className="mt-1 text-[11px] text-slate-500">
                          지연 시간의 무작위 편차(±ms)입니다.
                        </p>
                      </div>
                    </>
                  )}

                  {fault.kind === 'ERROR_RATE' && (
                    <div className="sm:col-span-2">
                      <label
                        htmlFor={`fault-error-rate-${index}`}
                        className="block text-xs font-medium text-slate-300"
                      >
                        에러 비율 (%)
                      </label>
                      <input
                        id={`fault-error-rate-${index}`}
                        type="number"
                        min={0}
                        max={100}
                        value={fault.errorRatePercent ?? 0}
                        onChange={(e) =>
                          handleUpdate(index, {
                            errorRatePercent: Math.min(100, Math.max(0, Number(e.target.value))),
                          })
                        }
                        className="mt-1.5 w-full rounded-lg border border-slate-800 bg-slate-950 px-3 py-2 font-mono text-sm text-white focus:border-indigo-500 focus:outline-none sm:max-w-xs"
                      />
                      <p className="mt-1 text-[11px] text-slate-500">
                        허용: 0 ~ 100% (지정한 확률로 대상 호출이 실패합니다)
                      </p>
                    </div>
                  )}

                  {fault.kind === 'DISCONNECT' && (
                    <div className="rounded-lg border border-amber-500/25 bg-amber-500/10 px-3 py-2 text-xs text-amber-200 sm:col-span-2">
                      지정한 구간 동안 <span className="font-mono font-medium">{fault.target}</span>
                      와의 연결을 즉시 끊습니다.
                    </div>
                  )}
                </div>
              </div>
            );
          })}
        </div>
      )}
    </section>
  );
}
