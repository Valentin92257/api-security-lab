package lab.shop.api;

import lab.shop.application.BusinessClock;
import lab.shop.application.ShopMode;
import lab.shop.logging.AccessLogFactory;
import lab.shop.logging.AccessLogProperties;
import lab.shop.logging.DetectorLogShipper;
import lab.shop.runtime.RuntimeProperties;
import lab.shop.runtime.RuntimeStateManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class RequestLoggingFilterTest {

    @Test
    @DisplayName("Восстанавливает предыдущее значение trace_id в MDC после обработки запроса")
    void restoresPreviousMdcAfterRequest() throws Exception {
        String id = UUID.randomUUID().toString();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/products");
        request.addHeader("X-Request-Id", id);
        RuntimeStateManager runtimeStateManager = new RuntimeStateManager(
                () -> ShopMode.PROTECTED,
                new RuntimeProperties("runtime-token", false, Duration.ofSeconds(1)),
                new BusinessClock(Clock.systemUTC())
        );
        RequestLoggingFilter filter = new RequestLoggingFilter(
                runtimeStateManager,
                mock(AccessLogFactory.class),
                new AccessLogProperties(8388608, List.of()),
                mock(DetectorLogShipper.class),
                "/api/v1"
        );
        MDC.put("trace_id", "outer");
        try {
            filter.doFilter(request, new MockHttpServletResponse(), (_, _) ->
                    assertThat(MDC.get("trace_id")).isEqualTo(id));
            assertThat(MDC.get("trace_id")).isEqualTo("outer");
        } finally {
            MDC.remove("trace_id");
        }
    }
}
