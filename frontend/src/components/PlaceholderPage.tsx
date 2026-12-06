import { ArrowLeft, Construction } from 'lucide-react';
import { Link, useParams } from 'react-router';

interface PlaceholderPageProps {
  screenId: string;
  title: string;
  description: string;
  plannedItems: string[];
}

export function PlaceholderPage({
  screenId,
  title,
  description,
  plannedItems,
}: PlaceholderPageProps) {
  const params = useParams();
  const paramEntries = Object.entries(params).filter(([, value]) => Boolean(value));

  return (
    <div className="mx-auto max-w-3xl space-y-6">
      <div className="flex items-center justify-between">
        <div>
          <span className="inline-flex items-center rounded-md border border-slate-700 bg-slate-800/80 px-2 py-0.5 font-mono text-xs text-slate-300">
            {screenId}
          </span>
          <h1 className="mt-2 text-2xl font-semibold tracking-tight text-white">{title}</h1>
          <p className="mt-1 text-sm text-slate-400">{description}</p>
        </div>
        <Link
          to="/"
          className="inline-flex items-center gap-1.5 rounded-lg border border-slate-800 bg-slate-900 px-3 py-2 text-sm text-slate-300 transition hover:border-slate-700 hover:text-white"
        >
          <ArrowLeft className="h-4 w-4" />
          대시보드로
        </Link>
      </div>

      {paramEntries.length > 0 && (
        <div className="rounded-xl border border-slate-800 bg-slate-900/60 p-4">
          <p className="text-xs font-medium uppercase tracking-wider text-slate-400">
            경로 파라미터
          </p>
          <dl className="mt-2 flex flex-wrap gap-4">
            {paramEntries.map(([key, value]) => (
              <div key={key}>
                <dt className="text-xs text-slate-500">{key}</dt>
                <dd className="font-mono text-sm text-indigo-300">{value}</dd>
              </div>
            ))}
          </dl>
        </div>
      )}

      <div className="rounded-xl border border-dashed border-slate-700 bg-slate-900/40 p-6">
        <div className="flex items-center gap-2 text-sm font-medium text-slate-200">
          <Construction className="h-4 w-4 text-amber-400" />
          구현 예정 화면 (뼈대 라우팅 연결됨)
        </div>
        <ul className="mt-4 list-disc space-y-1.5 pl-5 text-sm text-slate-400">
          {plannedItems.map((item) => (
            <li key={item}>{item}</li>
          ))}
        </ul>
      </div>
    </div>
  );
}
