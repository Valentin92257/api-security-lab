package lab.gateway.runtime;

import java.util.UUID;

import lab.contracts.runtime.api.DefaultApi;
import lab.contracts.runtime.model.RunSetup;
import lab.contracts.runtime.model.RuntimeStatus;
import lab.gateway.http.ShopRoute;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
class RuntimeApiController implements DefaultApi {
    private final RuntimeStateManager runtime;

    RuntimeApiController(RuntimeStateManager runtime) {
        this.runtime = runtime;
    }

    @Override
    public ResponseEntity<RuntimeStatus> prepareRuntime(UUID runId, RunSetup setup) {
        var mode = switch (setup.getMode()) {
            case VULNERABLE -> ShopRoute.VULNERABLE;
            case PROTECTED -> ShopRoute.PROTECTED;
        };
        var result = runtime.prepare(runId, new RuntimeStateManager.RunContext(mode,
                setup.getBusinessTimeBase().toInstant(), setup.getDeadlineAt().toInstant()));
        return respond(result.created() ? HttpStatus.CREATED : HttpStatus.OK, result.status());
    }

    @Override
    public ResponseEntity<RuntimeStatus> getRuntimeStatus(UUID runId) {
        return respond(HttpStatus.OK, runtime.status(runId));
    }

    @Override
    public ResponseEntity<RuntimeStatus> openRuntime(UUID runId) {
        return respond(HttpStatus.OK, runtime.open(runId));
    }

    @Override
    public ResponseEntity<RuntimeStatus> closeRuntime(UUID runId) {
        var result = runtime.close(runId);
        return respond(result.completed() ? HttpStatus.OK : HttpStatus.ACCEPTED, result.status());
    }

    private static ResponseEntity<RuntimeStatus> respond(HttpStatus status, RuntimeStateManager.Snapshot snapshot) {
        var body = new RuntimeStatus(snapshot.instanceId(),
                RuntimeStatus.StateEnum.valueOf(snapshot.state().name()), snapshot.lastSequence())
                .error(snapshot.error());
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(body);
    }
}
