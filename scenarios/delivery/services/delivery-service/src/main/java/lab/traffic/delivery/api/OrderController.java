package lab.traffic.delivery.api;

import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 주문 API(§5.3 대상 서비스 API, 부하 경로). 실험은 한 번에 하나만 돌아 runId 를 받지 않는다. */
@RestController
@RequestMapping("/delivery/orders")
class OrderController {

  private final OrderService orderService;

  OrderController(OrderService orderService) {
    this.orderService = orderService;
  }

  @PostMapping
  ResponseEntity<?> create() {
    var outcome = orderService.createOrder();
    return switch (outcome.kind()) {
      case COMPLETED ->
          ResponseEntity.status(HttpStatus.CREATED)
              .body(new OrderResponse(outcome.orderId(), "COMPLETED", null));
      case PAYMENT_FAILED ->
          ResponseEntity.status(HttpStatus.BAD_GATEWAY)
              .body(new OrderResponse(outcome.orderId(), "FAILED", outcome.code()));
      case PAYMENT_TIMEOUT ->
          ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT)
              .body(new OrderResponse(outcome.orderId(), "PAYMENT_UNKNOWN", outcome.code()));
    };
  }

  record OrderResponse(UUID orderId, String status, String code) {}
}
