package lab.traffic.subscription.api;

import java.time.OffsetDateTime;
import java.util.UUID;
import lab.traffic.subscription.domain.ActiveRunContext;
import lab.traffic.subscription.domain.SubscriptionOrder;
import lab.traffic.subscription.internal.RunLifecycleManager;
import lab.traffic.subscription.metrics.SubscriptionMetrics;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 부하 대상 API (Gateway -> /subscription/**). */
@RestController
@RequestMapping("/subscriptions")
@RequiredArgsConstructor
class SubscriptionController {

  private final RunLifecycleManager lifecycleManager;
  private final SubscriptionMetrics metrics;

  @PostMapping
  ResponseEntity<SubscribeResponse> subscribe(@RequestBody SubscribeRequest request) {
    ActiveRunContext ctx = lifecycleManager.activeContext().orElse(null);
    if (ctx == null) {
      return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
          .body(new SubscribeResponse(null, "UNAVAILABLE", null, "활성화된 청약 실험이 없습니다."));
    }

    // 마감 여부는 Kafka 비동기 저장 지연과 무관하게 서버 수신 시각(receivedAt) 기준으로 판정한다.
    OffsetDateTime receivedAt = OffsetDateTime.now();
    if (receivedAt.isAfter(ctx.getDeadlineAt())) {
      metrics.recordAfterDeadlineRejection(ctx.getRunId());
      return ResponseEntity.status(HttpStatus.CONFLICT)
          .body(
              new SubscribeResponse(
                  request.subscriptionId(),
                  "REJECTED",
                  SubscriptionErrorCode.DEADLINE_PASSED,
                  "청약 마감 시각이 지났습니다."));
    }

    if (request.userId() == null || request.userId().isBlank()) {
      return ResponseEntity.badRequest()
          .body(
              new SubscribeResponse(
                  request.subscriptionId(),
                  "REJECTED",
                  SubscriptionErrorCode.LIMIT_EXCEEDED,
                  "사용자 ID가 비어 있습니다."));
    }

    if (request.quantity() < 1 || request.quantity() > ctx.getMaxSharesPerUser()) {
      return ResponseEntity.badRequest()
          .body(
              new SubscribeResponse(
                  request.subscriptionId(),
                  "REJECTED",
                  SubscriptionErrorCode.LIMIT_EXCEEDED,
                  "청약 수량이 1인 한도(1~" + ctx.getMaxSharesPerUser() + ")를 벗어났습니다."));
    }

    // DB 저장 전 인메모리 선점 집합으로 동일 사용자의 중복 청약을 빠르게 거절한다.
    if (!ctx.tryClaimUser(request.userId())) {
      return ResponseEntity.status(HttpStatus.CONFLICT)
          .body(
              new SubscribeResponse(
                  request.subscriptionId(),
                  "REJECTED",
                  SubscriptionErrorCode.DUPLICATE_USER,
                  "이미 청약한 사용자입니다."));
    }

    UUID subscriptionId =
        request.subscriptionId() != null ? request.subscriptionId() : UUID.randomUUID();
    long depositAmount = request.quantity() * ctx.getSharePrice();
    SubscriptionOrder order =
        new SubscriptionOrder(
            subscriptionId,
            ctx.getRunId(),
            request.userId(),
            request.quantity(),
            depositAmount,
            receivedAt);

    try {
      lifecycleManager.activeIntakeStrategy().accept(order);
      ctx.incrementAccepted();
      return ResponseEntity.status(HttpStatus.CREATED)
          .body(new SubscribeResponse(subscriptionId, "ACCEPTED", null, "청약이 접수되었습니다."));
    } catch (RuntimeException e) {
      // 저장/발행 단계에서 실패하면 선점을 되돌려 재시도가 거절되지 않게 한다.
      ctx.releaseClaimedUser(request.userId());
      throw e;
    }
  }

  record SubscribeRequest(UUID subscriptionId, String userId, long quantity) {}

  record SubscribeResponse(
      UUID subscriptionId, String status, SubscriptionErrorCode errorCode, String message) {}
}
