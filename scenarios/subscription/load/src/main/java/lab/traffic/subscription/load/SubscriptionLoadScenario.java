package lab.traffic.subscription.load;

import java.util.Map;
import java.util.UUID;
import lab.traffic.loadrunner.api.HttpMethod;
import lab.traffic.loadrunner.api.LoadRequest;
import lab.traffic.loadrunner.api.LoadScenario;
import lab.traffic.loadrunner.api.Outcome;
import lab.traffic.loadrunner.api.RequestKind;
import lab.traffic.loadrunner.api.ResponseClassifier;
import lab.traffic.loadrunner.api.ScenarioRunContext;

/** 5.2 공모주 청약 가상 사용자 부하 시나리오. */
public class SubscriptionLoadScenario implements LoadScenario {

  // 5.2 공모주 청약은 경합 실패(contention) 분류가 없으므로 409(마감/중복)를 포함한 모든 4xx 를 REJECTED 로 집계한다.
  private static final ResponseClassifier CLASSIFIER =
      response -> {
        if (response.isTransportError()) {
          return Outcome.FAILURE;
        }
        int code = response.statusCode();
        if (code >= 200 && code < 300) {
          return Outcome.SUCCESS;
        }
        if (code >= 400 && code < 500) {
          return Outcome.REJECTED;
        }
        return Outcome.FAILURE;
      };

  @Override
  public String scenarioId() {
    return "subscription";
  }

  @Override
  public void executeVirtualUser(ScenarioRunContext context, long userSequence) {
    if (context.isStopRequested()) {
      return;
    }
    long maxShares = longSetting(context.settings(), "maxSharesPerUser", 100L);
    long quantity = (userSequence % Math.max(1L, maxShares)) + 1L;
    String userId = "user-" + context.runId() + "-" + userSequence;
    String body =
        """
        {"subscriptionId":"%s","userId":"%s","quantity":%d}
        """
            .formatted(UUID.randomUUID(), userId, quantity)
            .strip();

    LoadRequest request =
        new LoadRequest(
            HttpMethod.POST,
            "/subscription/subscriptions",
            Map.of("Content-Type", "application/json"),
            body,
            RequestKind.PRIMARY,
            null);
    context.http().execute(request, CLASSIFIER);
  }

  private static long longSetting(Map<String, Object> settings, String key, long defaultValue) {
    if (settings == null) {
      return defaultValue;
    }
    Object raw = settings.get(key);
    if (raw instanceof Number number) {
      return number.longValue();
    }
    if (raw instanceof String text && !text.isBlank()) {
      try {
        return Long.parseLong(text.trim());
      } catch (NumberFormatException ignored) {
        return defaultValue;
      }
    }
    return defaultValue;
  }
}
