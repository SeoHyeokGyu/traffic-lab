package lab.traffic.ticketing.load;

import java.util.Map;

/** 가상 사용자가 쓰는 설정. 기본값은 manifest 와 같다. 실험이 값을 비워 두면 대상 서비스도 manifest 기본값을 쓴다. */
record LoadPlan(
    int seatCount,
    boolean frontHeavy,
    long paymentDelayMinMillis,
    long paymentDelayMaxMillis,
    int reselectLimit,
    int unpaidPercent) {

  static LoadPlan from(Map<String, Object> settings) {
    return new LoadPlan(
        intSetting(settings, "seatCount", 500),
        "front-heavy".equals(settings.getOrDefault("seatDistribution", "front-heavy")),
        intSetting(settings, "paymentDelayMinMillis", 1000),
        intSetting(settings, "paymentDelayMaxMillis", 3000),
        intSetting(settings, "reselectLimit", 3),
        intSetting(settings, "unpaidRatio", 20));
  }

  private static int intSetting(Map<String, Object> settings, String id, int defaultValue) {
    return settings.get(id) instanceof Number number ? number.intValue() : defaultValue;
  }
}
