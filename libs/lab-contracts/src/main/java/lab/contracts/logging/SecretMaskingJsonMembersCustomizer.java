package lab.contracts.logging;

import org.springframework.boot.json.JsonWriter;
import org.springframework.boot.logging.structured.StructuredLoggingJsonMembersCustomizer;

/**
 * Masks every string value of a structured (JSON) log event: message, stack trace, MDC and key-value pairs.
 * Enabled per application with
 * {@code logging.structured.json.customizer=lab.contracts.logging.SecretMaskingJsonMembersCustomizer}.
 */
public class SecretMaskingJsonMembersCustomizer implements StructuredLoggingJsonMembersCustomizer<Object> {
    @Override
    public void customize(JsonWriter.Members<Object> members) {
        members.applyingValueProcessor(JsonWriter.ValueProcessor.of(String.class, SecretMasker::mask));
    }
}
