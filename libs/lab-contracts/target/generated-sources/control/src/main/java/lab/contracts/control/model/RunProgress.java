package lab.contracts.control.model;

import java.net.URI;
import java.util.Objects;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.util.UUID;
import org.springframework.lang.Nullable;
import java.time.OffsetDateTime;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;


import java.util.*;
import jakarta.annotation.Generated;

/**
 * RunProgress
 */

@Generated(value = "org.openapitools.codegen.languages.SpringCodegen", comments = "Generator version: 7.26.0")
public class RunProgress {

  @JsonInclude(JsonInclude.Include.ALWAYS)
  private UUID runId = null;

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

  /**
   * Gets or Sets state
   */
  public enum StateEnum {
    PENDING("PENDING"),
    
    PREPARING("PREPARING"),
    
    RUNNING("RUNNING"),
    
    FINALIZING("FINALIZING"),
    
    COMPLETED("COMPLETED"),
    
    FAILED("FAILED"),
    
    CANCELLED("CANCELLED"),
    
    INCONCLUSIVE("INCONCLUSIVE");

    private final String value;

    StateEnum(String value) {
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
    public static StateEnum fromValue(String value) {
      for (StateEnum b : StateEnum.values()) {
        if (b.value.equals(value)) {
          return b;
        }
      }
      throw new IllegalArgumentException("Unexpected value '" + value + "'");
    }
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private StateEnum state;

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private Long plannedSteps;

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private Long finishedSteps;

  public RunProgress() {
    super();
  }

  /**
   * Constructor with only required parameters
   */
  public RunProgress(UUID runId, ModeEnum mode, StateEnum state, Long plannedSteps, Long finishedSteps) {
    this.runId = runId;
    this.mode = mode;
    this.state = state;
    this.plannedSteps = plannedSteps;
    this.finishedSteps = finishedSteps;
  }

  public RunProgress runId(UUID runId) {
    this.runId = runId;
    return this;
  }

  /**
   * Get runId
   * @return runId
   */
  @Valid 
  @JsonProperty("runId")
  public UUID getRunId() {
    return runId;
  }

  @JsonProperty("runId")
  public void setRunId(UUID runId) {
    this.runId = runId;
  }

  public RunProgress mode(ModeEnum mode) {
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

  public RunProgress state(StateEnum state) {
    this.state = state;
    return this;
  }

  /**
   * Get state
   * @return state
   */
  @NotNull 
  @JsonProperty("state")
  public StateEnum getState() {
    return state;
  }

  @JsonProperty("state")
  public void setState(StateEnum state) {
    this.state = state;
  }

  public RunProgress plannedSteps(Long plannedSteps) {
    this.plannedSteps = plannedSteps;
    return this;
  }

  /**
   * Get plannedSteps
   * minimum: 0
   * maximum: 9007199254740991
   * @return plannedSteps
   */
  @NotNull @Min(value = 0L) @Max(value = 9007199254740991L) 
  @JsonProperty("plannedSteps")
  public Long getPlannedSteps() {
    return plannedSteps;
  }

  @JsonProperty("plannedSteps")
  public void setPlannedSteps(Long plannedSteps) {
    this.plannedSteps = plannedSteps;
  }

  public RunProgress finishedSteps(Long finishedSteps) {
    this.finishedSteps = finishedSteps;
    return this;
  }

  /**
   * Get finishedSteps
   * minimum: 0
   * maximum: 9007199254740991
   * @return finishedSteps
   */
  @NotNull @Min(value = 0L) @Max(value = 9007199254740991L) 
  @JsonProperty("finishedSteps")
  public Long getFinishedSteps() {
    return finishedSteps;
  }

  @JsonProperty("finishedSteps")
  public void setFinishedSteps(Long finishedSteps) {
    this.finishedSteps = finishedSteps;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (o == null || getClass() != o.getClass()) {
      return false;
    }
    RunProgress runProgress = (RunProgress) o;
    return Objects.equals(this.runId, runProgress.runId) &&
        Objects.equals(this.mode, runProgress.mode) &&
        Objects.equals(this.state, runProgress.state) &&
        Objects.equals(this.plannedSteps, runProgress.plannedSteps) &&
        Objects.equals(this.finishedSteps, runProgress.finishedSteps);
  }

  @Override
  public int hashCode() {
    return Objects.hash(runId, mode, state, plannedSteps, finishedSteps);
  }

  @Override
  public String toString() {
    StringBuilder sb = new StringBuilder();
    sb.append("class RunProgress {\n");
    sb.append("    runId: ").append(toIndentedString(runId)).append("\n");
    sb.append("    mode: ").append(toIndentedString(mode)).append("\n");
    sb.append("    state: ").append(toIndentedString(state)).append("\n");
    sb.append("    plannedSteps: ").append(toIndentedString(plannedSteps)).append("\n");
    sb.append("    finishedSteps: ").append(toIndentedString(finishedSteps)).append("\n");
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

