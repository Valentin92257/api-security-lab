package lab.shop.runtime;

import lab.contracts.common.model.Problem;
import lab.contracts.json.ContractJsonCodec;
import lab.contracts.runtime.model.RunSetup;
import lab.contracts.runtime.model.RuntimeStatus;
import lab.shop.api.security.JwtService;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@ActiveProfiles("protected")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class RuntimeApiControllerTest {

    private static final String RUNTIME_TOKEN = "test-runtime-service-token-0123456789";
    private static final Instant T0 = Instant.parse("2026-01-01T10:00:00Z");

    @LocalServerPort
    private int port;

    @Autowired
    private ContractJsonCodec codec;

    @Autowired
    private JwtService jwtService;

    private HttpClient client;

    protected RunSetup.ModeEnum expectedMode() {
        return RunSetup.ModeEnum.PROTECTED;
    }

    private RunSetup.ModeEnum oppositeMode() {
        return expectedMode() == RunSetup.ModeEnum.PROTECTED
                ? RunSetup.ModeEnum.VULNERABLE : RunSetup.ModeEnum.PROTECTED;
    }

    @BeforeAll
    void openClient() {
        client = HttpClient.newHttpClient();
    }

    @AfterAll
    void closeClient() {
        client.close();
    }

    @Test
    @DisplayName("Отклоняет запросы Runtime API без ServiceBearer, с чужим токеном и с пользовательским JWT (401)")
    void rejectsUnauthorizedRuntimeRequests() throws Exception {
        UUID runId = UUID.randomUUID();
        String path = "/internal/v1/runs/" + runId;

        HttpResponse<String> noAuth = client.send(
                request(path, null).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertProblem(noAuth, 401, Problem.CodeEnum.UNAUTHORIZED);
        assertThat(noAuth.headers().firstValue("WWW-Authenticate")).contains("Bearer");
        assertThat(noAuth.headers().firstValue("Cache-Control")).contains("no-store");

        HttpResponse<String> wrongToken = client.send(
                request(path, "wrong-token").GET().build(), HttpResponse.BodyHandlers.ofString());
        assertProblem(wrongToken, 401, Problem.CodeEnum.UNAUTHORIZED);

        String userJwt = jwtService.issue(42L);
        HttpResponse<String> withUserJwt = client.send(
                request(path, userJwt).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertProblem(withUserJwt, 401, Problem.CodeEnum.UNAUTHORIZED);
    }

    @Test
    @DisplayName("Выполняет prepare, get, open, close по контракту и отклоняет невалидный mode/UUID/Accept")
    void executesRuntimeApiLifecycleAndValidatesContract() throws Exception {
        // Невалидный UUID в пути -> 400 Problem.
        HttpResponse<String> badUuid = client.send(
                request("/internal/v1/runs/not-a-uuid", RUNTIME_TOKEN).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertProblem(badUuid, 400, Problem.CodeEnum.INVALID_REQUEST);

        // Неизвестный runId -> 404 Problem.
        HttpResponse<String> unknown = client.send(
                request("/internal/v1/runs/" + UUID.randomUUID(), RUNTIME_TOKEN).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertProblem(unknown, 404, Problem.CodeEnum.NOT_FOUND);

        UUID runId = UUID.randomUUID();
        String runPath = "/internal/v1/runs/" + runId;

        // Несовпадающий mode -> 409 Problem.
        HttpResponse<String> wrongMode = client.send(
                request(runPath, RUNTIME_TOKEN)
                        .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                        .PUT(HttpRequest.BodyPublishers.ofString(setupJson(oppositeMode())))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertProblem(wrongMode, 409, Problem.CodeEnum.CONFLICT);

        // Битый JSON тела RunSetup -> 400 Problem.
        HttpResponse<String> invalidSetup = client.send(
                request(runPath, RUNTIME_TOKEN)
                        .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                        .PUT(HttpRequest.BodyPublishers.ofString("{}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertProblem(invalidSetup, 400, Problem.CodeEnum.INVALID_REQUEST);

        // Неподдерживаемый Accept -> 406 Problem.
        HttpResponse<String> notAcceptable = client.send(
                request(runPath, RUNTIME_TOKEN)
                        .header("Accept", MediaType.TEXT_PLAIN_VALUE)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertProblem(notAcceptable, 406, Problem.CodeEnum.INVALID_REQUEST);

        // Корректный prepare -> 201 PREPARED.
        String validSetup = setupJson(expectedMode());
        HttpResponse<String> prepared = client.send(
                request(runPath, RUNTIME_TOKEN)
                        .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                        .PUT(HttpRequest.BodyPublishers.ofString(validSetup))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        RuntimeStatus preparedStatus = assertRuntimeStatus(prepared, 201, RuntimeStatus.StateEnum.PREPARED);
        assertThat(preparedStatus.getLastSequence()).isZero();

        // Повторный prepare -> 200.
        HttpResponse<String> preparedAgain = client.send(
                request(runPath, RUNTIME_TOKEN)
                        .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                        .PUT(HttpRequest.BodyPublishers.ofString(validSetup))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        RuntimeStatus replayedStatus = assertRuntimeStatus(preparedAgain, 200, RuntimeStatus.StateEnum.PREPARED);
        assertThat(replayedStatus.getInstanceId()).isEqualTo(preparedStatus.getInstanceId());

        // GET статуса -> 200.
        HttpResponse<String> fetched = client.send(
                request(runPath, RUNTIME_TOKEN).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertRuntimeStatus(fetched, 200, RuntimeStatus.StateEnum.PREPARED);

        // POST open -> 200 OPEN.
        HttpResponse<String> opened = client.send(
                request(runPath + "/open", RUNTIME_TOKEN).POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString());
        assertRuntimeStatus(opened, 200, RuntimeStatus.StateEnum.OPEN);

        // POST close -> 200 CLOSED.
        HttpResponse<String> closed = client.send(
                request(runPath + "/close", RUNTIME_TOKEN).POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString());
        assertRuntimeStatus(closed, 200, RuntimeStatus.StateEnum.CLOSED);

        // Повторный open после CLOSED -> 409.
        HttpResponse<String> reopen = client.send(
                request(runPath + "/open", RUNTIME_TOKEN).POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString());
        assertProblem(reopen, 409, Problem.CodeEnum.CONFLICT);
    }

    private HttpRequest.Builder request(String path, String bearerToken) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(5));
        if (bearerToken != null) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }
        return builder;
    }

    private String setupJson(RunSetup.ModeEnum mode) {
        RunSetup setup = new RunSetup(
                mode,
                OffsetDateTime.ofInstant(T0, ZoneOffset.UTC),
                OffsetDateTime.ofInstant(T0.plusSeconds(600), ZoneOffset.UTC)
        );
        return codec.writeAsString(setup);
    }

    private RuntimeStatus assertRuntimeStatus(HttpResponse<String> response,
                                              int expectedStatus,
                                              RuntimeStatus.StateEnum expectedState) {
        assertThat(response.statusCode()).isEqualTo(expectedStatus);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(response.headers().firstValue("Content-Type").orElseThrow())
                .startsWith(MediaType.APPLICATION_JSON_VALUE);
        RuntimeStatus status = codec.read(response.body(), RuntimeStatus.class);
        assertThat(status.getState()).isEqualTo(expectedState);
        return status;
    }

    private void assertProblem(HttpResponse<String> response, int expectedStatus, Problem.CodeEnum expectedCode) {
        assertThat(response.statusCode()).isEqualTo(expectedStatus);
        assertThat(response.headers().firstValue("Content-Type").orElseThrow())
                .startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        Problem problem = codec.read(response.body(), Problem.class);
        assertThat(problem.getStatus()).isEqualTo(expectedStatus);
        assertThat(problem.getCode()).isEqualTo(expectedCode);
        assertThat(problem.getRequestId()).isNotNull();
    }
}
