package lab.contracts.logging;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/** Boots the real logging system with the same settings the applications use. */
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(classes = SecretMaskingStructuredLoggingTest.Empty.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"logging.structured.format.console=logstash",
                "logging.structured.json.customizer=lab.contracts.logging.SecretMaskingJsonMembersCustomizer"})
class SecretMaskingStructuredLoggingTest {
    private static final Logger LOG = LoggerFactory.getLogger("lab.masking.test");
    private static final String JWT = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiI0MiJ9.c2lnbmF0dXJlLXNlY3JldC12YWx1ZQ";

    @Test
    void masksMessageKeyValuesMdcAndStackTrace(CapturedOutput output) {
        MDC.put("authorization", "Bearer mdc-secret-token");
        try {
            LOG.atWarn()
                    .addKeyValue("header", "Bearer kv-secret-token")
                    .addKeyValue("status", 401)
                    .setCause(new IllegalStateException("password=stack-secret"))
                    .log("login body {\"login\":\"buyer\",\"password\":\"message-secret\"} token " + JWT);
        } finally {
            MDC.remove("authorization");
        }

        JsonNode event = events(output).stream()
                .filter(node -> "lab.masking.test".equals(node.path("logger_name").asString()))
                .findFirst().orElseThrow();
        assertThat(event.toString()).doesNotContain("message-secret", "kv-secret-token", "mdc-secret-token",
                "stack-secret", JWT);
        assertThat(event.get("message").asString()).contains("\"login\":\"buyer\"", "\"password\":\"***\"");
        assertThat(event.get("header").asString()).isEqualTo("Bearer ***");
        assertThat(event.get("status").asInt()).isEqualTo(401);
        assertThat(event.get("stack_trace").asString()).contains("IllegalStateException", "password=***");
    }

    private static List<JsonNode> events(CapturedOutput output) {
        var json = new JsonMapper();
        return output.getOut().lines().filter(line -> line.startsWith("{")).map(json::readTree).toList();
    }

    @Configuration(proxyBeanMethods = false)
    static class Empty {
    }
}
