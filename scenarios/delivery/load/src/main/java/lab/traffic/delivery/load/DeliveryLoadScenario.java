package lab.traffic.delivery.load;

import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import lab.traffic.loadrunner.api.HttpMethod;
import lab.traffic.loadrunner.api.LoadRequest;
import lab.traffic.loadrunner.api.LoadScenario;
import lab.traffic.loadrunner.api.Outcome;
import lab.traffic.loadrunner.api.ResponseClassifier;
import lab.traffic.loadrunner.api.ScenarioRunContext;

/**
 * 5.3 가상 사용자 흐름(기능 명세 §5.3, §5.3 빈칸 점검 #13). 초당 요청 수 고정에서는 요청 하나가 도착 하나이고, 설정한 비율로 주문 또는 가게 조회 중
 * 하나를 보낸다. 가게는 고르게 고른다.
 */
public class DeliveryLoadScenario implements LoadScenario {

  /**
   * 주문 응답 분류(§5.3 대상 서비스 API). 503 은 서킷브레이커 · 벌크헤드 전략의 거절이고, 502 · 504 는 실패다 — 상태 코드 하나로 분류가 갈리므로
   * 기본 {@link ResponseClassifier#byHttpStatus()}를 쓰지 않는다(그 기본값은 503 을 FAILURE 로 본다).
   */
  private static final ResponseClassifier ORDER_CLASSIFIER =
      response -> {
        if (response.isTransportError()) {
          return Outcome.FAILURE;
        }
        return switch (response.statusCode()) {
          case 201 -> Outcome.SUCCESS;
          case 503 -> Outcome.REJECTED;
          default -> Outcome.FAILURE;
        };
      };

  @Override
  public String scenarioId() {
    return "delivery";
  }

  @Override
  public void executeVirtualUser(ScenarioRunContext context, long userSequence) {
    if (context.isStopRequested()) {
      return;
    }
    var settings = context.settings();
    var storeCount = intSetting(settings, "storeCount", 100);
    var storeLookupRatioPercent = intSetting(settings, "storeLookupRatioPercent", 50);

    if (ThreadLocalRandom.current().nextInt(100) < storeLookupRatioPercent) {
      var storeId = "s-%03d".formatted(ThreadLocalRandom.current().nextInt(1, storeCount + 1));
      context
          .http()
          .execute(
              LoadRequest.auxiliary(HttpMethod.GET, "/delivery/stores/" + storeId, "store-lookup"),
              ResponseClassifier.byHttpStatus());
    } else {
      context.http().execute(LoadRequest.post("/delivery/orders", "{}"), ORDER_CLASSIFIER);
    }
  }

  private static int intSetting(Map<String, Object> settings, String key, int fallback) {
    return settings.get(key) instanceof Number n ? n.intValue() : fallback;
  }
}
