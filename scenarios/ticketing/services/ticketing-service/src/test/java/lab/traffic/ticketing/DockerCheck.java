package lab.traffic.ticketing;

import org.testcontainers.DockerClientFactory;

/** PostgreSQL 테스트를 돌릴지 정한다. CI 에서는 늘 돌려 Docker 가 없으면 건너뛰지 않고 실패하게 한다. 로컬은 Docker 가 있을 때만. */
public final class DockerCheck {

  private DockerCheck() {}

  public static boolean enabled() {
    return System.getenv("CI") != null || DockerClientFactory.instance().isDockerAvailable();
  }
}
