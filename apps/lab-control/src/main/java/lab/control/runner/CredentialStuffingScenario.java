package lab.control.runner;

import lab.contracts.json.ContractJsonCodec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.regex.Pattern;

@Component
public class CredentialStuffingScenario {
    public static final int DEFAULT_LOGIN_ATTEMPTS = 200;
    public static final int DEFAULT_DISTINCT_ACCOUNTS = 3;
    private static final String CLIENT_IP = "192.0.2.1";

    private final StepExecutor steps;
    private final ShopContractValidator validator;
    private final ContractJsonCodec json;
    private final int expectedAttempts;
    private final int expectedAccounts;

    @Autowired
    public CredentialStuffingScenario(
            StepExecutor steps,
            ShopContractValidator validator,
            ContractJsonCodec json,
            @Value("${lab.fixture.cs-attempts:" + DEFAULT_LOGIN_ATTEMPTS + "}") int expectedAttempts,
            @Value("${lab.fixture.cs-valid-accounts:" + DEFAULT_DISTINCT_ACCOUNTS + "}") int expectedAccounts
    ) {
        if (expectedAccounts < 1 || expectedAttempts < expectedAccounts
                || (long) expectedAttempts * 2 > RunContext.MAX_STEPS) {
            throw new IllegalArgumentException("Invalid credential stuffing workload configuration");
        }
        this.steps = steps;
        this.validator = validator;
        this.json = json;
        this.expectedAttempts = expectedAttempts;
        this.expectedAccounts = expectedAccounts;
    }

    public CredentialStuffingScenario(StepExecutor steps, ShopContractValidator validator, ContractJsonCodec json) {
        this(steps, validator, json, DEFAULT_LOGIN_ATTEMPTS, DEFAULT_DISTINCT_ACCOUNTS);
    }

    public List<AttemptEvidence> run(RunContext run, GatewayTarget target, List<LoginAttempt> loginAttempts) {
        Objects.requireNonNull(run);
        Objects.requireNonNull(target);
        List<LoginAttempt> attempts = validateAttempts(loginAttempts);
        List<AttemptEvidence> evidence = new ArrayList<>(attempts.size());
        try {
            for (LoginAttempt attempt : attempts) {
                if (run.isStopped()) {
                    break;
                }
                StepRequest request = loginRequest(target, attempt);
                if (run.isStopped()) {
                    break;
                }
                var login = steps.execute(run, request);
                Integer loginStatus = login.result().outcome() == StepOutcome.RESPONSE ? login.result().status() : null;
                evidence.add(new AttemptEvidence(attempt.userId(), login.result().requestId(), loginStatus,
                        null, null, null));
                if (run.isStopped() || !Integer.valueOf(200).equals(loginStatus) || login.body() == null) {
                    continue;
                }
                String token = login.body().get("accessToken").asString();
                if (run.isStopped() || token == null) {
                    continue;
                }
                StepResponse profile = steps.execute(run, new StepRequest(target, "GET",
                        "/api/v1/users/" + attempt.userId(),
                        Map.of("Authorization", "Bearer " + token, "X-Forwarded-For", CLIENT_IP), null));
                Integer profileStatus = profile.result().outcome() == StepOutcome.RESPONSE
                        ? profile.result().status() : null;
                Long profileUserId = null;
                if (Integer.valueOf(200).equals(profileStatus) && profile.body() != null) {
                    var id = profile.body().get("id");
                    profileUserId = id == null || id.isNull() ? null : id.asLong();
                }
                evidence.set(evidence.size() - 1, new AttemptEvidence(attempt.userId(), login.result().requestId(),
                        loginStatus, profile.result().requestId(), profileStatus, profileUserId));
            }
        } catch (CancellationException cancelled) {
            if (!run.isStopped()) {
                throw cancelled;
            }
        }
        return List.copyOf(evidence);
    }

    public record AttemptEvidence(long userId, UUID loginRequestId, Integer loginStatus,
                                  UUID profileRequestId, Integer profileStatus, Long profileUserId) {
        public AttemptEvidence {
            Objects.requireNonNull(loginRequestId);
        }

        public boolean victimProfileConfirmed() {
            return profileUserId != null && profileUserId == userId;
        }
    }

    private StepRequest loginRequest(GatewayTarget target, LoginAttempt attempt) {
        var body = json.jsonMapper().createObjectNode()
                .put("login", attempt.login()).put("password", attempt.password());
        String payload = json.jsonMapper().writeValueAsString(body);
        validator.validateLoginRequest(payload);
        return new StepRequest(target, "POST", "/api/v1/auth/login",
                Map.of("Content-Type", "application/json", "X-Forwarded-For", CLIENT_IP), payload);
    }

    private List<LoginAttempt> validateAttempts(List<LoginAttempt> attempts) {
        if (attempts == null || attempts.size() != expectedAttempts) {
            throw new IllegalArgumentException("Expected exactly " + expectedAttempts + " login attempts");
        }
        Map<Long, String> loginByUserId = new HashMap<>();
        Set<String> logins = new HashSet<>();
        for (LoginAttempt attempt : attempts) {
            if (attempt == null) {
                throw new IllegalArgumentException("Login attempt must not be null");
            }
            String previous = loginByUserId.putIfAbsent(attempt.userId(), attempt.login());
            if (previous != null && !previous.equals(attempt.login())) {
                throw new IllegalArgumentException("Conflicting login for userId=" + attempt.userId());
            }
            logins.add(attempt.login());
        }
        if (loginByUserId.size() != expectedAccounts || logins.size() != expectedAccounts) {
            throw new IllegalArgumentException("Expected attempts targeting " + expectedAccounts + " distinct accounts");
        }
        return List.copyOf(attempts);
    }

    public record LoginAttempt(long userId, String login, String password) {
        private static final Pattern LOGIN = Pattern.compile("[a-z0-9_]{3,32}");

        public LoginAttempt {
            Objects.requireNonNull(login);
            Objects.requireNonNull(password);
            int bytes = password.getBytes(StandardCharsets.UTF_8).length;
            if (userId < 1 || userId > 9007199254740991L || !LOGIN.matcher(login).matches()
                    || bytes < 8 || bytes > 72) {
                throw new IllegalArgumentException("Invalid fixture actor");
            }
        }

        @Override
        public String toString() {
            return "LoginAttempt[userId=" + userId + ", login=" + login + "]";
        }
    }
}
