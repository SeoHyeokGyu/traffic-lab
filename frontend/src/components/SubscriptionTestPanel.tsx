import { Send } from 'lucide-react';
import { type FormEvent, useState } from 'react';
import { apiClient, type SubscribeCallResult } from '../api/client';

/**
 * 시나리오 상세 화면(/scenarios/subscription)에서 Gateway 청약 API(POST /subscription/subscriptions)를
 * 직접 호출해 응답 상태와 errorCode 를 확인하는 테스트 패널. Mock 모드에서는 클라이언트 시뮬레이션 응답을 돌려준다.
 */
export function SubscriptionTestPanel() {
  const [userId, setUserId] = useState('user-demo-1');
  const [quantity, setQuantity] = useState('10');
  const [submitting, setSubmitting] = useState(false);
  const [result, setResult] = useState<SubscribeCallResult | null>(null);
  const [error, setError] = useState<string | null>(null);
  const isDevServer = import.meta.env.DEV;

  async function handleSubmit(event: FormEvent) {
    event.preventDefault();
    if (!isDevServer && !apiClient.isMockMode) {
      setResult(null);
      setError(
        "로컬 개발 서버(pnpm dev)에서만 직접 호출할 수 있습니다. 운영 환경에서는 '새 실험 설정'에서 실험을 실행해 주세요.",
      );
      return;
    }
    setSubmitting(true);
    setError(null);
    try {
      const response = await apiClient.submitSubscription({
        userId: userId.trim(),
        quantity: Number(quantity),
      });
      setResult(response);
    } catch (err) {
      setError(err instanceof Error ? err.message : '요청 호출 중 오류가 발생했습니다.');
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <section className="space-y-4 rounded-xl border border-slate-800 bg-slate-900/60 p-5">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div>
          <div className="flex flex-wrap items-center gap-2">
            <h2 className="text-base font-semibold text-white">청약 API 직접 호출</h2>
            <span className="rounded border border-amber-500/30 bg-amber-500/10 px-2 py-0.5 text-[11px] font-medium text-amber-300">
              로컬 개발 서버 전용
            </span>
          </div>
          <p className="text-xs text-slate-400">
            로컬 개발 서버에서 Gateway(
            <span className="font-mono text-slate-300">POST /subscription/subscriptions</span>
            )를 통해 청약 접수를 직접 테스트합니다. 운영 환경에서는 새 실험 설정을 이용해 주세요.
            {apiClient.isMockMode && ' (현재 Mock 모드)'}
          </p>
        </div>
      </div>

      <form
        onSubmit={handleSubmit}
        className="grid gap-3 sm:grid-cols-[1fr_160px_auto] sm:items-end"
      >
        <label className="block space-y-1">
          <span className="text-xs font-medium text-slate-400">사용자 ID (userId)</span>
          <input
            type="text"
            value={userId}
            onChange={(e) => setUserId(e.target.value)}
            placeholder="user-1"
            className="w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 text-sm text-slate-100 focus:border-indigo-500 focus:outline-none"
          />
        </label>

        <label className="block space-y-1">
          <span className="text-xs font-medium text-slate-400">청약 수량 (quantity)</span>
          <input
            type="number"
            min={1}
            value={quantity}
            onChange={(e) => setQuantity(e.target.value)}
            className="w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 text-sm text-slate-100 focus:border-indigo-500 focus:outline-none"
          />
        </label>

        <button
          type="submit"
          disabled={submitting}
          className="inline-flex items-center justify-center gap-2 rounded-lg bg-indigo-500 px-4 py-2 text-sm font-medium text-white transition hover:bg-indigo-400 disabled:opacity-50"
        >
          <Send className="h-4 w-4" />
          {submitting ? '전송 중...' : '청약 신청'}
        </button>
      </form>

      {error && (
        <div className="rounded-lg border border-rose-500/30 bg-rose-500/10 px-3 py-2 text-xs text-rose-300">
          {error}
        </div>
      )}

      {result && (
        <div className="rounded-lg border border-slate-800 bg-slate-950/80 p-3 text-xs">
          <div className="flex flex-wrap items-center gap-2">
            <span className="rounded bg-slate-800 px-2 py-0.5 font-mono text-slate-200">
              HTTP {result.httpStatus}
            </span>
            <span
              className={`rounded px-2 py-0.5 font-mono ${
                result.body.status === 'ACCEPTED'
                  ? 'bg-emerald-500/15 text-emerald-300'
                  : 'bg-amber-500/15 text-amber-300'
              }`}
            >
              {result.body.status}
            </span>
            {result.body.errorCode && (
              <span className="rounded bg-rose-500/15 px-2 py-0.5 font-mono text-rose-300">
                {result.body.errorCode}
              </span>
            )}
            <span className="text-slate-300">{result.body.message}</span>
          </div>
          {result.body.subscriptionId && (
            <div className="mt-1.5 font-mono text-[11px] text-slate-500">
              subscriptionId: {result.body.subscriptionId}
            </div>
          )}
        </div>
      )}
    </section>
  );
}
