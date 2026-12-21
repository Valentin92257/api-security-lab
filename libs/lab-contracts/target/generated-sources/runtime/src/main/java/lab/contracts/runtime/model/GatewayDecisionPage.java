package lab.contracts.runtime.model;

import java.net.URI;
import java.util.Objects;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonCreator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import lab.contracts.runtime.model.GatewayDecision;
import org.springframework.lang.Nullable;
import java.time.OffsetDateTime;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;


import java.util.*;
import jakarta.annotation.Generated;

/**
 * GatewayDecisionPage
 */

@Generated(value = "org.openapitools.codegen.languages.SpringCodegen", comments = "Generator version: 7.26.0")
public class GatewayDecisionPage {

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private UUID instanceId;

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private Integer offset;

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private Integer total;

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private Boolean complete;

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private List<@Valid GatewayDecision> items = new ArrayList<>();

  public GatewayDecisionPage() {
    super();
  }

  /**
   * Constructor with only required parameters
   */
  public GatewayDecisionPage(UUID instanceId, Integer offset, Integer total, Boolean complete, List<@Valid GatewayDecision> items) {
    this.instanceId = instanceId;
    this.offset = offset;
    this.total = total;
    this.complete = complete;
    this.items = items;
  }

  public GatewayDecisionPage instanceId(UUID instanceId) {
    this.instanceId = instanceId;
    return this;
  }

  /**
   * Get instanceId
   * @return instanceId
   */
  @NotNull @Valid 
  @JsonProperty("instanceId")
  public UUID getInstanceId() {
    return instanceId;
  }

  @JsonProperty("instanceId")
  public void setInstanceId(UUID instanceId) {
    this.instanceId = instanceId;
  }

  public GatewayDecisionPage offset(Integer offset) {
    this.offset = offset;
    return this;
  }

  /**
   * Get offset
   * minimum: 0
   * maximum: 10000
   * @return offset
   */
  @NotNull @Min(value = 0) @Max(value = 10000) 
  @JsonProperty("offset")
  public Integer getOffset() {
    return offset;
  }

  @JsonProperty("offset")
  public void setOffset(Integer offset) {
    this.offset = offset;
  }

  public GatewayDecisionPage total(Integer total) {
    this.total = total;
    return this;
  }

  /**
   * Get total
   * minimum: 0
   * maximum: 10000
   * @return total
   */
  @NotNull @Min(value = 0) @Max(value = 10000) 
  @JsonProperty("total")
  public Integer getTotal() {
    return total;
  }

  @JsonProperty("total")
  public void setTotal(Integer total) {
    this.total = total;
  }

  public GatewayDecisionPage complete(Boolean complete) {
    this.complete = complete;
    return this;
  }

  /**
   * Gateway сохранил все решения прогона без потерь.
   * @return complete
   */
  @NotNull 
  @JsonProperty("complete")
  public Boolean getComplete() {
    return complete;
  }

  @JsonProperty("complete")
  public void setComplete(Boolean complete) {
    this.complete = complete;
  }

  public GatewayDecisionPage items(List<@Valid GatewayDecision> items) {
    this.items = items;
    return this;
  }

  public GatewayDecisionPage addItemsItem(GatewayDecision itemsItem) {
    if (this.items == null) {
      this.items = new ArrayList<>();
    }
    this.items.add(itemsItem);
    return this;
  }

  /**
   * Get items
   * @return items
   */
  @NotNull @Size(max = 100) 
  @JsonProperty("items")
  public List<@Valid GatewayDecision> getItems() {
    return items;
  }

  @JsonProperty("items")
  public void setItems(List<@Valid GatewayDecision> items) {
    this.items = items;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (o == null || getClass() != o.getClass()) {
      return false;
    }
    GatewayDecisionPage gatewayDecisionPage = (GatewayDecisionPage) o;
    return Objects.equals(this.instanceId, gatewayDecisionPage.instanceId) &&
        Objects.equals(this.offset, gatewayDecisionPage.offset) &&
        Objects.equals(this.total, gatewayDecisionPage.total) &&
        Objects.equals(this.complete, gatewayDecisionPage.complete) &&
        Objects.equals(this.items, gatewayDecisionPage.items);
  }

  @Override
  public int hashCode() {
    return Objects.hash(instanceId, offset, total, complete, items);
  }

  @Override
  public String toString() {
    StringBuilder sb = new StringBuilder();
    sb.append("class GatewayDecisionPage {\n");
    sb.append("    instanceId: ").append(toIndentedString(instanceId)).append("\n");
    sb.append("    offset: ").append(toIndentedString(offset)).append("\n");
    sb.append("    total: ").append(toIndentedString(total)).append("\n");
    sb.append("    complete: ").append(toIndentedString(complete)).append("\n");
    sb.append("    items: ").append(toIndentedString(items)).append("\n");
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

