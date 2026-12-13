package lab.traffic.subscription.api;

import lab.traffic.subscription.internal.RunLifecycleManager;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 부하 대상 API (Gateway -> /subscription/**). */
@RestController
@RequestMapping("/subscriptions")
class SubscriptionController {

  private final RunLifecycleManager lifecycleManager;

  SubscriptionController(RunLifecycleManager lifecycleManager) {
    this.lifecycleManager = lifecycleManager;
  }

  // TODO: 청약 신청 요청(마감·한도·중복 검증 후 선택된 IntakeStrategy 로 위임)을 구현한다.
  @PostMapping
  ResponseEntity<Void> subscribe() {
    return ResponseEntity.status(HttpStatus.NOT_IMPLEMENTED).build();
  }
}
