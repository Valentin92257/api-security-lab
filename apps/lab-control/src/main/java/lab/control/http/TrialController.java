package lab.control.http;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import jakarta.servlet.http.HttpServletRequest;
import lab.contracts.control.api.DefaultApi;
import lab.contracts.control.model.CreateTrialRequest;
import lab.contracts.control.model.Step;
import lab.contracts.control.model.StepPage;
import lab.contracts.control.model.Trial;
import lab.contracts.control.model.TrialPage;
import lab.contracts.control.model.TrialReport;
import lab.control.runner.GatewayTarget;
import lab.control.runner.StepResult;
import lab.control.trial.TrialService;
import lab.control.trial.TrialSnapshot;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.accept.HeaderContentNegotiationStrategy;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class TrialController implements DefaultApi {
    private static final Pattern UUID_FORMAT = Pattern.compile("(?i)[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    private static final DateTimeFormatter DEFAULT_NAME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT);
    private final TrialService trials;
    private final HttpServletRequest httpRequest;

    public TrialController(TrialService trials, HttpServletRequest httpRequest) {
        this.trials = trials;
        this.httpRequest = httpRequest;
    }

    @ModelAttribute
    void requireJsonResponse(NativeWebRequest request) throws HttpMediaTypeNotAcceptableException {
        var accepted = new HeaderContentNegotiationStrategy().resolveMediaTypes(request).stream()
                .filter(type -> type.includes(MediaType.APPLICATION_JSON))
                .reduce((first, next) -> next.removeQualityValue().isMoreSpecific(first.removeQualityValue())
                        ? next : first);
        if (accepted.isEmpty() || accepted.get().getQualityValue() == 0) {
            throw new HttpMediaTypeNotAcceptableException(List.of(MediaType.APPLICATION_JSON));
        }
    }

    @Override
    public ResponseEntity<Trial> startTrial(UUID idempotencyKey, CreateTrialRequest request) {
        var result = trials.create(idempotencyKey,
                request.getFamilies().stream().map(Enum::name).toList(), request.getSeed(),
                request.getName(), request.getBusinessTimeBase());
        return ResponseEntity.status(result.replayed() ? HttpStatus.OK : HttpStatus.ACCEPTED)
                .contentType(MediaType.APPLICATION_JSON)
                .body(toResponse(result.trial()));
    }

    @Override
    public ResponseEntity<Trial> getTrial(UUID trialId) {
        var detail = trials.detail(trialId);
        Trial response = toResponse(detail.trial());
        if (!detail.runs().isEmpty()) {
            response.setRuns(detail.runs());
        }
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(response);
    }

    @Override
    public ResponseEntity<TrialPage> listTrials(Integer limit, Integer offset) {
        var page = trials.list(limit, offset);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                .body(new TrialPage(page.items().stream().map(TrialController::toResponse).toList(), page.total()));
    }

    @Override
    public ResponseEntity<Set<String>> listScenarios() {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(trials.scenarios());
    }

    @Override
    public ResponseEntity<Trial> cancelTrial(UUID trialId) {
        return ResponseEntity.accepted().contentType(MediaType.APPLICATION_JSON)
                .body(toResponse(trials.cancel(trialId)));
    }

    @Override
    public ResponseEntity<TrialReport> getTrialReport(UUID trialId) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(trials.report(trialId));
    }

    @Override
    public ResponseEntity<StepPage> listTrialSteps(UUID trialId, Integer limit, Integer offset,
                                                  String mode, Set<UUID> requestIds) {
        validateRequestIds(requestIds);
        var page = trials.steps(trialId, parseMode(mode), requestIds, limit, offset);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                .body(new StepPage(page.items().stream().map(TrialController::toResponse).toList(), page.total()));
    }

    private void validateRequestIds(Set<UUID> requestIds) {
        if (requestIds == null) {
            return;
        }
        String[] values = httpRequest.getParameterValues("requestId");
        if (values == null || values.length != requestIds.size()
                || !Arrays.stream(values).allMatch(UUID_FORMAT.asMatchPredicate())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ожидаются уникальные UUID в requestId");
        }
    }

    private static GatewayTarget parseMode(String mode) {
        try {
            return mode == null ? null : GatewayTarget.valueOf(mode);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Неизвестный режим");
        }
    }

    private static Step toResponse(StepResult step) {
        return new Step(step.requestId(), step.runId(), Step.ModeEnum.valueOf(step.target().name()),
                step.startedAt(), step.method(), step.route(), step.status(),
                Step.OutcomeEnum.valueOf(step.outcome().name()), step.durationMillis());
    }

    private static Trial toResponse(TrialSnapshot trial) {
        Set<Trial.FamiliesEnum> families = trial.families().stream().map(Trial.FamiliesEnum::valueOf)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        return new Trial(trial.id(), families, trial.seed(), Trial.StateEnum.valueOf(trial.state()),
                trial.createdAt(), trial.plannedSteps(), trial.finishedSteps(), trial.cleanupSafe())
                .name(trial.requestedName() != null ? trial.requestedName() : defaultName(trial.createdAt()))
                .businessTimeBase(trial.businessTimeBase())
                .error(trial.error());
    }

    private static String defaultName(OffsetDateTime createdAt) {
        return "Проверка " + DEFAULT_NAME.format(createdAt.withOffsetSameInstant(ZoneOffset.UTC));
    }
}
