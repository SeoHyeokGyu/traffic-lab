package lab.traffic.subscription.allocation;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import lab.traffic.subscription.domain.AllocationRecord;
import lab.traffic.subscription.domain.SubscriptionOrder;
import org.junit.jupiter.api.Test;

class EqualAllocationCalculatorTest {

  @Test
  void allocatesFullRequestedQuantityWhenUndersubscribed() {
    UUID runId = UUID.randomUUID();
    OffsetDateTime now = OffsetDateTime.now();
    List<SubscriptionOrder> orders =
        List.of(
            new SubscriptionOrder(UUID.randomUUID(), runId, "u1", 10, 100_000, now),
            new SubscriptionOrder(UUID.randomUUID(), runId, "u2", 25, 250_000, now));

    List<AllocationRecord> result = EqualAllocationCalculator.calculate(runId, 100, 10_000, orders);

    assertThat(result).hasSize(2);
    assertThat(result).allSatisfy(r -> assertThat(r.refundAmount()).isZero());
    assertThat(result.stream().mapToLong(AllocationRecord::allocatedShares).sum()).isEqualTo(35);
  }

  @Test
  void allocatesEquallyWithDeterministicLotteryAndRefundWhenOversubscribed() {
    UUID runId = UUID.fromString("11111111-1111-1111-1111-111111111111");
    OffsetDateTime now = OffsetDateTime.now();
    List<SubscriptionOrder> orders =
        List.of(
            new SubscriptionOrder(
                UUID.fromString("00000000-0000-0000-0000-000000000001"),
                runId,
                "u1",
                2,
                20_000,
                now),
            new SubscriptionOrder(
                UUID.fromString("00000000-0000-0000-0000-000000000002"),
                runId,
                "u2",
                10,
                100_000,
                now),
            new SubscriptionOrder(
                UUID.fromString("00000000-0000-0000-0000-000000000003"),
                runId,
                "u3",
                10,
                100_000,
                now));

    List<AllocationRecord> first = EqualAllocationCalculator.calculate(runId, 11, 10_000, orders);
    List<AllocationRecord> second = EqualAllocationCalculator.calculate(runId, 11, 10_000, orders);

    assertThat(first.stream().mapToLong(AllocationRecord::allocatedShares).sum()).isEqualTo(11);
    assertThat(first)
        .allSatisfy(
            r -> {
              assertThat(r.allocatedShares()).isLessThanOrEqualTo(r.requestedQuantity());
              assertThat(r.refundAmount())
                  .isEqualTo(r.depositAmount() - r.allocatedShares() * 10_000);
            });
    assertThat(first)
        .extracting(AllocationRecord::allocatedShares)
        .containsExactlyElementsOf(second.stream().map(AllocationRecord::allocatedShares).toList());
  }

  @Test
  void handlesEmptyOrdersZeroSharesAndExactDivision() {
    UUID runId = UUID.randomUUID();
    assertThat(EqualAllocationCalculator.calculate(runId, 100, 10_000, List.of())).isEmpty();

    OffsetDateTime now = OffsetDateTime.now();
    List<SubscriptionOrder> orders =
        List.of(
            new SubscriptionOrder(UUID.randomUUID(), runId, "u1", 5, 50_000, now),
            new SubscriptionOrder(UUID.randomUUID(), runId, "u2", 5, 50_000, now));

    List<AllocationRecord> zeroShares =
        EqualAllocationCalculator.calculate(runId, 0, 10_000, orders);
    assertThat(zeroShares).allSatisfy(r -> assertThat(r.allocatedShares()).isZero());

    List<AllocationRecord> exact = EqualAllocationCalculator.calculate(runId, 4, 10_000, orders);
    assertThat(exact).allSatisfy(r -> assertThat(r.allocatedShares()).isEqualTo(2));
  }
}
