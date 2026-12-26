package lab.traffic.loadrunner;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** 가상 스레드 기반 부하 생성기(platform/load-runner) Spring Boot 진입점. */
@SpringBootApplication
public class LoadRunnerApplication {

  public static void main(String[] args) {
    SpringApplication.run(LoadRunnerApplication.class, args);
  }
}
