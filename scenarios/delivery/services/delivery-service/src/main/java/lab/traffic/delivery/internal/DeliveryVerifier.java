package lab.traffic.delivery.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lab.traffic.contract.model.Mismatch;
import lab.traffic.contract.model.VerificationCheckResult;
import lab.traffic.contract.model.VerifyResult;
import lab.traffic.delivery.domain.OrderStatus;
import lab.traffic.delivery.payment.ExternalMockClient;
import lab.traffic.delivery.payment.PaymentRecordView;
import lab.traffic.delivery.repository.OrderRepository;
import org.springframework.stereotype.Component;

/** 데이터 모델 §4.5 정합성 검증식. {@code orderResponsesRecorded}는 부하 집계 쪽 값이 필요해 아직 계산하지 않는다. */
@Component
class DeliveryVerifier {

  private static final String NOT_IMPLEMENTED = "not implemented";

  private final OrderRepository orderRepository;
  private final ExternalMockClient externalMockClient;

  DeliveryVerifier(OrderRepository orderRepository, ExternalMockClient externalMockClient) {
    this.orderRepository = orderRepository;
    this.externalMockClient = externalMockClient;
  }

  VerifyResult verify(UUID runId) {
    var payments = externalMockClient.listPayments(runId);
    var mismatches = new ArrayList<Mismatch>();
    var checks = new ArrayList<VerificationCheckResult>();

    // approved_at 이 있는 기록을 order_id 로 묶어 2건 이상인 주문(취소됐어도 센다).
    Map<UUID, Long> approvalCountByOrder =
        payments.stream()
            .filter(p -> p.approvedAt() != null)
            .collect(Collectors.groupingBy(PaymentRecordView::orderId, Collectors.counting()));
    var duplicateOrderIds =
        approvalCountByOrder.entrySet().stream()
            .filter(e -> e.getValue() >= 2)
            .map(Map.Entry::getKey)
            .toList();
    checks.add(checkFromIds("noDuplicateApproval", duplicateOrderIds, mismatches));

    var pendingCount = orderRepository.countPendingOrUnknown(runId);
    checks.add(
        new VerificationCheckResult("noPendingOrder", pendingCount == 0, pendingCount)
            .expected("0")
            .actual(String.valueOf(pendingCount)));

    // status = 'APPROVED' 인 서로 다른 order_id (취소 · 무효는 뺀다).
    Set<UUID> approvedOrderIds =
        payments.stream()
            .filter(p -> "APPROVED".equals(p.status()))
            .map(PaymentRecordView::orderId)
            .collect(Collectors.toSet());
    var completedCount = orderRepository.countByStatus(runId, OrderStatus.COMPLETED);
    var approvedDistinct = approvedOrderIds.size();
    checks.add(
        new VerificationCheckResult(
                "completedEqualsApproved",
                completedCount == approvedDistinct,
                Math.abs(completedCount - approvedDistinct))
            .expected(String.valueOf(approvedDistinct))
            .actual(String.valueOf(completedCount)));

    var failedOrderIds = orderRepository.findOrderIdsByStatus(runId, OrderStatus.FAILED);
    var approvalOnFailedOrder = failedOrderIds.stream().filter(approvedOrderIds::contains).toList();
    checks.add(checkFromIds("noApprovalOnFailedOrder", approvalOnFailedOrder, mismatches));

    // 구현된 체크만으로 전체 통과 여부를 가린다. 아래 미구현 체크를 여기서 접으면 모든 실험이 영원히 실패로 보고된다.
    boolean passed = checks.stream().allMatch(VerificationCheckResult::getPassed);

    // 부하 집계(load-runner)의 주문 성공 응답 수가 필요하다. delivery-service 혼자서는 계산할 수 없다.
    // manifest.verificationChecks 에 선언된 항목이라 보고는 하되, 위 passed 판정에는 넣지 않는다.
    checks.add(
        new VerificationCheckResult("orderResponsesRecorded", false, 0).actual(NOT_IMPLEMENTED));

    return new VerifyResult(passed, checks, mismatches, false);
  }

  private static VerificationCheckResult checkFromIds(
      String checkId, List<UUID> mismatchedOrderIds, List<Mismatch> mismatchSink) {
    mismatchedOrderIds.forEach(id -> mismatchSink.add(new Mismatch(checkId, "주문 " + id)));
    int count = mismatchedOrderIds.size();
    return new VerificationCheckResult(checkId, count == 0, count)
        .expected("0")
        .actual(String.valueOf(count));
  }
}
