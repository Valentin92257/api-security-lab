package lab.shop.api;

import jakarta.servlet.http.HttpServletRequest;
import lab.shop.runtime.RuntimeServiceAccessFilter;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Единая точка извлечения {@code X-Request-Id} из HTTP-запроса и текущего контекста запроса.
 */
@UtilityClass
public class RequestIds {

    private final String REQUEST_ID_HEADER = "X-Request-Id";

    /**
     * Извлекает идентификатор запроса из атрибутов фильтров или заголовка, либо генерирует новый UUID.
     */
    public UUID resolve(HttpServletRequest request) {
        return find(request).orElseGet(UUID::randomUUID);
    }

    /**
     * Извлекает идентификатор текущего HTTP-запроса из {@link RequestContextHolder}, если контекст активен.
     */
    public Optional<UUID> current() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
            return Optional.empty();
        }
        return find(attributes.getRequest());
    }

    /**
     * Извлекает идентификатор запроса без генерации случайного значения.
     */
    public Optional<UUID> find(HttpServletRequest request) {
        UUID fromShopFilter = parseUuidAttribute(request.getAttribute(RequestLoggingFilter.REQUEST_ID));
        if (fromShopFilter != null) {
            return Optional.of(fromShopFilter);
        }
        UUID fromRuntimeFilter = parseUuidAttribute(request.getAttribute(RuntimeServiceAccessFilter.REQUEST_ID));
        if (fromRuntimeFilter != null) {
            return Optional.of(fromRuntimeFilter);
        }
        List<String> headerValues = Collections.list(request.getHeaders(REQUEST_ID_HEADER));
        return headerValues.size() == 1 ? Optional.ofNullable(parseUuid(headerValues.getFirst())) : Optional.empty();
    }

    private @Nullable UUID parseUuidAttribute(@Nullable Object attribute) {
        return attribute instanceof String value ? parseUuid(value) : null;
    }

    private @Nullable UUID parseUuid(@Nullable String value) {
        if (value == null) {
            return null;
        }
        try {
            UUID parsed = UUID.fromString(value);
            return parsed.toString().equalsIgnoreCase(value) ? parsed : null;
        } catch (IllegalArgumentException _) {
            return null;
        }
    }
}
