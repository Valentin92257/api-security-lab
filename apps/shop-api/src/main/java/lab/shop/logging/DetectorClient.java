package lab.shop.logging;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

import java.util.UUID;

/**
 * Декларативный HTTP-клиент для отправки батчей логов {@code LogBatch} в Detector.
 */
@HttpExchange("/internal/v1")
public interface DetectorClient {

    @PostExchange(url = "/runs/{runId}/log-batches", contentType = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> ingestLogs(@PathVariable("runId") UUID runId,
                                    @RequestHeader("X-Request-Id") UUID requestId,
                                    @RequestBody byte[] payload);
}
