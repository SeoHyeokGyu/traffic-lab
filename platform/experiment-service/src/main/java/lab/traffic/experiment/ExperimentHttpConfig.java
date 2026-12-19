package lab.traffic.experiment;

import java.net.http.HttpClient;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** 대상 서비스 · load-runner 를 부르는 RestClient. 응답하지 않는 상대에 실험 스레드가 묶이지 않게 제한 시간을 둔다. */
@Configuration
@EnableConfigurationProperties(ExperimentProperties.class)
class ExperimentHttpConfig {

  @Bean
  RestClient experimentRestClient(ExperimentProperties properties) {
    return restClient(properties);
  }

  static RestClient restClient(ExperimentProperties properties) {
    HttpClient httpClient =
        HttpClient.newBuilder().connectTimeout(properties.connectTimeout()).build();
    JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
    requestFactory.setReadTimeout(properties.readTimeout());
    return RestClient.builder().requestFactory(requestFactory).build();
  }
}
