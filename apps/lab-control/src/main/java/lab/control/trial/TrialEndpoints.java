package lab.control.trial;

import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import lab.contracts.detector.model.AnalysisStatus;
import lab.contracts.detector.model.FinishAnalysisRequest;
import lab.contracts.detector.model.IncidentPage;
import lab.contracts.json.ContractJsonCodec;
import lab.contracts.runtime.model.GatewayDecisionPage;
import lab.contracts.runtime.model.RunSetup;
import lab.contracts.runtime.model.RuntimeStatus;
import lab.control.fixture.ShopTarget;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

@Component
class TrialEndpoints {
    private static final String RUN = "/internal/v1/runs/{runId}";

    private final ContractJsonCodec codec;
    private final RestClient gateway;
    private final RestClient vulnerableShop;
    private final RestClient protectedShop;
    private final RestClient detector;
    private final List<String> missingCredentials;

    TrialEndpoints(ContractJsonCodec codec,
                   @Qualifier("runnerClient") HttpClient http,
                   @Value("${lab.execution.gateway-url}") URI gatewayUrl,
                   @Value("${lab.execution.vulnerable-shop-url}") URI vulnerableShopUrl,
                   @Value("${lab.execution.protected-shop-url}") URI protectedShopUrl,
                   @Value("${lab.execution.detector-url}") URI detectorUrl,
                   @Value("${lab.execution.gateway-token}") String gatewayToken,
                   @Value("${lab.execution.shop-token}") String shopToken,
                   @Value("${lab.execution.detector-token}") String detectorToken) {
        this.codec = codec;
        var missing = new ArrayList<String>(3);
        if (gatewayToken.isBlank()) {
            missing.add("LAB_RUNTIME_GATEWAY_TOKEN");
        }
        if (shopToken.isBlank()) {
            missing.add("LAB_RUNTIME_SHOP_TOKEN");
        }
        if (detectorToken.isBlank()) {
            missing.add("LAB_DETECTOR_CONTROL_TOKEN");
        }
        missingCredentials = List.copyOf(missing);
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(7));
        gateway = client(gatewayUrl, gatewayToken, factory);
        vulnerableShop = client(vulnerableShopUrl, shopToken, factory);
        protectedShop = client(protectedShopUrl, shopToken, factory);
        detector = client(detectorUrl, detectorToken, factory);
    }

    void requireCredentials() {
        if (!missingCredentials.isEmpty()) {
            throw new MissingCredentials("Не заданы служебные токены: " + String.join(", ", missingCredentials));
        }
    }

    Runtime gateway(UUID runId) {
        return new Runtime(gateway, "Gateway", runId);
    }

    GatewayDecisionPage gatewayDecisions(UUID runId, int offset) {
        return send(gateway, "Gateway", HttpMethod.GET, RUN + "/decisions?limit=100&offset={offset}",
                new Object[]{runId, offset}, null, GatewayDecisionPage.class);
    }

    Runtime shop(ShopTarget target, UUID runId) {
        return new Runtime(target == ShopTarget.VULNERABLE ? vulnerableShop : protectedShop, "Shop", runId);
    }

    AnalysisStatus prepareAnalysis(UUID runId) {
        return send(detector, "Detector", HttpMethod.PUT, RUN, new Object[]{runId}, null, AnalysisStatus.class);
    }

    AnalysisStatus finishAnalysis(UUID runId, FinishAnalysisRequest finish) {
        return send(detector, "Detector", HttpMethod.PUT, RUN + "/finish", new Object[]{runId},
                finish, AnalysisStatus.class);
    }

    AnalysisStatus analysisStatus(UUID runId) {
        return send(detector, "Detector", HttpMethod.GET, RUN, new Object[]{runId}, null, AnalysisStatus.class);
    }

    IncidentPage incidents(UUID runId, int offset) {
        return send(detector, "Detector", HttpMethod.GET, RUN + "/incidents?limit=100&offset={offset}",
                new Object[]{runId, offset}, null, IncidentPage.class);
    }

    private static RestClient client(URI url, String token, JdkClientHttpRequestFactory factory) {
        return RestClient.builder().baseUrl(url.toString()).requestFactory(factory)
                .defaultHeaders(headers -> headers.setBearerAuth(token)).build();
    }

    private <T> T send(RestClient client, String service, HttpMethod method, String path, Object[] args,
                       Object body, Class<T> type) {
        return sendResponse(client, service, method, path, args, body, type).getBody();
    }

    private <T> ResponseEntity<T> sendResponse(RestClient client, String service, HttpMethod method, String path,
                                               Object[] args, Object body, Class<T> type) {
        var request = client.method(method).uri(path, args).accept(MediaType.APPLICATION_JSON)
                .header("X-Request-Id", UUID.randomUUID().toString());
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).body(codec.writeAsBytes(body));
        }
        try {
            return request.exchange((_, response) -> {
                if (!response.getStatusCode().is2xxSuccessful()) {
                    int status = response.getStatusCode().value();
                    boolean rejected = status >= 400 && status < 500 && status != 409 && status != 429;
                    throw new CallFailed(service + " вернул HTTP " + status, !rejected);
                }
                return ResponseEntity.status(response.getStatusCode()).body(codec.read(response.getBody(), type));
            });
        } catch (CallFailed failure) {
            throw failure;
        } catch (RuntimeException failure) {
            boolean connectionFailed = failure instanceof ResourceAccessException
                    && (failure.getCause() instanceof ConnectException
                        || failure.getCause() instanceof HttpConnectTimeoutException);
            throw new CallFailed("Не удалось получить ответ от " + service, !connectionFailed, failure);
        }
    }

    final class Runtime {
        private final RestClient client;
        private final String service;
        private final UUID runId;

        private Runtime(RestClient client, String service, UUID runId) {
            this.client = client;
            this.service = service;
            this.runId = runId;
        }

        RuntimeStatus prepare(RunSetup setup) {
            return send(client, service, HttpMethod.PUT, RUN, new Object[]{runId}, setup, RuntimeStatus.class);
        }

        RuntimeStatus open() {
            return send(client, service, HttpMethod.POST, RUN + "/open", new Object[]{runId}, null,
                    RuntimeStatus.class);
        }

        CloseReply closeRun() {
            var response = sendResponse(client, service, HttpMethod.POST, RUN + "/close", new Object[]{runId}, null,
                    RuntimeStatus.class);
            return new CloseReply(response.getBody(), !response.getStatusCode().equals(HttpStatus.ACCEPTED));
        }

        String service() {
            return service;
        }
    }

    record CloseReply(RuntimeStatus status, boolean completed) {
    }

    static final class CallFailed extends RuntimeException {
        private final boolean mayHaveReachedService;

        CallFailed(String message, boolean mayHaveReachedService) {
            this(message, mayHaveReachedService, null);
        }

        CallFailed(String message, boolean mayHaveReachedService, Throwable cause) {
            super(message, cause);
            this.mayHaveReachedService = mayHaveReachedService;
        }

        boolean mayHaveReachedService() {
            return mayHaveReachedService;
        }

        boolean responseTimedOut() {
            return mayHaveReachedService && getCause() instanceof ResourceAccessException access
                    && access.getCause() instanceof HttpTimeoutException;
        }
    }

    static final class MissingCredentials extends RuntimeException {
        MissingCredentials(String message) {
            super(message);
        }
    }
}
