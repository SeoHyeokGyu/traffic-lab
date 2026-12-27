package lab.traffic.subscription.intake;

import java.util.UUID;
import java.util.concurrent.TimeUnit;
import lab.traffic.subscription.domain.ActiveRunContext;
import lab.traffic.subscription.domain.SubscriptionOrder;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** 전략 B: Kafka 발행(acks 확인) 후 응답, 컨슈머가 비동기 배치 저장. */
@Component
@RequiredArgsConstructor
public class KafkaIntakeStrategy implements IntakeStrategy {

  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private final ObjectProvider<KafkaTemplate<String, String>> kafkaTemplateProvider;
  private final KafkaSubscriptionConsumer consumer;

  @Override
  public String strategyId() {
    return "kafka";
  }

  @Override
  public void start(ActiveRunContext context) {
    consumer.start(context.getRunId());
  }

  @Override
  public void accept(SubscriptionOrder order) {
    KafkaTemplate<String, String> template = kafkaTemplateProvider.getIfAvailable();
    if (template == null) {
      throw new IllegalStateException("KafkaTemplate 이 구성되지 않았습니다.");
    }
    String payload = MAPPER.writeValueAsString(order);
    consumer.trackPublished(order.runId());
    try {
      // 브로커 발행(acks)이 확인된 뒤에만 접수 성공 응답을 보낸다(기능 명세 §5.2).
      template
          .send(KafkaTopicConfig.TOPIC_SUBSCRIPTION_ORDERS, order.userId(), payload)
          .get(5, TimeUnit.SECONDS);
    } catch (Exception e) {
      consumer.rollbackPublished(order.runId());
      if (e instanceof InterruptedException) {
        Thread.currentThread().interrupt();
      }
      throw new IllegalStateException("Kafka 발행에 실패했습니다: " + order.subscriptionId(), e);
    }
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
