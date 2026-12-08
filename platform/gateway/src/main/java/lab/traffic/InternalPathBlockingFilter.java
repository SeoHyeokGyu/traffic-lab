package lab.traffic;

import java.util.Arrays;
import java.util.Locale;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * 시나리오 계약(/internal/scenario/**)은 experiment-service 만 대상 서비스에 바로 부른다. 부하용 Gateway 로는 넘기지 않는다.
 * 라우트가 StripPrefix 로 앞 경로를 떼므로 /ticketing/internal/... 이 대상 서비스의 /internal/... 이 된다.
 * Path 조건으로 막으면 /ticketing//internal/... 이나 /ticketing/./internal/... 으로 빠져나가서, 디코드한 경로의 조각을 본다.
 */
@Component
class InternalPathBlockingFilter implements GlobalFilter, Ordered {

    private static final String INTERNAL_SEGMENT = "internal";

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (isInternal(exchange.getRequest().getURI().getPath())) {
            exchange.getResponse().setStatusCode(HttpStatus.NOT_FOUND);
            return exchange.getResponse().setComplete();
        }
        return chain.filter(exchange);
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    static boolean isInternal(String decodedPath) {
        if (decodedPath == null) {
            return false;
        }
        return Arrays.stream(decodedPath.split("/"))
                .map(segment -> segment.split(";", 2)[0].toLowerCase(Locale.ROOT))
                .anyMatch(INTERNAL_SEGMENT::equals);
    }
}
