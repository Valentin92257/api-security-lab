package lab.shop.logging;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Потокобезопасный тестовый перехватчик записей журнала решений {@code lab.decision}.
 */
public final class DecisionLogCapture implements AutoCloseable {

    private static final JsonMapper JSON_MAPPER = JsonMapper.builder().build();

    private final Logger logger = (Logger) LoggerFactory.getLogger("lab.decision");
    private final List<String> rawDecisions = new CopyOnWriteArrayList<>();
    private final AppenderBase<ILoggingEvent> appender;

    private DecisionLogCapture() {
        this.appender = new AppenderBase<>() {
            @Override
            protected void append(ILoggingEvent event) {
                rawDecisions.add(event.getFormattedMessage());
            }
        };
        this.appender.start();
        this.logger.addAppender(this.appender);
    }

    public static DecisionLogCapture start() {
        return new DecisionLogCapture();
    }

    public List<JsonNode> forRequest(String requestId) {
        return rawDecisions.stream()
                .map(JSON_MAPPER::readTree)
                .filter(node -> requestId.equals(node.path("requestId").asString()))
                .toList();
    }

    public List<JsonNode> forRequestAndPolicy(String requestId, String policyId) {
        return forRequest(requestId).stream()
                .filter(node -> policyId.equals(node.path("policyId").asString()))
                .toList();
    }

    @Override
    public void close() {
        logger.detachAppender(appender);
        appender.stop();
        rawDecisions.clear();
    }
}
