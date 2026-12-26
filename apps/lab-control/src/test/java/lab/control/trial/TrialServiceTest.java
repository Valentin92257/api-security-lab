package lab.control.trial;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import lab.control.result.StepResultRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TrialServiceTest {
    private static final OffsetDateTime CREATED = OffsetDateTime.parse("2026-12-14T12:00:00Z");
    private static final OffsetDateTime BASE = OffsetDateTime.parse("2026-12-01T08:30:00.123456Z");

    private final TrialRepository repository = mock(TrialRepository.class);
    private final TrialExecution execution = mock(TrialExecution.class);
    private final AttackScenarios attacks = mock(AttackScenarios.class);
    private final TrialService service = new TrialService(repository, execution, attacks,
            mock(StepResultRepository.class));

    @BeforeEach
    void startSynchronization() {
        TransactionSynchronizationManager.initSynchronization();
    }

    @AfterEach
    void clearSynchronization() {
        TransactionSynchronizationManager.clearSynchronization();
    }

    @Test
    void storesRequestedNameAndDataVersion() {
        when(attacks.supportedFamilies()).thenReturn(Set.of("BOLA"));
        when(repository.lockSlot()).thenReturn(Optional.empty());
        when(repository.findRequest(any())).thenReturn(Optional.empty());
        when(repository.insert(any(), any(), eq(42), any(), eq(42), eq("Ночной прогон"), eq(BASE)))
                .thenReturn(snapshot("Ночной прогон", BASE));

        var result = service.create(UUID.randomUUID(), List.of("BOLA"), 42, "Ночной прогон", BASE);

        assertThat(result.replayed()).isFalse();
        assertThat(result.trial().businessTimeBase()).isEqualTo(BASE);
        verify(repository).insert(any(), eq(List.of("BOLA")), eq(42), any(), eq(42), eq("Ночной прогон"), eq(BASE));
    }

    @Test
    void keepsCreationTimeWhenDataVersionIsNotRequested() {
        when(attacks.supportedFamilies()).thenReturn(Set.of("BOLA"));
        when(repository.lockSlot()).thenReturn(Optional.empty());
        when(repository.findRequest(any())).thenReturn(Optional.empty());
        when(repository.insert(any(), any(), eq(42), any(), eq(42), eq(null), eq(null)))
                .thenReturn(snapshot(null, null));

        var result = service.create(UUID.randomUUID(), List.of("BOLA"), 42, null, null);

        assertThat(result.trial().businessTimeBase()).isEqualTo(CREATED);
    }

    @Test
    void replaysTheSameRequest() {
        UUID key = UUID.randomUUID();
        when(repository.lockSlot()).thenReturn(Optional.of(UUID.randomUUID()));
        when(repository.findRequest(key)).thenReturn(Optional.of(snapshot("Ночной прогон", BASE)));

        var result = service.create(key, List.of("BOLA"), 42, "Ночной прогон",
                BASE.withOffsetSameInstant(ZoneOffset.ofHours(3)));

        assertThat(result.replayed()).isTrue();
    }

    @Test
    void rejectsReplayWithAnotherNameOrDataVersion() {
        UUID key = UUID.randomUUID();
        when(repository.lockSlot()).thenReturn(Optional.of(UUID.randomUUID()));
        when(repository.findRequest(key)).thenReturn(Optional.of(snapshot("Ночной прогон", BASE)));

        assertThatThrownBy(() -> service.create(key, List.of("BOLA"), 42, "Другой прогон", BASE))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThatThrownBy(() -> service.create(key, List.of("BOLA"), 42, "Ночной прогон", BASE.plusSeconds(1)))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThatThrownBy(() -> service.create(key, List.of("BOLA"), 42, null, BASE))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
    }

    private static TrialSnapshot snapshot(String requestedName, OffsetDateTime requestedBusinessTimeBase) {
        return new TrialSnapshot(UUID.randomUUID(), List.of("BOLA"), 42, 42, "PREPARING", CREATED, 0, 0, false,
                null, requestedName, requestedBusinessTimeBase);
    }
}
