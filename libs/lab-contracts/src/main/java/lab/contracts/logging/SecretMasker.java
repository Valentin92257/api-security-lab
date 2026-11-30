package lab.contracts.logging;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Last line of defence for log output: replaces credential-shaped fragments with {@value #MASK}.
 * Code must still avoid logging request bodies, headers and secrets; masking only catches mistakes
 * and framework messages that echo request content.
 */
public final class SecretMasker {
    public static final String MASK = "***";

    /** Authorization header values: {@code Bearer <token>}, {@code Basic <credentials>}. */
    private static final Pattern AUTH_SCHEME = Pattern.compile(
            "(?i)\\b(bearer|basic)(\\s+)[A-Za-z0-9\\-._~+/]{8,}=*");
    /** Compact JWS/JWE: base64url JSON header starting with {"..., then dot-separated parts. */
    private static final Pattern JWT = Pattern.compile(
            "\\beyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]*){1,3}");
    /** Credential keys in JSON, query strings, env-style (JWT_SECRET_PROTECTED=) and key: value text. */
    private static final Pattern KEY_VALUE = Pattern.compile(
            "(?i)(\"?\\b(?:[a-z_]*(?:password|passwd|pwd|token|secret)(?:_[a-z0-9]+)*|api[_-]?key|authorization|"
                    + "cookie|set-cookie)\"?\\s*[:=]\\s*)(\"(?:[^\"\\\\]|\\\\.)*\"|[^\\s,;&}\"]+)");
    /** Jackson echoes the raw unparsed token, for example an unquoted password value. */
    private static final Pattern JACKSON_TOKEN = Pattern.compile("(Unrecognized token ')[^']*(')");

    private SecretMasker() {
    }

    public static String mask(String value) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        String masked = JWT.matcher(value).replaceAll(MASK);
        masked = AUTH_SCHEME.matcher(masked).replaceAll("$1$2" + MASK);
        masked = KEY_VALUE.matcher(masked).replaceAll(match -> Matcher.quoteReplacement(
                match.group(1) + (match.group(2).startsWith("\"") ? "\"" + MASK + "\"" : MASK)));
        return JACKSON_TOKEN.matcher(masked).replaceAll("$1" + MASK + "$2");
    }
}
