package lab.shop.api;

import lab.shop.runtime.RuntimeServiceAccessFilter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class RequestIdsTest {

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    @DisplayName("Приоритет источников: атрибут Shop -> атрибут Runtime -> заголовок X-Request-Id")
    void resolvesInExpectedPriorityOrder() {
        UUID shopId = UUID.randomUUID();
        UUID runtimeId = UUID.randomUUID();
        UUID headerId = UUID.randomUUID();

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Request-Id", headerId.toString());
        assertThat(RequestIds.find(request)).contains(headerId);

        request.setAttribute(RuntimeServiceAccessFilter.REQUEST_ID, runtimeId.toString());
        assertThat(RequestIds.find(request)).contains(runtimeId);

        request.setAttribute(RequestLoggingFilter.REQUEST_ID, shopId.toString());
        assertThat(RequestIds.find(request)).contains(shopId);
    }

    @Test
    @DisplayName("resolve генерирует новый UUID при отсутствии или невалидном формате, а find возвращает пусто")
    void resolveFallsBackToRandomUuid() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Request-Id", "not-a-uuid");

        assertThat(RequestIds.find(request)).isEmpty();
        assertThat(RequestIds.resolve(request)).isNotNull();
    }

    @Test
    @DisplayName("find отклоняет неполный UUID и несколько заголовков X-Request-Id")
    void findRejectsShortUuidAndMultipleHeaders() {
        MockHttpServletRequest shortUuid = new MockHttpServletRequest();
        shortUuid.addHeader("X-Request-Id", "1-2-3-4-5");
        assertThat(RequestIds.find(shortUuid)).isEmpty();

        MockHttpServletRequest multiple = new MockHttpServletRequest();
        multiple.addHeader("X-Request-Id", UUID.randomUUID().toString());
        multiple.addHeader("X-Request-Id", UUID.randomUUID().toString());
        assertThat(RequestIds.find(multiple)).isEmpty();
    }

    @Test
    @DisplayName("current возвращает requestId из RequestContextHolder и пусто вне HTTP-контекста")
    void currentReadsFromRequestContextHolder() {
        assertThat(RequestIds.current()).isEmpty();

        UUID requestId = UUID.randomUUID();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(RequestLoggingFilter.REQUEST_ID, requestId.toString());
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

        assertThat(RequestIds.current()).contains(requestId);
    }
}
