package lab.control.trial;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import lab.contracts.json.ContractJsonCodec;
import lab.control.fixture.FixtureGenerator;
import lab.control.fixture.model.CredentialPair;
import lab.control.fixture.model.FixtureManifest;
import lab.control.runner.BolaScenario;
import lab.control.runner.CredentialStuffingScenario;
import lab.control.runner.CredentialStuffingScenario.AttemptEvidence;
import lab.control.runner.GatewayTarget;
import lab.control.runner.RunContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AttackScenariosTest {
    private static final Instant BASE_TIME = Instant.parse("2026-10-25T12:00:00Z");

    private final ContractJsonCodec codec = new ContractJsonCodec();
    private final FixtureManifest manifest = new FixtureGenerator(codec).generate(42, BASE_TIME);
    private final BolaScenario bola = mock(BolaScenario.class);
    private final CredentialStuffingScenario credentialStuffing = mock(CredentialStuffingScenario.class);
    private final AttackScenarios scenarios = new AttackScenarios(bola, credentialStuffing);
    private final RunContext run = new RunContext(UUID.randomUUID(), UUID.randomUUID(), Duration.ofMinutes(1));

    @Test
    void keepsEveryAttemptOfTheEpisodeButExposesOnlyValidAccessCases() {
        AttackScenarios.Plan plan = scenarios.plan(List.of("CREDENTIAL_STUFFING"), manifest);
        List<CredentialPair> attempts = manifest.credentialStuffing().attempts();
        List<AttemptEvidence> executed = evidence(attempts);
        when(credentialStuffing.run(any(), any(), any())).thenReturn(executed);

        AttackScenarios.CredentialStuffingRun result = scenarios.run(run, GatewayTarget.VULNERABLE, plan);

        assertThat(result.attempts()).containsExactlyElementsOf(executed);
        assertThat(result.plannedAttempts()).isEqualTo(attempts.size());
        List<AttemptEvidence> expectedAccess = new ArrayList<>();
        for (int index = 0; index < attempts.size(); index++) {
            if (attempts.get(index).valid()) {
                expectedAccess.add(executed.get(index));
            }
        }
        assertThat(expectedAccess).hasSize(3);
        assertThat(result.validAttempts()).containsExactlyElementsOf(expectedAccess);
        List<Long> expectedVictims = attempts.stream().filter(CredentialPair::valid)
                .map(CredentialPair::userId).toList();
        assertThat(result.plannedVictims()).containsExactlyElementsOf(expectedVictims);
        verify(bola, never()).run(any(), any(), any());
    }

    @Test
    void returnsEmptyEvidenceWhenTheRunIsAlreadyStopped() {
        AttackScenarios.Plan plan = scenarios.plan(List.of("CREDENTIAL_STUFFING"), manifest);
        try {
            Thread.currentThread().interrupt();

            AttackScenarios.CredentialStuffingRun result = scenarios.run(run, GatewayTarget.VULNERABLE, plan);

            assertThat(result.attempts()).isEmpty();
            assertThat(result.validAttempts()).isEmpty();
            assertThat(result.plannedAttempts()).isEqualTo(manifest.credentialStuffing().attempts().size());
            assertThat(result.plannedVictims()).containsExactlyElementsOf(manifest.credentialStuffing().attempts()
                    .stream().filter(CredentialPair::valid).map(CredentialPair::userId).toList());
            verify(credentialStuffing, never()).run(any(), any(), any());
        } finally {
            Thread.interrupted();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"REPLAY", "INJECTION", "BUSINESS_LOGIC"})
    void rejectsUnsupportedPlans(String family) {
        assertThatThrownBy(() -> scenarios.plan(List.of("BOLA", family), manifest))
                .isInstanceOf(IllegalArgumentException.class);

        verify(bola, never()).run(any(), any(), any());
        verify(credentialStuffing, never()).run(any(), any(), any());
    }

    private List<AttemptEvidence> evidence(List<CredentialPair> attempts) {
        return attempts.stream()
                .map(pair -> new AttemptEvidence(pair.userId(), UUID.randomUUID(), pair.valid() ? 200 : 401,
                        null, null, null))
                .toList();
    }
}
