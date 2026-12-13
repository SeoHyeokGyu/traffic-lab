package lab.traffic.subscription.intake;

import java.util.UUID;
import lab.traffic.subscription.domain.SubscriptionOrder;
import lab.traffic.subscription.persistence.SubscriptionRepository;
import org.springframework.stereotype.Component;

/**
 * Kafka 토픽에서 청약 접수를 배치로 읽어 DB 에 멱등 저장하는 컨슈머.
 *
 * <p>// TODO: spring-kafka 의존성 추가 후 @KafkaListener 배치 컨슈머로 구현한다.
 */
@Component
public class KafkaSubscriptionConsumer {

  private final SubscriptionRepository subscriptionRepository;

  public KafkaSubscriptionConsumer(SubscriptionRepository subscriptionRepository) {
    this.subscriptionRepository = subscriptionRepository;
  }

  public void enqueueStub(SubscriptionOrder order) {}

  public void awaitFlush(UUID runId) {}

  public long pendingCount() {
    return 0L;
  }

  public void reset(UUID runId) {}
}
