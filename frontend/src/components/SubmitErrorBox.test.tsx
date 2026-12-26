import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { ApiProblemError } from '../api/errors';
import { SubmitErrorBox } from './SubmitErrorBox';

const render = (error: unknown) => renderToStaticMarkup(<SubmitErrorBox error={error} />);

describe('SubmitErrorBox', () => {
  it('lists field and message of every error', () => {
    const html = render(
      new ApiProblemError({
        status: 400,
        title: 'Bad Request',
        detail: 'load.holdSeconds: 너무 깁니다; holdSeconds: 너무 짧습니다',
        errors: [
          { field: 'load.holdSeconds', message: '너무 깁니다' },
          { field: 'holdSeconds', message: '너무 짧습니다' },
        ],
      }),
    );

    expect(html).toContain('role="alert"');
    expect(html).toContain('load.holdSeconds: 너무 깁니다');
    expect(html.match(/<li/g)).toHaveLength(2);
    // detail 은 errors 를 이어 붙인 문장이라 두 번 보이지 않게 한다.
    expect(html.match(/너무 짧습니다/g)).toHaveLength(1);
  });

  it('shows detail when there are no field errors', () => {
    const detail = '실험 설정을 검사하지 못했습니다. 대상 서비스가 응답하지 않습니다.';
    const html = render(new ApiProblemError({ status: 503, title: 'Service Unavailable', detail }));

    expect(html).toContain(detail);
    expect(html).not.toContain('<li');
  });

  it('asks to check the run history when no response arrived', () => {
    expect(render(new TypeError('Failed to fetch'))).toContain('실행 이력');
  });
});
