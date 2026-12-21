package lab.detector.engine;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

final class IncidentSupport {
    static final int MAX_EVIDENCE = 10_000;

    static UUID incidentId(String version, UUID runId, String address, UUID firstRequest) {
        String identity = version + "\n" + runId + "\n" + address + "\n" + firstRequest;
        return UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8));
    }

    private IncidentSupport() {
    }
}
