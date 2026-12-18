package lab.traffic.subscription.allocation;

import java.util.function.DoubleConsumer;
import lab.traffic.subscription.domain.ActiveRunContext;
import lab.traffic.subscription.domain.AllocationSummary;

/** 마감 후 균등 배정 및 환불액 계산 배치 전략 (비교 축 2). */
public interface AllocationStrategy {

  String strategyId();

  AllocationSummary allocate(ActiveRunContext context, DoubleConsumer progressCallback);
}
