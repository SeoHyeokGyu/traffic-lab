package lab.traffic.subscription.allocation;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import lab.traffic.subscription.domain.AllocationRecord;
import lab.traffic.subscription.domain.SubscriptionOrder;

/**
 * 균등 배정 + {@code runId} 시드 추첨 + 환불액 계산기.
 *
 * <p>총 청약 수량이 공모 수량 이하이면 요청 수량을 전량 배정한다. 초과하면 각 청약자 한도(요청 수량) 안에서 균등하게 채우고, 남은 잔여 수량은 {@code runId}
 * 를 시드로 셔플해 1주씩 추첨 배정한다.
 */
final class EqualAllocationCalculator {

  private EqualAllocationCalculator() {}

  static List<AllocationRecord> calculate(
      UUID runId, long totalShares, long sharePrice, List<SubscriptionOrder> rawOrders) {
    if (rawOrders.isEmpty()) {
      return List.of();
    }
    List<SubscriptionOrder> orders =
        rawOrders.stream().sorted(Comparator.comparing(SubscriptionOrder::subscriptionId)).toList();

    Map<UUID, Long> allocated = new HashMap<>(orders.size());
    for (SubscriptionOrder order : orders) {
      allocated.put(order.subscriptionId(), 0L);
    }

    long remainingShares = Math.max(0L, totalShares);
    List<SubscriptionOrder> candidates = new ArrayList<>(orders);

    // 1단계(워터필링): 각 청약자의 요청 수량 한도 안에서 몫을 균등하게 채운다.
    while (remainingShares > 0 && !candidates.isEmpty()) {
      long baseShare = remainingShares / candidates.size();
      if (baseShare == 0) {
        break;
      }
      List<SubscriptionOrder> nextCandidates = new ArrayList<>();
      for (SubscriptionOrder order : candidates) {
        long current = allocated.get(order.subscriptionId());
        long cap = Math.max(0L, order.quantity() - current);
        long grant = Math.min(cap, baseShare);
        allocated.put(order.subscriptionId(), current + grant);
        remainingShares -= grant;
        if (current + grant < order.quantity()) {
          nextCandidates.add(order);
        }
      }
      candidates = nextCandidates;
    }

    // 2단계(단주 추첨): 균등 배분 후 남은 잔여 수량은 runId 를 시드로 결정적 셔플해 1주씩 배정한다.
    if (remainingShares > 0 && !candidates.isEmpty()) {
      long seed = runId.getMostSignificantBits() ^ runId.getLeastSignificantBits();
      Collections.shuffle(candidates, new Random(seed));
      for (SubscriptionOrder order : candidates) {
        if (remainingShares == 0) {
          break;
        }
        long current = allocated.get(order.subscriptionId());
        if (current < order.quantity()) {
          allocated.put(order.subscriptionId(), current + 1);
          remainingShares--;
        }
      }
    }

    OffsetDateTime now = OffsetDateTime.now();
    List<AllocationRecord> records = new ArrayList<>(orders.size());
    for (SubscriptionOrder order : orders) {
      long alloc = allocated.get(order.subscriptionId());
      long refund = Math.max(0L, order.depositAmount() - (alloc * sharePrice));
      records.add(
          new AllocationRecord(
              order.subscriptionId(),
              order.runId(),
              order.userId(),
              order.quantity(),
              alloc,
              order.depositAmount(),
              refund,
              now));
    }
    return records;
  }
}
