package lab.traffic.subscription.domain;

import java.util.UUID;

/** 현재 실행 중인 청약 실험 컨텍스트. */
public record ActiveRunContext(UUID runId, String intakeStrategyId, String allocationStrategyId) {}
