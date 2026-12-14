package lab.shop.secured;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lab.shop.api.RequestIds;
import lab.shop.api.ShopApiController;
import lab.shop.api.exception.BadRequestException;
import lab.shop.logging.DecisionLog;
import lab.shop.logging.DecisionLog.Decision;
import lab.shop.logging.DecisionLog.Kind;
import org.jspecify.annotations.NonNull;
import org.springframework.context.annotation.Profile;
import org.springframework.core.MethodParameter;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.io.IOException;
import java.lang.reflect.Method;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Защитная валидация HTTP-запросов Shop API в профиле {@code protected}:
 * отклоняет неизвестные и повторяющиеся query-параметры, а также тело в {@code GET}-запросах.
 */
@Component
@Profile("protected")
public class ProtectedRequestValidationInterceptor implements HandlerInterceptor {

    private static final String POLICY_ID = "shop.request-validation";

    private final Map<Method, Set<String>> allowedQueryParamsByMethod = new ConcurrentHashMap<>();

    @Override
    public boolean preHandle(@NonNull HttpServletRequest request,
                             @NonNull HttpServletResponse response,
                             @NonNull Object handler) throws IOException {
        if (!(handler instanceof HandlerMethod handlerMethod)
                || handlerMethod.getBeanType() != ShopApiController.class) {
            return true;
        }

        String requestId = RequestIds.resolve(request).toString();
        validateQueryParameters(request, handlerMethod, requestId);
        validateGetBody(request, requestId);

        return true;
    }

    private void validateQueryParameters(HttpServletRequest request,
                                         HandlerMethod handlerMethod,
                                         String requestId) {
        String queryString = request.getQueryString();
        if (queryString == null || queryString.isEmpty()) {
            return;
        }

        Set<String> allowedParams = allowedQueryParams(handlerMethod);
        if (allowedParams.isEmpty()) {
            DecisionLog.record(requestId, POLICY_ID, Kind.SECURITY, Decision.BLOCK, "UNKNOWN_QUERY_PARAM");
            throw new BadRequestException("Параметры query не поддерживаются для данного маршрута");
        }

        Set<String> seenParams = new HashSet<>();
        String[] segments = queryString.split("&", -1);
        for (String segment : segments) {
            if (segment.isEmpty()) {
                DecisionLog.record(requestId, POLICY_ID, Kind.SECURITY, Decision.BLOCK, "UNKNOWN_QUERY_PARAM");
                throw new BadRequestException("Недопустимый пустой параметр query");
            }
            int eqIndex = segment.indexOf('=');
            String rawName = eqIndex >= 0 ? segment.substring(0, eqIndex) : segment;
            String name = decodeParameterName(rawName, requestId);
            if (!allowedParams.contains(name)) {
                DecisionLog.record(requestId, POLICY_ID, Kind.SECURITY, Decision.BLOCK, "UNKNOWN_QUERY_PARAM");
                throw new BadRequestException("Неизвестный параметр query");
            }
            if (!seenParams.add(name)) {
                DecisionLog.record(requestId, POLICY_ID, Kind.SECURITY, Decision.BLOCK, "DUPLICATE_QUERY_PARAM");
                throw new BadRequestException("Повторяющийся параметр query");
            }
        }
    }

    private Set<String> allowedQueryParams(HandlerMethod handlerMethod) {
        return allowedQueryParamsByMethod.computeIfAbsent(handlerMethod.getMethod(), _ -> {
            Set<String> allowed = new HashSet<>();
            for (MethodParameter parameter : handlerMethod.getMethodParameters()) {
                RequestParam annotation = parameter.getParameterAnnotation(RequestParam.class);
                if (annotation != null) {
                    String name = !annotation.name().isEmpty() ? annotation.name() : annotation.value();
                    if (!name.isEmpty()) {
                        allowed.add(name);
                    }
                }
            }
            return Set.copyOf(allowed);
        });
    }

    private static String decodeParameterName(String rawName, String requestId) {
        try {
            return URLDecoder.decode(rawName, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException _) {
            DecisionLog.record(requestId, POLICY_ID, Kind.SECURITY, Decision.BLOCK, "UNKNOWN_QUERY_PARAM");
            throw new BadRequestException("Некорректное кодирование параметра query");
        }
    }

    private static void validateGetBody(HttpServletRequest request, String requestId) throws IOException {
        if (!"GET".equalsIgnoreCase(request.getMethod())) {
            return;
        }
        if (hasNonEmptyBody(request)) {
            DecisionLog.record(requestId, POLICY_ID, Kind.SECURITY, Decision.BLOCK, "UNEXPECTED_REQUEST_BODY");
            throw new BadRequestException("Для GET-запросов тело не предусмотрено");
        }
    }

    private static boolean hasNonEmptyBody(HttpServletRequest request) throws IOException {
        long contentLength = request.getContentLengthLong();
        if (contentLength > 0) {
            return true;
        }
        if (contentLength == 0) {
            return false;
        }
        return request.getInputStream().read() != -1;
    }
}
