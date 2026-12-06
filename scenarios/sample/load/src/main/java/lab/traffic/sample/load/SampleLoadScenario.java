package lab.traffic.sample.load;

import lab.traffic.loadrunner.api.LoadRequest;
import lab.traffic.loadrunner.api.LoadScenario;
import lab.traffic.loadrunner.api.ResponseClassifier;
import lab.traffic.loadrunner.api.ScenarioRunContext;

/**
 * 스텁 시나리오({@code sample})의 가상 사용자 부하 코드(마일스톤 M2 B).
 */
public class SampleLoadScenario implements LoadScenario {

    @Override
    public String scenarioId() {
        return "sample";
    }

    @Override
    public void executeVirtualUser(ScenarioRunContext context, long userSequence) {
        if (context.isStopRequested()) {
            return;
        }
        context.http().execute(LoadRequest.get("/sample/hello"), ResponseClassifier.byHttpStatus());
    }
}
