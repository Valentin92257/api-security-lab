package lab.shop.api;

import lab.contracts.shop.model.User;
import lab.shop.api.exception.NotFoundException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;

import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ActiveProfiles("protected")
class GetUserEndpointTest extends AbstractShopEndpointTest {

    private static final long CURRENT_USER_ID = 1L;

    @Test
    @DisplayName("GET /users/{userId} возвращает 200 и поля User")
    void profileIsReturned() throws Exception {
        when(userService.getUser(CURRENT_USER_ID))
                .thenReturn(new User(CURRENT_USER_ID, "user1", "User 1", "user1@example.com"));

        HttpResponse<String> response = get("/users/" + CURRENT_USER_ID, tokenFor(CURRENT_USER_ID));

        JsonNode body = assertJsonResponse(response, 200, "User");
        assertThat(body.get("id").asLong()).isEqualTo(CURRENT_USER_ID);
        assertThat(body.get("login").asString()).isEqualTo("user1");
        assertThat(body.get("email").asString()).isEqualTo("user1@example.com");
    }

    @Test
    @DisplayName("NotFoundException из сервиса возвращается как 404 NOT_FOUND")
    void absentProfileIsNotFound() throws Exception {
        when(userService.getUser(CURRENT_USER_ID)).thenThrow(new NotFoundException("Пользователь не найден"));

        HttpResponse<String> response = get("/users/" + CURRENT_USER_ID, tokenFor(CURRENT_USER_ID));

        assertProblem(response, 404, "NOT_FOUND");
    }

    @Test
    @DisplayName("Нечисловой userId возвращает 400 INVALID_REQUEST до вызова сервиса")
    void malformedIdReturnsBadRequest() throws Exception {
        HttpResponse<String> response = get("/users/not-a-number", tokenFor(CURRENT_USER_ID));

        assertProblem(response, 400, "INVALID_REQUEST");
        verifyNoInteractions(userService);
    }

    @Test
    @DisplayName("Без токена: 401 с WWW-Authenticate, до сервиса запрос не доходит")
    void withoutTokenIsUnauthorized() throws Exception {
        HttpResponse<String> response = get("/users/" + CURRENT_USER_ID, null);

        assertProblem(response, 401, "UNAUTHORIZED");
        assertThat(response.headers().firstValue("WWW-Authenticate")).contains("Bearer");
        verifyNoInteractions(userService);
    }

    @Test
    @DisplayName("Неожиданная ошибка сервиса возвращает 500 Problem без внутренних подробностей")
    void unexpectedFailureDoesNotExposeDetails() throws Exception {
        when(userService.getUser(CURRENT_USER_ID))
                .thenThrow(new IllegalStateException("private-database-details"));

        HttpResponse<String> response = get("/users/" + CURRENT_USER_ID, tokenFor(CURRENT_USER_ID));

        assertProblem(response, 500, "INTERNAL_ERROR");
        assertThat(response.body()).doesNotContain("private-database-details", "IllegalStateException", "stackTrace");
    }
}
