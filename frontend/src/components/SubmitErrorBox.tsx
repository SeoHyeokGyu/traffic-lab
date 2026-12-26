import { AlertTriangle } from 'lucide-react';
import { ApiProblemError } from '../api/errors';

function describe(error: unknown): string {
  // fetch 는 응답을 받지 못하면 TypeError 를 던진다. 서버가 이미 등록했을 수도 있다.
  if (error instanceof TypeError) {
    return '서버의 응답을 받지 못했습니다. 실행 이력에서 등록됐는지 확인한 뒤 다시 시도해 주세요.';
  }
  return error instanceof Error ? error.message : '알 수 없는 오류가 발생했습니다.';
}

/** 실험 등록 요청이 실패했을 때 서버가 알려준 이유. 항목별 오류가 있으면 detail 은 같은 내용이라 생략한다. */
export function SubmitErrorBox({ error }: { error: unknown }) {
  const fieldErrors = error instanceof ApiProblemError ? (error.errors ?? []) : [];

  return (
    <div role="alert" className="rounded-lg border border-rose-500/30 bg-rose-500/10 p-3">
      <div className="flex items-center gap-1.5 text-xs font-medium text-rose-300">
        <AlertTriangle className="h-4 w-4" />
        실험을 등록하지 못했습니다
      </div>
      {fieldErrors.length > 0 ? (
        <ul className="mt-2 list-disc space-y-1 pl-4 text-xs text-rose-200/90">
          {fieldErrors.map((err) => (
            <li key={`${err.field}-${err.message}`}>{`${err.field}: ${err.message}`}</li>
          ))}
        </ul>
      ) : (
        <p className="mt-2 text-xs text-rose-200/90">{describe(error)}</p>
      )}
    </div>
  );
}
