import type { RunState } from '../api/contract';

const STATE_STYLES: Record<RunState, { label: string; className: string; pulse?: boolean }> = {
  QUEUED: {
    label: '대기 중',
    className: 'bg-slate-800 text-slate-300 border-slate-700',
  },
  PREPARING: {
    label: '준비 중',
    className: 'bg-sky-500/15 text-sky-300 border-sky-500/30',
    pulse: true,
  },
  RUNNING: {
    label: '실행 중',
    className: 'bg-indigo-500/15 text-indigo-300 border-indigo-500/40',
    pulse: true,
  },
  VERIFYING: {
    label: '검증 중',
    className: 'bg-violet-500/15 text-violet-300 border-violet-500/30',
    pulse: true,
  },
  COMPLETED: {
    label: '완료',
    className: 'bg-emerald-500/15 text-emerald-300 border-emerald-500/30',
  },
  CANCELLED: {
    label: '취소됨',
    className: 'bg-amber-500/15 text-amber-300 border-amber-500/30',
  },
  ABORTED: {
    label: '강제 중단',
    className: 'bg-rose-500/15 text-rose-300 border-rose-500/30',
  },
  FAILED: {
    label: '실패',
    className: 'bg-rose-500/15 text-rose-300 border-rose-500/30',
  },
};

interface RunStateBadgeProps {
  state: RunState;
}

export function RunStateBadge({ state }: RunStateBadgeProps) {
  const style = STATE_STYLES[state];
  return (
    <span
      className={`inline-flex items-center gap-1.5 rounded-full border px-2.5 py-0.5 text-xs font-medium ${style.className}`}
    >
      <span
        className={`h-1.5 w-1.5 rounded-full bg-current ${style.pulse ? 'animate-pulse' : ''}`}
      />
      {style.label}
    </span>
  );
}
