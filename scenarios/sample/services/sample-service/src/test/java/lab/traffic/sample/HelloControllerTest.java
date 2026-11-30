package lab.traffic.sample;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.UnknownHostException;
import org.junit.jupiter.api.Test;

class HelloControllerTest {

    @Test
    void returnsConfiguredGreetingAndHostname() throws UnknownHostException {
        var response = new HelloController("hi").hello();

        assertThat(response.greeting()).isEqualTo("hi");
        assertThat(response.instance()).isNotBlank();
    }
}
