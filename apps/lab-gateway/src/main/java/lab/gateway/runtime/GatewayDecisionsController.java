package lab.gateway.runtime;

import java.util.UUID;

import lab.contracts.runtime.api.GatewayDecisionsApi;
import lab.contracts.runtime.model.GatewayDecisionPage;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
class GatewayDecisionsController implements GatewayDecisionsApi {
    private final RuntimeStateManager runtime;

    GatewayDecisionsController(RuntimeStateManager runtime) {
        this.runtime = runtime;
    }

    @Override
    public ResponseEntity<GatewayDecisionPage> getGatewayDecisions(UUID runId, Integer limit, Integer offset) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                .body(runtime.decisions(runId, limit, offset));
    }
}
