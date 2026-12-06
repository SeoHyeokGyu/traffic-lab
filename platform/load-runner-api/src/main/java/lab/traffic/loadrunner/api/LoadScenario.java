package lab.traffic.loadrunner.api;

/**
 * {@link java.util.ServiceLoader}로 탐색되는 가상 사용자 시나리오 SPI(결정 018).
 */
public interface LoadScenario {

    /**
     * 대상 시나리오의 manifest {@code scenarioId}와 일치하는 식별자.
     */
    String scenarioId();

    /**
     * 가상 사용자 한 명(또는 열린 모델의 단일 도착 단위)의 요청 흐름을 실행한다.
     */
    void executeVirtualUser(ScenarioRunContext context, long userSequence) throws InterruptedException;
}
