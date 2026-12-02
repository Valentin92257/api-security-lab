package lab.shop.runtime;

import lab.contracts.runtime.api.DefaultApi;
import lab.contracts.runtime.model.RunSetup;
import lab.contracts.runtime.model.RuntimeStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.accept.HeaderContentNegotiationStrategy;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.NativeWebRequest;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Служебный контроллер Runtime API ({@code /internal/v1/runs/{runId}}).
 */
@RestController
@RequiredArgsConstructor
public class RuntimeApiController implements DefaultApi {

    private static final HeaderContentNegotiationStrategy CONTENT_NEGOTIATION = new HeaderContentNegotiationStrategy();

    private final RuntimeStateManager stateManager;

    @ModelAttribute
    void requireJsonResponse(NativeWebRequest webRequest) throws HttpMediaTypeNotAcceptableException {
        Optional<MediaType> accepted = CONTENT_NEGOTIATION.resolveMediaTypes(webRequest).stream()
                .filter(type -> type.includes(MediaType.APPLICATION_JSON))
                .reduce((first, next) ->
                        next.removeQualityValue().isMoreSpecific(first.removeQualityValue()) ? next : first);
        if (accepted.isEmpty() || accepted.get().getQualityValue() == 0) {
            throw new HttpMediaTypeNotAcceptableException(List.of(MediaType.APPLICATION_JSON));
        }
    }

    @Override
    public ResponseEntity<RuntimeStatus> prepareRuntime(UUID runId, RunSetup runSetup) {
        RuntimeStateManager.PrepareResult result = stateManager.prepare(runId, runSetup);
        HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK;
        return jsonResponse(status, result.status());
    }

    @Override
    public ResponseEntity<RuntimeStatus> getRuntimeStatus(UUID runId) {
        return jsonResponse(HttpStatus.OK, stateManager.getStatus(runId));
    }

    @Override
    public ResponseEntity<RuntimeStatus> openRuntime(UUID runId) {
        return jsonResponse(HttpStatus.OK, stateManager.open(runId));
    }

    @Override
    public ResponseEntity<RuntimeStatus> closeRuntime(UUID runId) {
        RuntimeStateManager.CloseResult result = stateManager.close(runId);
        HttpStatus status = result.completed() ? HttpStatus.OK : HttpStatus.ACCEPTED;
        return jsonResponse(status, result.status());
    }

    private static ResponseEntity<RuntimeStatus> jsonResponse(HttpStatus status, RuntimeStatus body) {
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body);
    }
}
