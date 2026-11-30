package lab.shop.api;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(OutputCaptureExtension.class)
@ActiveProfiles("protected")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ExceptionLoggingTest {

    @LocalServerPort
    private int port;

    @Test
    void doesNotLogRequestContentEchoedByJsonParseErrors(CapturedOutput output) throws Exception {
        String id = UUID.randomUUID().toString();
        var response = send(request("/api/v1/auth/login", id).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"login\":\"buyer\",\"password\":UnquotedPass9}")));
        assertThat(response.statusCode()).isEqualTo(400);

        JsonNode event = exceptionLog(output, id);
        assertThat(event.get("message").asString()).isEqualTo("400 requestId=" + id + ": HttpMessageNotReadableException");
        assertThat(output.getOut()).doesNotContain("UnquotedPass9");
    }

    @Test
    void doesNotLogBearerTokenOfRejectedRequests(CapturedOutput output) throws Exception {
        String id = UUID.randomUUID().toString();
        String token = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiI0MiJ9.forged-signature-value";
        var response = send(request("/api/v1/cart", id).header("Authorization", "Bearer " + token).GET());
        assertThat(response.statusCode()).isEqualTo(401);

        assertThat(exceptionLog(output, id).get("message").asString()).startsWith("401 requestId=" + id + ": ");
        assertThat(output.getOut()).doesNotContain(token, "forged-signature-value");
    }

    @Test
    void keepsFixedTextsOfShopExceptions(CapturedOutput output) throws Exception {
        String id = UUID.randomUUID().toString();
        var response = send(request("/api/v1/auth/login", id).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"login\":\"x\",\"password\":\"short-pass\"}")));
        assertThat(response.statusCode()).isEqualTo(400);

        assertThat(exceptionLog(output, id).get("message").asString())
                .isEqualTo("400 requestId=" + id + ": login не соответствует [a-z0-9_]{3,32}");
        assertThat(output.getOut()).doesNotContain("short-pass");
    }

    private HttpRequest.Builder request(String path, String id) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(5)).header("X-Request-Id", id);
    }

    private static HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    /** Console output is the structured JSON the container writes; each line is one event. */
    private static JsonNode exceptionLog(CapturedOutput output, String id) {
        var json = new JsonMapper();
        List<JsonNode> events = output.getOut().lines().filter(line -> line.startsWith("{")).map(json::readTree)
                .filter(event -> "lab.api.exception".equals(event.path("logger_name").asString())
                        && event.path("message").asString().contains(id))
                .toList();
        assertThat(events).hasSize(1);
        return events.getFirst();
    }
}
