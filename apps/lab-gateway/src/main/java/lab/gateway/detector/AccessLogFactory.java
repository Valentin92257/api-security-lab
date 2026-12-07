package lab.gateway.detector;

import java.net.InetAddress;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import lab.contracts.detector.model.AccessLog;
import lab.contracts.json.ContractValidator;
import lab.contracts.logging.SecretMasker;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class AccessLogFactory {
    private static final String FALLBACK_ADDRESS = "0.0.0.0";

    private final Clock clock;
    private final ContractValidator validator;
    private final List<Network> trustedProxies;

    @Autowired
    public AccessLogFactory(GatewayDetectorProperties properties, ContractValidator validator) {
        this(properties, validator, Clock.systemUTC());
    }

    AccessLogFactory(GatewayDetectorProperties properties, ContractValidator validator, Clock clock) {
        this.clock = clock;
        this.validator = validator;
        this.trustedProxies = properties.trustedProxies().stream().map(String::trim)
                .filter(entry -> !entry.isEmpty()).map(Network::parse).toList();
    }

    public AccessLog create(int sequence, UUID requestId, HttpServletRequest request, int status, long bytes,
                            long durationNanos, String reqHash) {
        String query = request.getQueryString();
        String path = request.getRequestURI() + (query == null ? "" : "?" + query);
        String userAgent = request.getHeader("User-Agent");
        AccessLog entry = new AccessLog()
                .sequence(sequence)
                .requestId(requestId)
                .time(clock.instant().atOffset(ZoneOffset.UTC))
                .remoteAddr(clientAddress(request))
                .user(null)
                .method(request.getMethod().toUpperCase(Locale.ROOT))
                .path(SecretMasker.mask(path))
                .route(null)
                .status(status)
                .bytes(Math.max(0, bytes))
                .requestTime(Math.max(0, durationNanos) / 1_000_000_000.0)
                .userAgent(userAgent == null ? null : SecretMasker.mask(userAgent))
                .reqHash(reqHash);
        return validator.validateObject(entry);
    }

    String clientAddress(HttpServletRequest request) {
        String peer = request.getRemoteAddr();
        if (peer == null || !isLiteral(peer)) {
            return FALLBACK_ADDRESS;
        }
        if (trustedProxies.stream().anyMatch(network -> network.contains(peer))) {
            var forwarded = Collections.list(request.getHeaders("X-Forwarded-For"));
            if (forwarded.size() == 1) {
                String candidate = forwarded.getFirst().trim();
                if (!candidate.contains(",") && candidate.length() >= 2 && candidate.length() <= 45
                        && isLiteral(candidate)) {
                    return candidate;
                }
            }
        }
        return peer;
    }

    private static boolean isLiteral(String value) {
        try {
            InetAddress.ofLiteral(value);
            return true;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private record Network(byte[] address, int prefix) {
        static Network parse(String cidr) {
            int slash = cidr.indexOf('/');
            byte[] address = InetAddress.ofLiteral(slash < 0 ? cidr : cidr.substring(0, slash)).getAddress();
            int prefix = slash < 0 ? address.length * 8 : Integer.parseInt(cidr.substring(slash + 1));
            if (prefix < 0 || prefix > address.length * 8) {
                throw new IllegalArgumentException("Invalid trusted proxy network: " + cidr);
            }
            return new Network(address, prefix);
        }

        boolean contains(String literal) {
            byte[] candidate = InetAddress.ofLiteral(literal).getAddress();
            if (candidate.length != address.length) {
                return false;
            }
            int full = prefix / 8;
            for (int i = 0; i < full; i++) {
                if (candidate[i] != address[i]) {
                    return false;
                }
            }
            int rest = prefix % 8;
            return rest == 0 || ((candidate[full] ^ address[full]) & (0xFF << (8 - rest))) == 0;
        }
    }
}
