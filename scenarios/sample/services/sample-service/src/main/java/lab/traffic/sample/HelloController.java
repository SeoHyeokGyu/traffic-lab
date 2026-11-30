package lab.traffic.sample;

import java.net.InetAddress;
import java.net.UnknownHostException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HelloController {

    private final String greeting;
    private final String instance;

    public HelloController(@Value("${sample.greeting}") String greeting) throws UnknownHostException {
        this.greeting = greeting;
        this.instance = InetAddress.getLocalHost().getHostName();
    }

    @GetMapping("/hello")
    public HelloResponse hello() {
        return new HelloResponse(greeting, instance);
    }

    public record HelloResponse(String greeting, String instance) {
    }
}
