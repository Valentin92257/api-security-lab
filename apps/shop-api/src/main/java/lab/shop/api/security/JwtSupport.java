package lab.shop.api.security;

import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

final class JwtSupport {

    private static final long MIN_USER_ID = 1L;
    private static final long MAX_USER_ID = 9_007_199_254_740_991L;
    private static final Pattern POSITIVE_ID_PATTERN = Pattern.compile("[1-9][0-9]{0,15}");

    static SecretKey key(String secret) {
        return new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }

    static JwtDecoder decoder(JwtProperties props) {
        return decoder(props, Clock.systemUTC());
    }

    static JwtDecoder decoder(JwtProperties props, Clock clock) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(key(props.secret()))
                .macAlgorithm(MacAlgorithm.HS256)
                .build();
        JwtTimestampValidator timestamp = new JwtTimestampValidator(Duration.ofSeconds(5));   // exp и nbf
        timestamp.setClock(clock);
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                timestamp,
                new JwtClaimValidator<Instant>(JwtClaimNames.EXP, Objects::nonNull),
                new JwtClaimValidator<>(JwtClaimNames.SUB, JwtSupport::isValidSubject),
                new JwtIssuerValidator(props.issuer()),
                new JwtClaimValidator<List<String>>(JwtClaimNames.AUD,
                        aud -> aud != null && aud.contains(props.audience()))));
        return decoder;
    }

    private static boolean isValidSubject(String subject) {
        if (subject == null || !POSITIVE_ID_PATTERN.matcher(subject).matches()) {
            return false;
        }
        long userId = Long.parseLong(subject);
        return userId >= MIN_USER_ID && userId <= MAX_USER_ID;
    }
}
