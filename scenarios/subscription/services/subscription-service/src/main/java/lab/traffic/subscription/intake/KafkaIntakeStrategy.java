package lab.traffic.subscription.intake;

import java.util.UUID;
import lab.traffic.subscription.domain.SubscriptionOrder;
import org.springframework.stereotype.Component;

/** 전략 B: Kafka 발행 확인 후 응답, 컨슈머가 비동기 배치 저장. */
@Component
public class KafkaIntakeStrategy implements IntakeStrategy {

  private final KafkaSubscriptionConsumer consumer;

  public KafkaIntakeStrategy(KafkaSubscriptionConsumer consumer) {
    this.consumer = consumer;
  }

  @Override
  public String strategyId() {
    return "kafka";
  }

  // TODO: KafkaTemplate 으로 발행(acks 확인)하고 컨슈머가 DB 에 저장한다.
  @Override
  public void accept(SubscriptionOrder order) {
    consumer.enqueueStub(order);
  }

  @Override
  public void awaitFlush(UUID runId) {
    consumer.awaitFlush(runId);
  }

  @Override
  public long pendingCount() {
    return consumer.pendingCount();
  }

  @Override
  public void reset(UUID runId) {
    consumer.reset(runId);
  }
}
