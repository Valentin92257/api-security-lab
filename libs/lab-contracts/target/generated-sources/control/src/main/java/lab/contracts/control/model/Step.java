package lab.contracts.control.model;

import java.net.URI;
import java.util.Objects;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.lang.Nullable;
import java.time.OffsetDateTime;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;


import java.util.*;
import jakarta.annotation.Generated;

/**
 * Одна HTTP-попытка runner. Тела запросов и ответов, заголовки и учётные данные не выдаются.
 */

@Generated(value = "org.openapitools.codegen.languages.SpringCodegen", comments = "Generator version: 7.26.0")
public class Step {

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private UUID requestId;

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private UUID runId;

  /**
   * Gets or Sets mode
   */
  public enum ModeEnum {
    VULNERABLE("VULNERABLE"),
    
    PROTECTED("PROTECTED");

    private final String value;

    ModeEnum(String value) {
      this.value = value;
    }

    @JsonValue
    public String getValue() {
      return value;
    }

    @Override
    public String toString() {
      return String.valueOf(value);
    }

    @JsonCreator
    public static ModeEnum fromValue(String value) {
      for (ModeEnum b : ModeEnum.values()) {
        if (b.value.equals(value)) {
          return b;
        }
      }
      throw new IllegalArgumentException("Unexpected value '" + value + "'");
    }
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private ModeEnum mode;

  @JsonInclude(JsonInclude.Include.NON_NULL)
  @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
  private OffsetDateTime startedAt;

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private String method;

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private String route;

  @JsonInclude(JsonInclude.Include.ALWAYS)
  private Integer status = null;

  /**
   * Gets or Sets outcome
   */
  public enum OutcomeEnum {
    RESPONSE("RESPONSE"),
    
    CONTRACT_VIOLATION("CONTRACT_VIOLATION"),
    
    REDIRECT_REJECTED("REDIRECT_REJECTED"),
    
    TIMEOUT("TIMEOUT"),
    
    IO_ERROR("IO_ERROR"),
    
    INTERRUPTED("INTERRUPTED");

    private final String value;

    OutcomeEnum(String value) {
      this.value = value;
    }

    @JsonValue
    public String getValue() {
      return value;
    }

    @Override
    public String toString() {
      return String.valueOf(value);
    }

    @JsonCreator
    public static OutcomeEnum fromValue(String value) {
      for (OutcomeEnum b : OutcomeEnum.values()) {
        if (b.value.equals(value)) {
          return b;
        }
      }
      throw new IllegalArgumentException("Unexpected value '" + value + "'");
    }
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private OutcomeEnum outcome;

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private Long durationMillis;

  public Step() {
    super();
  }

  /**
   * Constructor with only required parameters
   */
  public Step(UUID requestId, UUID runId, ModeEnum mode, OffsetDateTime startedAt, String method, String route, Integer status, OutcomeEnum outcome, Long durationMillis) {
    this.requestId = requestId;
    this.runId = runId;
    this.mode = mode;
    this.startedAt = startedAt;
    this.method = method;
    this.route = route;
    this.status = status;
    this.outcome = outcome;
    this.durationMillis = durationMillis;
  }

  public Step requestId(UUID requestId) {
    this.requestId = requestId;
    return this;
  }

  /**
   * Get requestId
   * @return requestId
   */
  @NotNull @Valid 
  @JsonProperty("requestId")
  public UUID getRequestId() {
    return requestId;
  }

  @JsonProperty("requestId")
  public void setRequestId(UUID requestId) {
    this.requestId = requestId;
  }

  public Step runId(UUID runId) {
    this.runId = runId;
    return this;
  }

  /**
   * Get runId
   * @return runId
   */
  @NotNull @Valid 
  @JsonProperty("runId")
  public UUID getRunId() {
    return runId;
  }

  @JsonProperty("runId")
  public void setRunId(UUID runId) {
    this.runId = runId;
  }

  public Step mode(ModeEnum mode) {
    this.mode = mode;
    return this;
  }

  /**
   * Get mode
   * @return mode
   */
  @NotNull 
  @JsonProperty("mode")
  public ModeEnum getMode() {
    return mode;
  }

  @JsonProperty("mode")
  public void setMode(ModeEnum mode) {
    this.mode = mode;
  }

  public Step startedAt(OffsetDateTime startedAt) {
    this.startedAt = startedAt;
    return this;
  }

  /**
   * Get startedAt
   * @return startedAt
   */
  @NotNull @Valid 
  @JsonProperty("startedAt")
  public OffsetDateTime getStartedAt() {
    return startedAt;
  }

  @JsonProperty("startedAt")
  public void setStartedAt(OffsetDateTime startedAt) {
    this.startedAt = startedAt;
  }

  public Step method(String method) {
    this.method = method;
    return this;
  }

  /**
   * Get method
   * @return method
   */
  @NotNull @Size(min = 1, max = 16) 
  @JsonProperty("method")
  public String getMethod() {
    return method;
  }

  @JsonProperty("method")
  public void setMethod(String method) {
    this.method = method;
  }

  public Step route(String route) {
    this.route = route;
    return this;
  }

  /**
   * Get route
   * @return route
   */
  @NotNull @Pattern(regexp = "^/[^?#]*$") @Size(min = 1, max = 2048) 
  @JsonProperty("route")
  public String getRoute() {
    return route;
  }

  @JsonProperty("route")
  public void setRoute(String route) {
    this.route = route;
  }

  public Step status(Integer status) {
    this.status = status;
    return this;
  }

  /**
   * Get status
   * minimum: 100
   * maximum: 599
   * @return status
   */
  @Min(value = 100) @Max(value = 599) 
  @JsonProperty("status")
  public Integer getStatus() {
    return status;
  }

  @JsonProperty("status")
  public void setStatus(Integer status) {
    this.status = status;
  }

  public Step outcome(OutcomeEnum outcome) {
    this.outcome = outcome;
    return this;
  }

  /**
   * Get outcome
   * @return outcome
   */
  @NotNull 
  @JsonProperty("outcome")
  public OutcomeEnum getOutcome() {
    return outcome;
  }

  @JsonProperty("outcome")
  public void setOutcome(OutcomeEnum outcome) {
    this.outcome = outcome;
  }

  public Step durationMillis(Long durationMillis) {
    this.durationMillis = durationMillis;
    return this;
  }

  /**
   * Get durationMillis
   * minimum: 0
   * maximum: 9007199254740991
   * @return durationMillis
   */
  @NotNull @Min(value = 0L) @Max(value = 9007199254740991L) 
  @JsonProperty("durationMillis")
  public Long getDurationMillis() {
    return durationMillis;
  }

  @JsonProperty("durationMillis")
  public void setDurationMillis(Long durationMillis) {
    this.durationMillis = durationMillis;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (o == null || getClass() != o.getClass()) {
      return false;
    }
    Step step = (Step) o;
    return Objects.equals(this.requestId, step.requestId) &&
        Objects.equals(this.runId, step.runId) &&
        Objects.equals(this.mode, step.mode) &&
        Objects.equals(this.startedAt, step.startedAt) &&
        Objects.equals(this.method, step.method) &&
        Objects.equals(this.route, step.route) &&
        Objects.equals(this.status, step.status) &&
        Objects.equals(this.outcome, step.outcome) &&
        Objects.equals(this.durationMillis, step.durationMillis);
  }

  @Override
  public int hashCode() {
    return Objects.hash(requestId, runId, mode, startedAt, method, route, status, outcome, durationMillis);
  }

  @Override
  public String toString() {
    StringBuilder sb = new StringBuilder();
    sb.append("class Step {\n");
    sb.append("    requestId: ").append(toIndentedString(requestId)).append("\n");
    sb.append("    runId: ").append(toIndentedString(runId)).append("\n");
    sb.append("    mode: ").append(toIndentedString(mode)).append("\n");
    sb.append("    startedAt: ").append(toIndentedString(startedAt)).append("\n");
    sb.append("    method: ").append(toIndentedString(method)).append("\n");
    sb.append("    route: ").append(toIndentedString(route)).append("\n");
    sb.append("    status: ").append(toIndentedString(status)).append("\n");
    sb.append("    outcome: ").append(toIndentedString(outcome)).append("\n");
    sb.append("    durationMillis: ").append(toIndentedString(durationMillis)).append("\n");
    sb.append("}");
    return sb.toString();
  }

  /**
   * Convert the given object to string with each line indented by 4 spaces
   * (except the first line).
   */
  private String toIndentedString(@Nullable Object o) {
    return o == null ? "null" : o.toString().replace("\n", "\n    ");
  }
}

