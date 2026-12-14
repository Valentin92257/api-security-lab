package lab.control.trial;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import lab.control.fixture.model.FixtureManifest;
import lab.control.fixture.model.FixtureOrder;
import lab.control.runner.BolaScenario;
import lab.control.runner.CredentialStuffingScenario;
import lab.control.runner.GatewayTarget;
import lab.control.runner.RunContext;
import org.springframework.stereotype.Component;

/**
 * Строит планы атакующих сценариев из фикстур по выбранным families trial
 * и исполняет их внутри прогона через общий StepExecutor/RunContext.
 */
@Component
public class AttackScenarios {
    private static final Set<String> SUPPORTED_FAMILIES = Set.of("BOLA", "CREDENTIAL_STUFFING");
    private final BolaScenario bolaScenario;
    private final CredentialStuffingScenario credentialStuffingScenario;

    public AttackScenarios(BolaScenario bolaScenario, CredentialStuffingScenario credentialStuffingScenario) {
        this.bolaScenario = bolaScenario;
        this.credentialStuffingScenario = credentialStuffingScenario;
    }

    public Plan plan(List<String> families, FixtureManifest manifest) {
        BolaScenario.BolaPlan bola = null;
        List<CredentialStuffingScenario.LoginAttempt> credentialStuffing = null;
        List<Integer> csValidAttemptIndexes = List.of();
        long plannedSteps = 0;
        for (String family : families) {
            switch (family) {
                case "BOLA" -> {
                    if (bola != null) {
                        continue;
                    }
                    var fixture = manifest.bola();
                    bola = new BolaScenario.BolaPlan(fixture.attacker().id(), fixture.attacker().login(),
                            fixture.attacker().password(), fixture.attackerOwnOrder().id(), fixture.missingOrderId(),
                            fixture.victimOrders().stream().map(FixtureOrder::id).toList());
                    plannedSteps += 1L + bola.victimOrderIds().size() + 2L;
                }
                case "CREDENTIAL_STUFFING" -> {
                    if (credentialStuffing != null) {
                        continue;
                    }
                    var fixture = manifest.credentialStuffing();
                    List<CredentialStuffingScenario.LoginAttempt> attempts = new ArrayList<>(fixture.attempts().size());
                    List<Integer> validIndexes = new ArrayList<>();
                    for (int i = 0; i < fixture.attempts().size(); i++) {
                        var attempt = fixture.attempts().get(i);
                        attempts.add(new CredentialStuffingScenario.LoginAttempt(
                                attempt.userId(), attempt.login(), attempt.password()));
                        if (attempt.valid()) {
                            validIndexes.add(i);
                        }
                    }
                    credentialStuffing = List.copyOf(attempts);
                    csValidAttemptIndexes = List.copyOf(validIndexes);
                    plannedSteps += credentialStuffing.size() + csValidAttemptIndexes.size();
                }
                default -> throw new IllegalArgumentException("Неподдерживаемое семейство атак: " + family);
            }
        }
        return new Plan(bola, credentialStuffing, csValidAttemptIndexes, plannedSteps);
    }

    public CredentialStuffingRun run(RunContext context, GatewayTarget target, Plan plan) {
        CredentialStuffingRun planned = planned(plan);
        if (plan.bola() != null && !context.isStopped()) {
            bolaScenario.run(context, target, plan.bola());
        }
        if (plan.credentialStuffing() == null || context.isStopped()) {
            return planned;
        }
        List<CredentialStuffingScenario.AttemptEvidence> executed =
                credentialStuffingScenario.run(context, target, plan.credentialStuffing());
        List<CredentialStuffingScenario.AttemptEvidence> valid = new ArrayList<>(plan.csValidAttemptIndexes().size());
        for (int index : plan.csValidAttemptIndexes()) {
            if (index < executed.size()) {
                valid.add(executed.get(index));
            }
        }
        return new CredentialStuffingRun(executed, valid, planned.plannedVictims(), planned.plannedAttempts());
    }

    /**
     * Запланированные проверки доступа без исполненных попыток: позволяет сохранить
     * case эпизода при отмене или обрыве до выполнения корректных пар.
     */
    public static CredentialStuffingRun planned(Plan plan) {
        if (plan.credentialStuffing() == null) {
            return new CredentialStuffingRun(List.of(), List.of(), List.of(), 0);
        }
        List<Long> victims = new ArrayList<>(plan.csValidAttemptIndexes().size());
        for (int index : plan.csValidAttemptIndexes()) {
            victims.add(plan.credentialStuffing().get(index).userId());
        }
        return new CredentialStuffingRun(List.of(), List.of(), victims, plan.credentialStuffing().size());
    }

    public Set<String> supportedFamilies() {
        return SUPPORTED_FAMILIES;
    }

    /**
     * Все исполненные попытки CS-эпизода (валидные и неверные пары),
     * попытки с корректными паролями, образующие case достижения доступа,
     * и запланированные жертвы - по case на каждую, даже если попытка не исполнилась.
     */
    public record CredentialStuffingRun(List<CredentialStuffingScenario.AttemptEvidence> attempts,
                                        List<CredentialStuffingScenario.AttemptEvidence> validAttempts,
                                        List<Long> plannedVictims, int plannedAttempts) {
        public CredentialStuffingRun {
            attempts = List.copyOf(attempts);
            validAttempts = List.copyOf(validAttempts);
            plannedVictims = List.copyOf(plannedVictims);
        }
    }

    public record Plan(BolaScenario.BolaPlan bola,
                       List<CredentialStuffingScenario.LoginAttempt> credentialStuffing,
                       List<Integer> csValidAttemptIndexes,
                       long plannedSteps) {
        public Plan {
            credentialStuffing = credentialStuffing == null ? null : List.copyOf(credentialStuffing);
            csValidAttemptIndexes = List.copyOf(csValidAttemptIndexes);
        }
    }
}
