package lab.traffic.delivery.api;

import lab.traffic.delivery.internal.RunState;
import lab.traffic.delivery.repository.StoreRepository;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 가게 조회 API(§5.3 대상 서비스 API). 결제와 무관하지만 주문과 같은 DB 커넥션 풀을 써서 "번진 범위"를 드러낸다. 공통 지표에는 넣지 않는다(시나리오 지표
 * {@code storeLookupErrorRate}, {@code storeLookupP99}로 집계).
 */
@RestController
@RequestMapping("/delivery/stores")
class StoreController {

  private final RunState runState;
  private final StoreRepository storeRepository;

  StoreController(RunState runState, StoreRepository storeRepository) {
    this.runState = runState;
    this.storeRepository = storeRepository;
  }

  @GetMapping("/{storeId}")
  ResponseEntity<?> get(@PathVariable String storeId) {
    var run = runState.current().orElseThrow(() -> new IllegalStateException("준비된 실험이 없다"));
    return storeRepository
        .findById(run.runId(), storeId)
        .<ResponseEntity<?>>map(
            store ->
                ResponseEntity.ok(
                    new StoreResponse(
                        store.storeId(),
                        store.name(),
                        store.category(),
                        store.open(),
                        store.minOrderAmount(),
                        store.deliveryFee())))
        .orElseGet(() -> ResponseEntity.notFound().build());
  }

  record StoreResponse(
      String storeId,
      String name,
      String category,
      boolean open,
      int minOrderAmount,
      int deliveryFee) {}
}
