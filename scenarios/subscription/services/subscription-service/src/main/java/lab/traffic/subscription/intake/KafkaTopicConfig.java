package lab.traffic.subscription.intake;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/** Kafka 브로커 자동 생성이 꺼져 있으므로(compose.datastores.yaml), 서비스 기동 시 청약 토픽을 선언한다. */
@Configuration
class KafkaTopicConfig {

  static final String TOPIC_SUBSCRIPTION_ORDERS = "subscription-orders";

  @Bean
  NewTopic subscriptionOrdersTopic() {
    return TopicBuilder.name(TOPIC_SUBSCRIPTION_ORDERS).partitions(3).replicas(1).build();
  }
}
