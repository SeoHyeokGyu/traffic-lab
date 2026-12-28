import { AlertTriangle, Home, RotateCcw } from 'lucide-react';
import { useEffect } from 'react';
import { isRouteErrorResponse, Link, useRouteError } from 'react-router';
import { isChunkLoadError, reloadOnceForChunkError } from '../lib/chunkReload';

export function RouteErrorBoundary() {
  const error = useRouteError();
  const chunkError = isChunkLoadError(error);

  useEffect(() => {
    if (chunkError) {
      reloadOnceForChunkError();
    }
  }, [chunkError]);

  let title = '화면을 불러오는 중 오류가 발생했습니다';
  let detail = '일시적인 오류일 수 있습니다. 새로고침하거나 대시보드로 이동해 주세요.';

  if (chunkError) {
    title = '새 버전이 배포되었습니다';
    detail = '최신 화면을 불러오기 위해 새로고침해 주세요.';
  } else if (isRouteErrorResponse(error)) {
    title = `${error.status} ${error.statusText || '요청 오류'}`;
    if (typeof error.data === 'string' && error.data.length > 0) {
      detail = error.data;
    }
  } else if (error instanceof Error) {
    detail = error.message;
  }

  return (
    <div className="flex min-h-[60vh] items-center justify-center p-6">
      <div className="w-full max-w-lg rounded-2xl border border-rose-500/30 bg-slate-900/80 p-8 text-center">
        <div className="mx-auto flex h-12 w-12 items-center justify-center rounded-xl border border-rose-500/30 bg-rose-500/15 text-rose-400">
          <AlertTriangle className="h-6 w-6" />
        </div>
        <h1 className="mt-4 text-xl font-semibold text-white">{title}</h1>
        <p className="mt-2 break-words text-sm text-slate-400">{detail}</p>
        <div className="mt-6 flex flex-wrap justify-center gap-3">
          <button
            type="button"
            onClick={() => window.location.reload()}
            className="inline-flex items-center gap-1.5 rounded-lg border border-slate-700 bg-slate-800 px-4 py-2 text-xs font-medium text-slate-200 transition hover:bg-slate-700"
          >
            <RotateCcw className="h-3.5 w-3.5" />
            새로고침
          </button>
          <Link
            to="/"
            className="inline-flex items-center gap-1.5 rounded-lg bg-indigo-500 px-4 py-2 text-xs font-medium text-white transition hover:bg-indigo-400"
          >
            <Home className="h-3.5 w-3.5" />
            대시보드로
          </Link>
        </div>
      </div>
    </div>
  );
}
