package lab.contracts.control.model;

import java.net.URI;
import java.util.Objects;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lab.contracts.control.model.RunProgress;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.lang.Nullable;
import tools.jackson.databind.annotation.JsonDeserialize;
import java.time.OffsetDateTime;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;


import java.util.*;
import jakarta.annotation.Generated;

/**
 * Trial
 */

@Generated(value = "org.openapitools.codegen.languages.SpringCodegen", comments = "Generator version: 7.26.0")
public class Trial {

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private UUID trialId;

  /**
   * Gets or Sets families
   */
  public enum FamiliesEnum {
    CREDENTIAL_STUFFING("CREDENTIAL_STUFFING"),
    
    BOLA("BOLA"),
    
    REPLAY("REPLAY"),
    
    INJECTION("INJECTION"),
    
    BUSINESS_LOGIC("BUSINESS_LOGIC");

    private final String value;

    FamiliesEnum(String value) {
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
    public static FamiliesEnum fromValue(String value) {
      for (FamiliesEnum b : FamiliesEnum.values()) {
        if (b.value.equals(value)) {
          return b;
        }
      }
      throw new IllegalArgumentException("Unexpected value '" + value + "'");
    }
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private Set<FamiliesEnum> families = new LinkedHashSet<>();

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private Integer seed;

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private @Nullable String name;

  @JsonInclude(JsonInclude.Include.NON_NULL)
  @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
  private @Nullable OffsetDateTime businessTimeBase;

  /**
   * Gets or Sets state
   */
  public enum StateEnum {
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
  @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
  private OffsetDateTime createdAt;

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private Long plannedSteps;

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private Long finishedSteps;

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private List<@Valid RunProgress> runs = new ArrayList<>();

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private Boolean cleanupSafe;

  private @Nullable String error = null;

  public Trial() {
    super();
  }

  /**
   * Constructor with only required parameters
   */
  public Trial(UUID trialId, Set<FamiliesEnum> families, Integer seed, StateEnum state, OffsetDateTime createdAt, Long plannedSteps, Long finishedSteps, Boolean cleanupSafe) {
    this.trialId = trialId;
    this.families = families;
    this.seed = seed;
    this.state = state;
    this.createdAt = createdAt;
    this.plannedSteps = plannedSteps;
    this.finishedSteps = finishedSteps;
    this.cleanupSafe = cleanupSafe;
  }

  public Trial trialId(UUID trialId) {
    this.trialId = trialId;
    return this;
  }

  /**
   * Get trialId
   * @return trialId
   */
  @NotNull @Valid 
  @JsonProperty("trialId")
  public UUID getTrialId() {
    return trialId;
  }

  @JsonProperty("trialId")
  public void setTrialId(UUID trialId) {
    this.trialId = trialId;
  }

  public Trial families(Set<FamiliesEnum> families) {
    this.families = families;
    return this;
  }

  public Trial addFamiliesItem(FamiliesEnum familiesItem) {
    if (this.families == null) {
      this.families = new LinkedHashSet<>();
    }
    this.families.add(familiesItem);
    return this;
  }

  /**
   * Get families
   * @return families
   */
  @NotNull @Size(min = 1, max = 5) 
  @JsonProperty("families")
  public Set<FamiliesEnum> getFamilies() {
    return families;
  }

  @JsonDeserialize(as = LinkedHashSet.class)
  @JsonProperty("families")
  public void setFamilies(Set<FamiliesEnum> families) {
    this.families = families;
  }

  public Trial seed(Integer seed) {
    this.seed = seed;
    return this;
  }

  /**
   * Get seed
   * minimum: 0
   * maximum: 2147483647
   * @return seed
   */
  @NotNull @Min(value = 0) @Max(value = 2147483647) 
  @JsonProperty("seed")
  public Integer getSeed() {
    return seed;
  }

  @JsonProperty("seed")
  public void setSeed(Integer seed) {
    this.seed = seed;
  }

  public Trial name(@Nullable String name) {
    this.name = name;
    return this;
  }

  /**
   * Get name
   * @return name
   */
  @Size(min = 1, max = 100) 
  @JsonProperty("name")
  public @Nullable String getName() {
    return name;
  }

  @JsonProperty("name")
  public void setName(@Nullable String name) {
    this.name = name;
  }

  public Trial businessTimeBase(@Nullable OffsetDateTime businessTimeBase) {
    this.businessTimeBase = businessTimeBase;
    return this;
  }

  /**
   * Версия тестовых данных; параметры повтора - families
   * @return businessTimeBase
   */
  @Valid 
  @JsonProperty("businessTimeBase")
  public @Nullable OffsetDateTime getBusinessTimeBase() {
    return businessTimeBase;
  }

  @JsonProperty("businessTimeBase")
  public void setBusinessTimeBase(@Nullable OffsetDateTime businessTimeBase) {
    this.businessTimeBase = businessTimeBase;
  }

  public Trial state(StateEnum state) {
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

  public Trial createdAt(OffsetDateTime createdAt) {
    this.createdAt = createdAt;
    return this;
  }

  /**
   * Get createdAt
   * @return createdAt
   */
  @NotNull @Valid 
  @JsonProperty("createdAt")
  public OffsetDateTime getCreatedAt() {
    return createdAt;
  }

  @JsonProperty("createdAt")
  public void setCreatedAt(OffsetDateTime createdAt) {
    this.createdAt = createdAt;
  }

  public Trial plannedSteps(Long plannedSteps) {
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

  public Trial finishedSteps(Long finishedSteps) {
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

  public Trial runs(List<@Valid RunProgress> runs) {
    this.runs = runs;
    return this;
  }

  public Trial addRunsItem(RunProgress runsItem) {
    if (this.runs == null) {
      this.runs = new ArrayList<>();
    }
    this.runs.add(runsItem);
    return this;
  }

  /**
   * Прогресс по режимам, VULNERABLE затем PROTECTED. Режим, который ещё не начат, имеет state PENDING и runId null.
   * @return runs
   */
  @Size(min = 0, max = 2) 
  @JsonProperty("runs")
  public List<@Valid RunProgress> getRuns() {
    return runs;
  }

  @JsonProperty("runs")
  public void setRuns(List<@Valid RunProgress> runs) {
    this.runs = runs;
  }

  public Trial cleanupSafe(Boolean cleanupSafe) {
    this.cleanupSafe = cleanupSafe;
    return this;
  }

  /**
   * Разрешена подготовка данных следующего испытания.
   * @return cleanupSafe
   */
  @NotNull 
  @JsonProperty("cleanupSafe")
  public Boolean getCleanupSafe() {
    return cleanupSafe;
  }

  @JsonProperty("cleanupSafe")
  public void setCleanupSafe(Boolean cleanupSafe) {
    this.cleanupSafe = cleanupSafe;
  }

  public Trial error(@Nullable String error) {
    this.error = error;
    return this;
  }

  /**
   * Get error
   * @return error
   */
  @Size(max = 500) 
  @JsonProperty("error")
  public @Nullable String getError() {
    return error;
  }

  @JsonProperty("error")
  public void setError(@Nullable String error) {
    this.error = error;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (o == null || getClass() != o.getClass()) {
      return false;
    }
    Trial trial = (Trial) o;
    return Objects.equals(this.trialId, trial.trialId) &&
        Objects.equals(this.families, trial.families) &&
        Objects.equals(this.seed, trial.seed) &&
        Objects.equals(this.name, trial.name) &&
        Objects.equals(this.businessTimeBase, trial.businessTimeBase) &&
        Objects.equals(this.state, trial.state) &&
        Objects.equals(this.createdAt, trial.createdAt) &&
        Objects.equals(this.plannedSteps, trial.plannedSteps) &&
        Objects.equals(this.finishedSteps, trial.finishedSteps) &&
        Objects.equals(this.runs, trial.runs) &&
        Objects.equals(this.cleanupSafe, trial.cleanupSafe) &&
        Objects.equals(this.error, trial.error);
  }

  @Override
  public int hashCode() {
    return Objects.hash(trialId, families, seed, name, businessTimeBase, state, createdAt, plannedSteps, finishedSteps, runs, cleanupSafe, error);
  }

  @Override
  public String toString() {
    StringBuilder sb = new StringBuilder();
    sb.append("class Trial {\n");
    sb.append("    trialId: ").append(toIndentedString(trialId)).append("\n");
    sb.append("    families: ").append(toIndentedString(families)).append("\n");
    sb.append("    seed: ").append(toIndentedString(seed)).append("\n");
    sb.append("    name: ").append(toIndentedString(name)).append("\n");
    sb.append("    businessTimeBase: ").append(toIndentedString(businessTimeBase)).append("\n");
    sb.append("    state: ").append(toIndentedString(state)).append("\n");
    sb.append("    createdAt: ").append(toIndentedString(createdAt)).append("\n");
    sb.append("    plannedSteps: ").append(toIndentedString(plannedSteps)).append("\n");
    sb.append("    finishedSteps: ").append(toIndentedString(finishedSteps)).append("\n");
    sb.append("    runs: ").append(toIndentedString(runs)).append("\n");
    sb.append("    cleanupSafe: ").append(toIndentedString(cleanupSafe)).append("\n");
    sb.append("    error: ").append(toIndentedString(error)).append("\n");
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

