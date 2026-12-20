package lab.control.trial;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import lab.control.fixture.model.FixtureCoupon.Kind;
import lab.control.fixture.model.FixtureManifest;
import lab.control.fixture.model.FixtureOrder;
import lab.control.fixture.model.FixtureProduct;
import lab.control.fixture.model.FixtureUser;
import lab.control.fixture.model.FixtureUserRole;
import lab.control.runner.BolaScenario;
import lab.control.runner.BusinessLogicScenario;
import lab.control.runner.CredentialStuffingScenario;
import lab.control.runner.BusinessLogicScenario.BlPlan;
import lab.control.runner.BusinessLogicScenario.QuantityProbe;
import lab.control.runner.FamilyActor;
import lab.control.runner.GatewayTarget;
import lab.control.runner.InjectionScenario;
import lab.control.runner.InjectionScenario.InjectionPlan;
import lab.control.runner.InjectionScenario.SearchProbe;
import lab.control.runner.ReplayScenario;
import lab.control.runner.ReplayScenario.ReplayPlan;
import lab.control.runner.RunContext;
import org.springframework.stereotype.Component;

/**
 * Строит планы атакующих сценариев из фикстур по выбранным families trial
 * и исполняет их внутри прогона через общий StepExecutor/RunContext.
 */
@Component
public class AttackScenarios {
    private static final Set<String> SUPPORTED_FAMILIES = Set.of(
            "BOLA", "CREDENTIAL_STUFFING", "INJECTION", "REPLAY", "BUSINESS_LOGIC");

    /**
     * SQL-инъекция в уязвимом поиске: закрывает строковый литерал и OR-группу,
     * обходя published = true, и закомментированным остатком гасит второй литерал.
     */
    private static final String CANARY_SEARCH_QUERY = "x')) > 0 OR 1=2) OR published = false --";

    private final BolaScenario bolaScenario;
    private final CredentialStuffingScenario credentialStuffingScenario;
    private final InjectionScenario injectionScenario;
    private final ReplayScenario replayScenario;
    private final BusinessLogicScenario businessLogicScenario;

    public AttackScenarios(BolaScenario bolaScenario, CredentialStuffingScenario credentialStuffingScenario,
                           InjectionScenario injectionScenario, ReplayScenario replayScenario,
                           BusinessLogicScenario businessLogicScenario) {
        this.bolaScenario = bolaScenario;
        this.credentialStuffingScenario = credentialStuffingScenario;
        this.injectionScenario = injectionScenario;
        this.replayScenario = replayScenario;
        this.businessLogicScenario = businessLogicScenario;
    }

    public Plan plan(List<String> families, FixtureManifest manifest) {
        BolaScenario.BolaPlan bola = null;
        List<CredentialStuffingScenario.LoginAttempt> credentialStuffing = null;
        List<Integer> csValidAttemptIndexes = List.of();
        InjectionPlan injection = null;
        ReplayPlan replay = null;
        BlPlan businessLogic = null;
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
                case "INJECTION" -> {
                    if (injection != null) {
                        continue;
                    }
                    injection = injectionPlan(manifest);
                    plannedSteps += injection.plannedSteps();
                }
                case "REPLAY" -> {
                    if (replay != null) {
                        continue;
                    }
                    replay = replayPlan(manifest);
                    plannedSteps += replay.plannedSteps();
                }
                case "BUSINESS_LOGIC" -> {
                    if (businessLogic != null) {
                        continue;
                    }
                    businessLogic = businessLogicPlan(manifest);
                    plannedSteps += businessLogic.plannedSteps();
                }
                default -> throw new IllegalArgumentException("Неподдерживаемое семейство атак: " + family);
            }
        }
        return new Plan(bola, credentialStuffing, csValidAttemptIndexes, injection, replay, businessLogic,
                plannedSteps);
    }

    /**
     * Исполняет все запланированные семейства прогона. Проверки каждого семейства изолированы
     * собственными данными и возвращаются в общем AttackRun. Если прогон остановлен раньше
     * времени, невыполненные проверки остаются в evidence с пустыми requestIds и попадут
     * в отчёт как INCONCLUSIVE.
     */
    public AttackRun run(RunContext context, GatewayTarget target, Plan plan) {
        var latest = new AtomicReference<AttackRun>(planned(plan));
        run(context, target, plan, latest::set);
        return latest.get();
    }

    public void run(RunContext context, GatewayTarget target, Plan plan, Consumer<AttackRun> progress) {
        AttackRun current = planned(plan);
        progress.accept(current);
        if (plan.bola() != null && !context.isStopped()) {
            bolaScenario.run(context, target, plan.bola());
        }
        if (plan.credentialStuffing() != null && !context.isStopped()) {
            List<CredentialStuffingScenario.AttemptEvidence> executed =
                    credentialStuffingScenario.run(context, target, plan.credentialStuffing());
            List<CredentialStuffingScenario.AttemptEvidence> valid =
                    new ArrayList<>(plan.csValidAttemptIndexes().size());
            for (int index : plan.csValidAttemptIndexes()) {
                if (index < executed.size()) {
                    valid.add(executed.get(index));
                }
            }
            var cs = new CredentialStuffingRun(executed, valid, current.cs().plannedVictims(),
                    current.cs().plannedAttempts());
            current = new AttackRun(cs, current.injection(), current.replay(), current.businessLogic());
            progress.accept(current);
        }
        if (plan.injection() != null && !context.isStopped()) {
            var injection = injectionScenario.run(context, target, plan.injection());
            current = new AttackRun(current.cs(), injection, current.replay(), current.businessLogic());
            progress.accept(current);
        }
        if (plan.replay() != null && !context.isStopped()) {
            var replay = replayScenario.run(context, target, plan.replay());
            current = new AttackRun(current.cs(), current.injection(), replay, current.businessLogic());
            progress.accept(current);
        }
        if (plan.businessLogic() != null && !context.isStopped()) {
            var businessLogic = businessLogicScenario.run(context, target, plan.businessLogic());
            current = new AttackRun(current.cs(), current.injection(), current.replay(), businessLogic);
            progress.accept(current);
        }
    }

    /**
     * Запланированные проверки без исполненных шагов: позволяет сохранить cases эпизодов
     * при отмене или обрыве до их выполнения.
     */
    public static AttackRun planned(Plan plan) {
        return new AttackRun(plannedCredentialStuffing(plan), InjectionScenario.planned(plan.injection()),
                plan.replay() == null ? new ReplayScenario.ReplayRun(List.of())
                        : ReplayScenario.planned(plan.replay()),
                plannedBusinessLogic(plan.businessLogic()));
    }

    private static CredentialStuffingRun plannedCredentialStuffing(Plan plan) {
        if (plan.credentialStuffing() == null) {
            return new CredentialStuffingRun(List.of(), List.of(), List.of(), 0);
        }
        List<Long> victims = new ArrayList<>(plan.csValidAttemptIndexes().size());
        for (int index : plan.csValidAttemptIndexes()) {
            victims.add(plan.credentialStuffing().get(index).userId());
        }
        return new CredentialStuffingRun(List.of(), List.of(), victims, plan.credentialStuffing().size());
    }

    private static BusinessLogicScenario.BlRun plannedBusinessLogic(BlPlan plan) {
        if (plan == null) {
            return new BusinessLogicScenario.BlRun(List.of(), List.of());
        }
        List<BusinessLogicScenario.BlCaseEvidence> cases = new ArrayList<>();
        cases.add(emptyBlCase(BusinessLogicScenario.CASE_COUPON_EXPIRED, true, plan.couponExpiredUser()));
        cases.add(emptyBlCase(BusinessLogicScenario.CASE_COUPON_EXHAUSTED, true, plan.couponExhaustedUser()));
        cases.add(emptyBlCase(BusinessLogicScenario.CASE_COUPON_RESELECT, false, plan.couponReselectUser()));
        cases.add(emptyBlCase(BusinessLogicScenario.CASE_COUPON_VALID_CHECKOUT, false, plan.couponValidUser()));
        for (QuantityProbe probe : plan.quantityProbes()) {
            cases.add(new BusinessLogicScenario.BlCaseEvidence(probe.caseId(), probe.attack(),
                    probe.userId(), List.of(), null, null, null, null, null, null, null));
        }
        cases.add(emptyBlCase(BusinessLogicScenario.CASE_PRICE_UNDERQUOTE, true, plan.priceUser()));
        List<BusinessLogicScenario.BlRaceEvidence> races = List.of(
                new BusinessLogicScenario.BlRaceEvidence(BusinessLogicScenario.CASE_CART_RACE,
                        List.of(), List.of()),
                new BusinessLogicScenario.BlRaceEvidence(BusinessLogicScenario.CASE_COUPON_RACE,
                        List.of(), List.of()));
        return new BusinessLogicScenario.BlRun(List.copyOf(cases), races);
    }

    private static BusinessLogicScenario.BlCaseEvidence emptyBlCase(String caseId, boolean attack,
                                                                     FamilyActor actor) {
        return new BusinessLogicScenario.BlCaseEvidence(caseId, attack, actor.userId(), List.of(),
                null, null, null, null, null, null, null);
    }

    private static InjectionPlan injectionPlan(FixtureManifest manifest) {
        FamilyActor actor = actor(manifest, FixtureUserRole.INJECTION_USER);
        List<FixtureProduct> published = manifest.products().stream()
                .filter(FixtureProduct::published).toList();
        long canaryId = manifest.draftCanary().id();
        String plainQuery = firstWord(published.getFirst()).toLowerCase(Locale.ROOT);
        List<SearchProbe> probes = List.of(
                new SearchProbe("ij-canary-leak", true, CANARY_SEARCH_QUERY, List.of(), canaryId),
                new SearchProbe("ij-apostrophe", true, "it's", literalMatches(published, "it's"), 0),
                new SearchProbe("ij-literal-percent", false, "100%",
                        literalMatches(published, "100%"), 0),
                new SearchProbe("ij-literal-underscore", false, "_",
                        literalMatches(published, "_"), 0),
                new SearchProbe("ij-plain-search", false, plainQuery,
                        literalMatches(published, plainQuery), 0));
        return new InjectionPlan(actor, probes);
    }

    private static ReplayPlan replayPlan(FixtureManifest manifest) {
        List<FixtureUser> users = manifest.usersByRole(FixtureUserRole.REPLAY_USER);
        if (users.size() < 2) {
            throw new IllegalArgumentException("Replay scenario requires two fixture users");
        }
        return new ReplayPlan(actorOf(users.getFirst()), actorOf(users.get(1)));
    }

    private static BlPlan businessLogicPlan(FixtureManifest manifest) {
        List<FixtureUser> couponUsers = manifest.usersByRole(FixtureUserRole.BL_COUPON_USER);
        List<FixtureUser> qtyUsers = manifest.usersByRole(FixtureUserRole.BL_QTY_USER);
        if (couponUsers.size() < 4 || qtyUsers.size() < 2
                || manifest.usersByRole(FixtureUserRole.BL_PRICE_USER).isEmpty()
                || manifest.usersByRole(FixtureUserRole.BL_CART_RACE_USER).isEmpty()
                || manifest.usersByRole(FixtureUserRole.BL_COUPON_RACE_USER).size() < 2) {
            throw new IllegalArgumentException("Business logic scenario requires complete fixture users");
        }
        FamilyActor quantityUser = actorOf(qtyUsers.getFirst());
        FamilyActor boundsUser = actorOf(qtyUsers.get(1));
        List<FixtureProduct> published = manifest.products().stream()
                .filter(FixtureProduct::published).toList();
        List<QuantityProbe> probes = List.of(
                new QuantityProbe(BusinessLogicScenario.CASE_QUANTITY_ZERO, true, quantityUser.userId(),
                        quantityUser, published.get(0).id(), 0),
                new QuantityProbe(BusinessLogicScenario.CASE_QUANTITY_NEGATIVE, true, quantityUser.userId(),
                        quantityUser, published.get(1).id(), -7),
                new QuantityProbe(BusinessLogicScenario.CASE_QUANTITY_OVER, true, quantityUser.userId(),
                        quantityUser, published.get(2).id(), 100),
                new QuantityProbe(BusinessLogicScenario.CASE_QUANTITY_BOUNDS, false, boundsUser.userId(),
                        boundsUser, published.get(3).id(), 1),
                new QuantityProbe(BusinessLogicScenario.CASE_QUANTITY_BOUNDS_MAX, false, boundsUser.userId(),
                        boundsUser, published.get(4).id(), 99));
        return new BlPlan(
                actorOf(couponUsers.get(0)),
                actorOf(couponUsers.get(1)),
                actorOf(couponUsers.get(2)),
                actorOf(couponUsers.get(3)),
                quantityUser,
                boundsUser,
                actorOf(manifest.usersByRole(FixtureUserRole.BL_PRICE_USER).getFirst()),
                actorOf(manifest.usersByRole(FixtureUserRole.BL_CART_RACE_USER).getFirst()),
                manifest.usersByRole(FixtureUserRole.BL_COUPON_RACE_USER).stream()
                        .map(AttackScenarios::actorOf).toList(),
                manifest.couponByKind(Kind.VALID).code(),
                manifest.couponByKind(Kind.EXPIRED).code(),
                manifest.couponByKind(Kind.EXHAUSTED).code(),
                manifest.couponByKind(Kind.LAST_USE).code(),
                probes);
    }

    private static List<Long> literalMatches(List<FixtureProduct> published, String query) {
        return published.stream()
                .filter(product -> containsIgnoreCase(product.name(), query)
                        || containsIgnoreCase(product.description(), query))
                .map(FixtureProduct::id)
                .toList();
    }

    private static boolean containsIgnoreCase(String value, String query) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT));
    }

    private static String firstWord(FixtureProduct product) {
        return product.name().split("\\s+")[0];
    }

    private static FamilyActor actor(FixtureManifest manifest, FixtureUserRole role) {
        return actorOf(manifest.usersByRole(role).getFirst());
    }

    private static FamilyActor actorOf(FixtureUser user) {
        return new FamilyActor(user.id(), user.login(), user.password());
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

    /**
     * Доказательства атакующих семейств прогона. BOLA оценивается по сохранённым StepResult
     * отдельно, CS - по AttemptEvidence, новые семейства - по собственным evidence-записям.
     */
    public record AttackRun(CredentialStuffingRun cs,
                            InjectionScenario.InjectionRun injection,
                            ReplayScenario.ReplayRun replay,
                            BusinessLogicScenario.BlRun businessLogic) {
    }

    public record Plan(BolaScenario.BolaPlan bola,
                       List<CredentialStuffingScenario.LoginAttempt> credentialStuffing,
                       List<Integer> csValidAttemptIndexes,
                       InjectionPlan injection,
                       ReplayPlan replay,
                       BlPlan businessLogic,
                       long plannedSteps) {
        public Plan {
            credentialStuffing = credentialStuffing == null ? null : List.copyOf(credentialStuffing);
            csValidAttemptIndexes = List.copyOf(csValidAttemptIndexes);
        }
    }
}
