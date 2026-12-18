package lab.traffic.delivery.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import lab.traffic.contract.model.VerificationCheckResult;
import lab.traffic.delivery.domain.OrderStatus;
import lab.traffic.delivery.payment.ExternalMockClient;
import lab.traffic.delivery.payment.PaymentRecordView;
import lab.traffic.delivery.repository.OrderRepository;
import org.junit.jupiter.api.Test;

class DeliveryVerifierTest {

  private final OrderRepository orderRepository = mock(OrderRepository.class);
  private final ExternalMockClient externalMockClient = mock(ExternalMockClient.class);
  private final DeliveryVerifier verifier =
      new DeliveryVerifier(orderRepository, externalMockClient);

  @Test
  void passesWhenAllImplementedChecksAgree() {
    var runId = UUID.randomUUID();
    var orderId = UUID.randomUUID();
    when(externalMockClient.listPayments(runId)).thenReturn(List.of(approved(orderId)));
    when(orderRepository.countPendingOrUnknown(runId)).thenReturn(0);
    when(orderRepository.countByStatus(runId, OrderStatus.COMPLETED)).thenReturn(1);
    when(orderRepository.findOrderIdsByStatus(runId, OrderStatus.FAILED)).thenReturn(List.of());

    var result = verifier.verify(runId);

    assertThat(result.getPassed()).isTrue();
    // 미구현 체크는 보고는 되지만 passed 판정에는 들어가지 않는다.
    assertThat(result.getChecks())
        .filteredOn(c -> c.getId().equals("orderResponsesRecorded"))
        .extracting(VerificationCheckResult::getPassed)
        .containsExactly(false);
  }

  @Test
  void failsWhenOrdersAreStillPendingOrUnknown() {
    var runId = UUID.randomUUID();
    when(externalMockClient.listPayments(runId)).thenReturn(List.of());
    when(orderRepository.countPendingOrUnknown(runId)).thenReturn(2);
    when(orderRepository.countByStatus(runId, OrderStatus.COMPLETED)).thenReturn(0);
    when(orderRepository.findOrderIdsByStatus(runId, OrderStatus.FAILED)).thenReturn(List.of());

    var result = verifier.verify(runId);

    assertThat(result.getPassed()).isFalse();
    assertThat(result.getChecks())
        .filteredOn(c -> c.getId().equals("noPendingOrder"))
        .extracting(VerificationCheckResult::getPassed)
        .containsExactly(false);
  }

  @Test
  void failsAndRecordsMismatchWhenAFailedOrderHasAnApproval() {
    var runId = UUID.randomUUID();
    var orderId = UUID.randomUUID();
    when(externalMockClient.listPayments(runId)).thenReturn(List.of(approved(orderId)));
    when(orderRepository.countPendingOrUnknown(runId)).thenReturn(0);
    when(orderRepository.countByStatus(runId, OrderStatus.COMPLETED)).thenReturn(0);
    when(orderRepository.findOrderIdsByStatus(runId, OrderStatus.FAILED))
        .thenReturn(List.of(orderId));

    var result = verifier.verify(runId);

    assertThat(result.getPassed()).isFalse();
    assertThat(result.getMismatches())
        .anySatisfy(m -> assertThat(m.getCheckId()).isEqualTo("noApprovalOnFailedOrder"));
  }

  @Test
  void failsWhenTheSameOrderWasApprovedTwice() {
    var runId = UUID.randomUUID();
    var orderId = UUID.randomUUID();
    when(externalMockClient.listPayments(runId))
        .thenReturn(List.of(approved(orderId), approved(orderId)));
    when(orderRepository.countPendingOrUnknown(runId)).thenReturn(0);
    when(orderRepository.countByStatus(runId, OrderStatus.COMPLETED)).thenReturn(1);
    when(orderRepository.findOrderIdsByStatus(runId, OrderStatus.FAILED)).thenReturn(List.of());

    var result = verifier.verify(runId);

    assertThat(result.getPassed()).isFalse();
    assertThat(result.getMismatches())
        .anySatisfy(m -> assertThat(m.getCheckId()).isEqualTo("noDuplicateApproval"));
  }

  private static PaymentRecordView approved(UUID orderId) {
    return new PaymentRecordView(
        UUID.randomUUID(),
        orderId,
        orderId.toString(),
        15_000,
        "APPROVED",
        OffsetDateTime.now(),
        null);
  }
}
