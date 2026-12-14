package lab.contracts.runtime.model;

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
 * Один итог на принятый запрос. При блокировке указывается остановившая запрос политика, при ответе Shop — его HTTP-статус.
 */

@Generated(value = "org.openapitools.codegen.languages.SpringCodegen", comments = "Generator version: 7.26.0")
public class GatewayDecision {

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private UUID requestId;

  /**
   * Gets or Sets decision
   */
  public enum DecisionEnum {
    FORWARDED("FORWARDED"),
    
    BLOCKED("BLOCKED"),
    
    UNKNOWN("UNKNOWN");

    private final String value;

    DecisionEnum(String value) {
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
    public static DecisionEnum fromValue(String value) {
      for (DecisionEnum b : DecisionEnum.values()) {
        if (b.value.equals(value)) {
          return b;
        }
      }
      throw new IllegalArgumentException("Unexpected value '" + value + "'");
    }
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private DecisionEnum decision;

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private @Nullable Integer shopStatus;

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private @Nullable String policyId;

  /**
   * Gets or Sets kind
   */
  public enum KindEnum {
    TECHNICAL("TECHNICAL"),
    
    SECURITY("SECURITY");

    private final String value;

    KindEnum(String value) {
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
    public static KindEnum fromValue(String value) {
      for (KindEnum b : KindEnum.values()) {
        if (b.value.equals(value)) {
          return b;
        }
      }
      throw new IllegalArgumentException("Unexpected value '" + value + "'");
    }
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private @Nullable KindEnum kind;

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private @Nullable String reason;

  public GatewayDecision() {
    super();
  }

  /**
   * Constructor with only required parameters
   */
  public GatewayDecision(UUID requestId, DecisionEnum decision) {
    this.requestId = requestId;
    this.decision = decision;
  }

  public GatewayDecision requestId(UUID requestId) {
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

  public GatewayDecision decision(DecisionEnum decision) {
    this.decision = decision;
    return this;
  }

  /**
   * Get decision
   * @return decision
   */
  @NotNull 
  @JsonProperty("decision")
  public DecisionEnum getDecision() {
    return decision;
  }

  @JsonProperty("decision")
  public void setDecision(DecisionEnum decision) {
    this.decision = decision;
  }

  public GatewayDecision shopStatus(@Nullable Integer shopStatus) {
    this.shopStatus = shopStatus;
    return this;
  }

  /**
   * Get shopStatus
   * minimum: 100
   * maximum: 599
   * @return shopStatus
   */
  @Min(value = 100) @Max(value = 599) 
  @JsonProperty("shopStatus")
  public @Nullable Integer getShopStatus() {
    return shopStatus;
  }

  @JsonProperty("shopStatus")
  public void setShopStatus(@Nullable Integer shopStatus) {
    this.shopStatus = shopStatus;
  }

  public GatewayDecision policyId(@Nullable String policyId) {
    this.policyId = policyId;
    return this;
  }

  /**
   * Get policyId
   * @return policyId
   */
  @Pattern(regexp = "^[a-z][a-z0-9._-]{0,95}$") 
  @JsonProperty("policyId")
  public @Nullable String getPolicyId() {
    return policyId;
  }

  @JsonProperty("policyId")
  public void setPolicyId(@Nullable String policyId) {
    this.policyId = policyId;
  }

  public GatewayDecision kind(@Nullable KindEnum kind) {
    this.kind = kind;
    return this;
  }

  /**
   * Get kind
   * @return kind
   */
  
  @JsonProperty("kind")
  public @Nullable KindEnum getKind() {
    return kind;
  }

  @JsonProperty("kind")
  public void setKind(@Nullable KindEnum kind) {
    this.kind = kind;
  }

  public GatewayDecision reason(@Nullable String reason) {
    this.reason = reason;
    return this;
  }

  /**
   * Get reason
   * @return reason
   */
  @Pattern(regexp = "^[A-Z][A-Z0-9_]{0,95}$") 
  @JsonProperty("reason")
  public @Nullable String getReason() {
    return reason;
  }

  @JsonProperty("reason")
  public void setReason(@Nullable String reason) {
    this.reason = reason;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (o == null || getClass() != o.getClass()) {
      return false;
    }
    GatewayDecision gatewayDecision = (GatewayDecision) o;
    return Objects.equals(this.requestId, gatewayDecision.requestId) &&
        Objects.equals(this.decision, gatewayDecision.decision) &&
        Objects.equals(this.shopStatus, gatewayDecision.shopStatus) &&
        Objects.equals(this.policyId, gatewayDecision.policyId) &&
        Objects.equals(this.kind, gatewayDecision.kind) &&
        Objects.equals(this.reason, gatewayDecision.reason);
  }

  @Override
  public int hashCode() {
    return Objects.hash(requestId, decision, shopStatus, policyId, kind, reason);
  }

  @Override
  public String toString() {
    StringBuilder sb = new StringBuilder();
    sb.append("class GatewayDecision {\n");
    sb.append("    requestId: ").append(toIndentedString(requestId)).append("\n");
    sb.append("    decision: ").append(toIndentedString(decision)).append("\n");
    sb.append("    shopStatus: ").append(toIndentedString(shopStatus)).append("\n");
    sb.append("    policyId: ").append(toIndentedString(policyId)).append("\n");
    sb.append("    kind: ").append(toIndentedString(kind)).append("\n");
    sb.append("    reason: ").append(toIndentedString(reason)).append("\n");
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

