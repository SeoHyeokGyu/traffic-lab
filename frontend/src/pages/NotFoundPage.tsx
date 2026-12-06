import { ArrowLeft, Compass } from 'lucide-react';
import { Link, useLocation } from 'react-router';

export function NotFoundPage() {
  const location = useLocation();

  return (
    <div className="mx-auto max-w-xl py-12">
      <div className="rounded-2xl border border-slate-800 bg-slate-900/60 p-8 text-center">
        <div className="mx-auto flex h-12 w-12 items-center justify-center rounded-xl border border-slate-700 bg-slate-800/80 text-indigo-400">
          <Compass className="h-6 w-6" />
        </div>
        <p className="mt-4 font-mono text-xs font-medium text-indigo-400">404 · NOT FOUND</p>
        <h1 className="mt-2 text-2xl font-semibold tracking-tight text-white">
          페이지를 찾을 수 없습니다
        </h1>
        <p className="mt-2 text-sm text-slate-400">
          요청한 경로 <span className="font-mono text-slate-200">{location.pathname}</span> 에
          해당하는 화면이 없습니다.
        </p>
        <div className="mt-6 flex justify-center">
          <Link
            to="/"
            className="inline-flex items-center gap-2 rounded-lg bg-indigo-500 px-4 py-2 text-sm font-medium text-white transition hover:bg-indigo-400"
          >
            <ArrowLeft className="h-4 w-4" />
            대시보드로 돌아가기
          </Link>
        </div>
      </div>
    </div>
  );
}
