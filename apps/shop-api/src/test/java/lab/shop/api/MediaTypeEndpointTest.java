package lab.shop.api;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.test.context.ActiveProfiles;

import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.stream.Stream;

import static org.mockito.Mockito.verifyNoInteractions;

/** Media type negotiation is the same for every operation, so it is checked once for all nine. */
@ActiveProfiles("protected")
class MediaTypeEndpointTest extends AbstractShopEndpointTest {

    static Stream<Arguments> operations() {
        return Stream.concat(operationsWithBody(), Stream.of(
                Arguments.of("GET", "/users/1"),
                Arguments.of("GET", "/products?q=lamp"),
                Arguments.of("GET", "/cart"),
                Arguments.of("GET", "/orders/1")));
    }

    static Stream<Arguments> operationsWithBody() {
        return Stream.of(
                Arguments.of("POST", "/auth/register"),
                Arguments.of("POST", "/auth/login"),
                Arguments.of("PUT", "/cart/items/1"),
                Arguments.of("PUT", "/cart/coupon"),
                Arguments.of("POST", "/orders"));
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("operations")
    @DisplayName("Неподдерживаемый Accept возвращает 406 до вызова сервиса")
    void unsupportedAcceptReturns406(String method, String path) throws Exception {
        HttpRequest.Builder request = request(path, tokenFor(1)).header("Accept", "text/plain");
        boolean withBody = operationsWithBody().anyMatch(op -> op.get()[1].equals(path));
        if (withBody) {
            request.header("Content-Type", "application/json");
        }
        HttpResponse<String> response = send(withIdempotencyKey(request, path)
                .method(method, withBody ? HttpRequest.BodyPublishers.ofString("{}")
                        : HttpRequest.BodyPublishers.noBody()));

        assertProblem(response, 406, "INVALID_REQUEST");
        verifyNoServiceCalls();
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("operationsWithBody")
    @DisplayName("Неподдерживаемый Content-Type возвращает 415 до вызова сервиса")
    void unsupportedContentTypeReturns415(String method, String path) throws Exception {
        HttpResponse<String> response = send(withIdempotencyKey(request(path, tokenFor(1)), path)
                .header("Content-Type", "text/plain")
                .method(method, HttpRequest.BodyPublishers.ofString("plain text")));

        assertProblem(response, 415, "INVALID_REQUEST");
        verifyNoServiceCalls();
    }

    private static HttpRequest.Builder withIdempotencyKey(HttpRequest.Builder request, String path) {
        return path.equals("/orders") ? request.header("Idempotency-Key", "media-type-check-key") : request;
    }

    private void verifyNoServiceCalls() {
        verifyNoInteractions(authService, userService, productService, cartService, orderService);
    }
}
