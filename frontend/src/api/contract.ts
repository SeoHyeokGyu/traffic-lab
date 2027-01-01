// Hand-written layer over contract.gen.ts (generated from contract.yaml by `pnpm run gen:api`).
// OpenAPI cannot say which SSE event carries which schema, so that map lives here.
// Source of the mapping: `GET /api/runs/{runId}/stream` in contract.yaml and docs/design/scenario-contract.md §5.

import type { components, operations, paths } from './contract.gen';

export type { components, operations, paths };

type Schemas = components['schemas'];

export type Manifest = Schemas['Manifest'];
export type MetricDefinition = Schemas['MetricDefinition'];
export type ScenarioSummary = Schemas['ScenarioSummary'];
export type ScenarioDetail = Schemas['ScenarioDetail'];
export type RunSettings = Schemas['RunSettings'];
export type CreateRunsRequest = Schemas['CreateRunsRequest'];
export type RunBatch = Schemas['RunBatch'];
export type RunState = Schemas['RunState'];
export type EndReason = Schemas['EndReason'];
export type RunSummary = Schemas['RunSummary'];
export type RunPage = Schemas['RunPage'];
/** `GET /api/runs` 의 조건. 페이지 번호는 뺀다. */
export type RunListFilter = Omit<
  NonNullable<operations['listRuns']['parameters']['query']>,
  'page'
>;
export type RunDetail = Schemas['RunDetail'];
export type SummaryMetrics = Schemas['SummaryMetrics'];
export type Phase = Schemas['Phase'];
export type MetricSample = Schemas['MetricSample'];
export type RunStateEvent = Schemas['RunStateEvent'];
export type SafetyAlert = Schemas['SafetyAlert'];
export type ScenarioEvent = Schemas['ScenarioEvent'];
export type KillSwitch = Schemas['KillSwitch'];
export type Problem = Schemas['Problem'];

/** SSE event name → JSON body of `event.data` on `/api/runs/{runId}/stream`. */
export interface RunStreamEvents {
  state: RunStateEvent;
  metrics: MetricSample;
  alert: SafetyAlert;
  'scenario-event': ScenarioEvent;
  /** Final state. The server closes the stream after sending it. */
  end: RunStateEvent;
}

export type RunStreamEventName = keyof RunStreamEvents;

/** SSE `id` of a `metrics` event: elapsed seconds, equal to `MetricSample.second`. Sent back as `Last-Event-ID`. */
export type MetricsEventId = MetricSample['second'];
