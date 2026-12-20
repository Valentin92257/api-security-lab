package lab.shop.api;

import lab.contracts.shop.model.LoginRequest;
import lab.contracts.shop.model.LoginResult;
import lab.contracts.shop.model.RegisterRequest;
import lab.contracts.shop.model.User;
import lab.shop.api.exception.*;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;

import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ActiveProfiles("protected")
class AuthEndpointTest extends AbstractShopEndpointTest {

    @Test
    @DisplayName("Успешная регистрация возвращает 201 и пользователя")
    void registerReturnsCreatedUser() throws Exception {
        when(authService.register(any(RegisterRequest.class)))
                .thenReturn(new User(1L, "alice", "Alice", "alice@example.com"));

        HttpResponse<String> response = post("/auth/register",
                new RegisterRequest("alice", "password123", "Alice", "alice@example.com"));

        JsonNode body = assertJsonResponse(response, 201, "User");
        assertThat(body.get("login").asString()).isEqualTo("alice");
        assertThat(body.get("id").asLong()).isEqualTo(1L);
    }

    @Test
    @DisplayName("Регистрация с занятым login/email возвращает 409")
    void registerWithDuplicateReturnsConflict() throws Exception {
        when(authService.register(any(RegisterRequest.class)))
                .thenThrow(new ConflictException("Логин или email уже заняты", new RuntimeException()));

        HttpResponse<String> response = post("/auth/register",
                new RegisterRequest("alice", "password123", "Alice", "alice@example.com"));

        assertProblem(response, 409, "CONFLICT");
    }

    @Test
    @DisplayName("Регистрация с нарушением формата полей возвращает 400")
    void registerWithInvalidDataReturnsBadRequest() throws Exception {
        when(authService.register(any(RegisterRequest.class)))
                .thenThrow(new BadRequestException("login не указан"));

        HttpResponse<String> response = post("/auth/register",
                new RegisterRequest("", "password123", "Alice", "alice@example.com"));

        assertProblem(response, 400, "INVALID_REQUEST");
    }

    @Test
    @DisplayName("Успешный вход возвращает 200 и токен")
    void loginReturnsToken() throws Exception {
        when(authService.login(any(LoginRequest.class), anyString(), any()))
                .thenReturn(new LoginResult("token-value", LoginResult.TokenTypeEnum.BEARER, 900));

        HttpResponse<String> response = post("/auth/login", new LoginRequest("alice", "password123"));

        JsonNode body = assertJsonResponse(response, 200, "LoginResult");
        assertThat(body.get("accessToken").asString()).isEqualTo("token-value");
        assertThat(body.get("tokenType").asString()).isEqualTo("Bearer");
    }

    @Test
    @DisplayName("Неверные credentials возвращают 401 без раскрытия причины в теле")
    void loginWithWrongCredentialsReturnsUnauthorized() throws Exception {
        when(authService.login(any(LoginRequest.class), anyString(), any()))
                .thenThrow(new UnauthorizedException("Неверный логин или пароль"));

        HttpResponse<String> response = post("/auth/login", new LoginRequest("alice", "wrong-password"));

        assertProblem(response, 401, "UNAUTHORIZED");
        assertThat(response.body()).doesNotContain("Неверный логин или пароль");
    }

    @Test
    @DisplayName("Превышение лимита входа возвращает 429 RATE_LIMITED и Retry-After")
    void loginRateLimitedReturnsRetryAfter() throws Exception {
        when(authService.login(any(LoginRequest.class), anyString(), any()))
                .thenThrow(new RateLimitedException(7));

        HttpResponse<String> response = post("/auth/login", new LoginRequest("alice", "password123"));

        assertProblem(response, 429, "RATE_LIMITED");
        assertThat(response.headers().firstValue("Retry-After")).contains("7");
    }

    @Test
    @DisplayName("Исчерпание ресурса лимитера возвращает 503 UNAVAILABLE")
    void loginLimiterUnavailableReturnsServiceUnavailable() throws Exception {
        when(authService.login(any(LoginRequest.class), anyString(), any()))
                .thenThrow(new ServiceUnavailableException("Login limiter key budget exhausted"));

        HttpResponse<String> response = post("/auth/login", new LoginRequest("alice", "password123"));

        assertProblem(response, 503, "UNAVAILABLE");
    }

    @Test
    @DisplayName("register и login не требуют токена (security: [] в схеме)")
    void registerAndLoginDoNotRequireAuthorizationHeader() throws Exception {
        when(authService.register(any(RegisterRequest.class)))
                .thenReturn(new User(1L, "alice", "Alice", "alice@example.com"));
        when(authService.login(any(LoginRequest.class), anyString(), any()))
                .thenReturn(new LoginResult("token-value", LoginResult.TokenTypeEnum.BEARER, 900));

        HttpResponse<String> registerResponse = post("/auth/register",
                new RegisterRequest("alice", "password123", "Alice", "alice@example.com"));
        HttpResponse<String> loginResponse = post("/auth/login",
                new LoginRequest("alice", "password123"));

        assertJsonResponse(registerResponse, 201, "User");
        assertJsonResponse(loginResponse, 200, "LoginResult");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{",
            "{\"login\":123,\"password\":\"secret\"}",
            "{\"login\":\"alice\",\"password\":\"secret\",\"extra\":true}",
            "{\"login\":\"alice\",\"login\":\"other\",\"password\":\"secret\"}",
            "{\"login\":\"alice\",\"password\":\"secret\"} {}"
    })
    @EmptySource
    @DisplayName("Некорректный JSON login отклоняется до вызова сервиса в обоих режимах")
    void invalidLoginJsonDoesNotReachService(String body) throws Exception {
        HttpResponse<String> response = send(request("/auth/login", null)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)));

        assertProblem(response, 400, "INVALID_REQUEST");
        verifyNoInteractions(authService);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{",
            "{\"login\":123,\"password\":\"password123\",\"name\":\"Alice\",\"email\":\"alice@example.com\"}",
            "{\"login\":\"alice\",\"password\":\"password123\",\"name\":\"Alice\",\"email\":\"alice@example.com\",\"role\":\"admin\"}",
            "{\"login\":\"alice\",\"login\":\"bob\",\"password\":\"password123\",\"name\":\"Alice\",\"email\":\"alice@example.com\"}",
            "{\"login\":\"alice\",\"password\":\"password123\",\"name\":\"Alice\",\"email\":\"alice@example.com\"} {}"
    })
    @EmptySource
    @DisplayName("Некорректный JSON register отклоняется до вызова сервиса в обоих режимах")
    void invalidRegisterJsonDoesNotReachService(String body) throws Exception {
        HttpResponse<String> response = send(request("/auth/register", null)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)));

        assertProblem(response, 400, "INVALID_REQUEST");
        verifyNoInteractions(authService);
    }
}
