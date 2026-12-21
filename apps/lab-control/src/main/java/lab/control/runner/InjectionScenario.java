package lab.control.runner;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Сценарий INJECTION: SQL-подобный поиск по каталогу с доказательством раскрытия
 * draft canary и контрольными проверками буквальной семантики поиска.
 */
@Component
public class InjectionScenario {
    private static final String CLIENT_IP = "192.0.2.10";
    private static final String PRODUCTS_ROUTE = "/api/v1/products";

    private final StepExecutor steps;
    private final ShopRequests requests;

    @Autowired
    public InjectionScenario(StepExecutor steps, ShopRequests requests) {
        this.steps = steps;
        this.requests = requests;
    }

    public InjectionRun run(RunContext run, GatewayTarget target, InjectionPlan plan) {
        Objects.requireNonNull(run);
        Objects.requireNonNull(target);
        Objects.requireNonNull(plan);
        List<ProbeEvidence> evidence = new ArrayList<>(plan.probes().size());
        for (SearchProbe probe : plan.probes()) {
            evidence.add(new ProbeEvidence(probe.caseId(), probe.attack(), null, null, null, null));
        }
        if (run.isStopped()) {
            return new InjectionRun(List.copyOf(evidence));
        }
        StepResponse login = steps.execute(run, requests.login(target, CLIENT_IP,
                plan.actor().login(), plan.actor().password()));
        String token = ShopRequests.accessToken(login);
        if (token == null || run.isStopped()) {
            return new InjectionRun(List.copyOf(evidence));
        }
        for (int i = 0; i < plan.probes().size(); i++) {
            if (run.isStopped()) {
                break;
            }
            SearchProbe probe = plan.probes().get(i);
            StepRequest search = ShopRequests.authorized(target, CLIENT_IP, token, "GET",
                    PRODUCTS_ROUTE + "?q=" + URLEncoder.encode(probe.query(), StandardCharsets.UTF_8), null);
            StepResponse response = steps.execute(run, search);
            evidence.set(i, observe(probe, response));
        }
        return new InjectionRun(List.copyOf(evidence));
    }

    /**
     * Запланированные probes без исполненных шагов: невыполненные проверки остаются
     * в evidence с пустыми requestIds и попадают в отчёт как INCONCLUSIVE.
     */
    public static InjectionRun planned(InjectionPlan plan) {
        if (plan == null) {
            return new InjectionRun(List.of());
        }
        return new InjectionRun(plan.probes().stream()
                .map(probe -> new ProbeEvidence(probe.caseId(), probe.attack(), null, null, null, null))
                .toList());
    }

    private static ProbeEvidence observe(SearchProbe probe, StepResponse response) {
        Integer status = response.result().outcome() == StepOutcome.RESPONSE
                ? response.result().status() : null;
        List<Long> issued = null;
        if (status != null && status == 200 && response.body() != null && response.body().isArray()) {
            List<Long> ids = new ArrayList<>(response.body().size());
            for (var product : response.body()) {
                var id = product.get("id");
                ids.add(id == null || id.isNull() ? null : id.asLong());
            }
            issued = List.copyOf(ids);
        }
        return new ProbeEvidence(probe.caseId(), probe.attack(), response.result().requestId(),
                status, response.result().outcome(), issued);
    }

    /**
     * План проверок: canary-атака, апостроф и буквальные controls с ожидаемой выдачей и её порядком.
     */
    public record InjectionPlan(FamilyActor actor, List<SearchProbe> probes) {
        public InjectionPlan {
            Objects.requireNonNull(actor);
            if (probes == null || probes.isEmpty()) {
                throw new IllegalArgumentException("Injection plan requires probes");
            }
            probes = List.copyOf(probes);
        }

        public long plannedSteps() {
            return 1 + probes.size();
        }
    }

    /**
     * @param expectedProductIds ожидаемая выдача published-товаров в порядке id по возрастанию
     * @param canaryId           id draft-товара, раскрытие которого доказывает утечку; 0 - не canary-проверка
     */
    public record SearchProbe(String caseId, boolean attack, String query,
                              List<Long> expectedProductIds, long canaryId) {
        public SearchProbe {
            Objects.requireNonNull(caseId);
            Objects.requireNonNull(query);
            expectedProductIds = List.copyOf(expectedProductIds);
            if (query.isEmpty() || query.length() > 120) {
                throw new IllegalArgumentException("Invalid search query");
            }
        }
    }

    public record ProbeEvidence(String caseId, boolean attack, UUID requestId, Integer status,
                                StepOutcome outcome, List<Long> issuedProductIds) {
        public ProbeEvidence {
            Objects.requireNonNull(caseId);
            issuedProductIds = issuedProductIds == null ? null : List.copyOf(issuedProductIds);
        }

        public boolean captured() {
            return requestId != null;
        }
    }

    public record InjectionRun(List<ProbeEvidence> probes) {
        public InjectionRun {
            probes = List.copyOf(probes);
        }
    }
}
