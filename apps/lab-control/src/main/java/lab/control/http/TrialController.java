package lab.control.http;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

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
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.accept.HeaderContentNegotiationStrategy;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.NativeWebRequest;

@RestController
public class TrialController implements DefaultApi {
    private final TrialService trials;

    public TrialController(TrialService trials) {
        this.trials = trials;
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
                request.getFamilies().stream().map(Enum::name).toList(), request.getSeed());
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
        Set<String> families = Arrays.stream(CreateTrialRequest.FamiliesEnum.values())
                .map(Enum::name).collect(Collectors.toCollection(LinkedHashSet::new));
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(families);
    }

    @Override
    public ResponseEntity<Trial> cancelTrial(UUID trialId) {
        return ResponseEntity.accepted().contentType(MediaType.APPLICATION_JSON)
                .body(toResponse(trials.cancel(trialId)));
    }

    @Override
    public ResponseEntity<StepPage> listTrialSteps(UUID trialId, Integer limit, Integer offset, String mode,
                                                   Set<UUID> requestId) {
        GatewayTarget target = null;
        if (mode != null) {
            try {
                target = GatewayTarget.valueOf(mode);
            } catch (IllegalArgumentException error) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Некорректные параметры запроса");
            }
        }
        var page = trials.steps(trialId, target, requestId == null ? Set.of() : requestId, limit, offset);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                .body(new StepPage(page.items().stream().map(TrialController::toStep).toList(), page.total()));
    }

    @Override
    public ResponseEntity<TrialReport> getTrialReport(UUID trialId) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(trials.report(trialId));
    }

    private static Step toStep(StepResult step) {
        return new Step(step.requestId(), step.runId(), Step.ModeEnum.valueOf(step.target().name()),
                step.startedAt(), step.method(), step.route(), step.status(),
                Step.OutcomeEnum.valueOf(step.outcome().name()), step.durationMillis());
    }

    private static Trial toResponse(TrialSnapshot trial) {
        Set<Trial.FamiliesEnum> families = trial.families().stream().map(Trial.FamiliesEnum::valueOf)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        return new Trial(trial.id(), families, trial.seed(), Trial.StateEnum.valueOf(trial.state()),
                trial.createdAt(), trial.plannedSteps(), trial.finishedSteps(), trial.cleanupSafe()).error(trial.error());
    }
}
