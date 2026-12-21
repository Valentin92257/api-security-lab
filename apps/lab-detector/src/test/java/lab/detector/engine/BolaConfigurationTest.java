package lab.detector.engine;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import java.util.stream.Stream;

import lab.contracts.json.ContractJsonCodec;
import lab.detector.engine.AnalysisEngine.Observation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class BolaConfigurationTest {
    private static final ContractJsonCodec CODEC = new ContractJsonCodec();
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(RuleFamilyConfiguration.class, RuleBasedAnalysisEngine.class)
            .withBean(Clock.class, Clock::systemUTC);

    @Test
    void missingConfigurationKeepsOnlyDenialDetection() {
        context.run(app -> {
            var engine = app.getBean(AnalysisEngine.class);
            var incidents = engine.analyze(UUID.randomUUID(), Stream.of(
                    read(1, "/files/41", 403), read(2, "/files/42", 404), read(3, "/files/43", 404),
                    read(4, "/api/v1/users/8", 200), read(5, "/api/v1/orders/1", 200),
                    read(6, "/api/v1/orders/2", 200), read(7, "/api/v1/orders/3", 200)));
            assertThat(incidents).singleElement().satisfies(incident ->
                    assertThat(incident.getDescription()).contains("BOLA-01", "/files/{id}"));
        });
    }

    @Test
    void emptyResourceListDisablesSuccessfulReadChecks() {
        context.withPropertyValues("lab.detector.bola.resources=").run(app ->
                assertThat(app.getBean(BolaProperties.class).resources()).isEmpty());
    }

    @Test
    void enablesSuccessfulReadsOnlyOnTheConfiguredRoutes() {
        context.withPropertyValues(
                "lab.detector.bola.resources[0].route=/accounts/{id}",
                "lab.detector.bola.resources[0].check-self-access=true",
                "lab.detector.bola.resources[1].route=/payments/{id}",
                "lab.detector.bola.resources[1].check-successful-enumeration=true")
                .run(app -> {
                    var engine = app.getBean(AnalysisEngine.class);
                    var incidents = engine.analyze(UUID.randomUUID(), Stream.of(
                            read(1, "/accounts/7", 200), read(2, "/accounts/8", 200),
                            read(3, "/payments/41", 200), read(4, "/payments/42", 200),
                            read(5, "/payments/43", 200), read(6, "/api/v1/users/8", 200)));
                    assertThat(incidents).hasSize(2);
                    assertThat(incidents.getFirst().getDescription()).contains("BOLA-03", "/accounts/{id}");
                    assertThat(incidents.getFirst().getRequestIds()).containsExactly(new UUID(0, 2));
                    assertThat(incidents.getLast().getDescription()).contains("BOLA-02", "/payments/{id}");
                    assertThat(incidents.getLast().getRequestIds()).hasSize(3);
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"accounts/{id}", "/accounts/{userId}", "/accounts/7", "/{id}/files/{id}",
            "/accounts/{id}?full=true"})
    void invalidRoutePreventsStartup(String route) {
        context.withPropertyValues("lab.detector.bola.resources[0].route=" + route,
                "lab.detector.bola.resources[0].check-self-access=true")
                .run(app -> assertThat(app.getStartupFailure()).hasRootCauseInstanceOf(IllegalArgumentException.class));
    }

    @Test
    void duplicateRoutesPreventStartup() {
        context.withPropertyValues(
                "lab.detector.bola.resources[0].route=/files/{id}",
                "lab.detector.bola.resources[0].check-self-access=true",
                "lab.detector.bola.resources[1].route=/files/{id}",
                "lab.detector.bola.resources[1].check-successful-enumeration=true")
                .run(app -> assertThat(app.getStartupFailure()).hasRootCauseMessage("Duplicate BOLA route: /files/{id}"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void eachResourceRequiresExactlyOneCheck(boolean enabled) {
        context.withPropertyValues("lab.detector.bola.resources[0].route=/files/{id}",
                "lab.detector.bola.resources[0].check-self-access=" + enabled,
                "lab.detector.bola.resources[0].check-successful-enumeration=" + enabled)
                .run(app -> assertThat(app.getStartupFailure())
                        .hasRootCauseMessage("Enable exactly one BOLA check for /files/{id}"));
    }

    private static Observation read(int sequence, String path, int status) {
        var payload = CODEC.jsonMapper().createObjectNode().put("method", "GET").put("path", path)
                .put("status", status).put("user", 7).put("remote_addr", "192.0.2.1");
        return new Observation("SHOP", sequence, new UUID(0, sequence), Instant.EPOCH, payload);
    }
}
