package lab.contracts.control.model;

import java.net.URI;
import java.util.Objects;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonCreator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import lab.contracts.control.model.TrialStep;
import org.springframework.lang.Nullable;
import java.time.OffsetDateTime;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;


import java.util.*;
import jakarta.annotation.Generated;

/**
 * TrialStepPage
 */

@Generated(value = "org.openapitools.codegen.languages.SpringCodegen", comments = "Generator version: 7.26.0")
public class TrialStepPage {

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private List<@Valid TrialStep> items = new ArrayList<>();

  @JsonInclude(JsonInclude.Include.NON_NULL)
  private Long total;

  public TrialStepPage() {
    super();
  }

  /**
   * Constructor with only required parameters
   */
  public TrialStepPage(List<@Valid TrialStep> items, Long total) {
    this.items = items;
    this.total = total;
  }

  public TrialStepPage items(List<@Valid TrialStep> items) {
    this.items = items;
    return this;
  }

  public TrialStepPage addItemsItem(TrialStep itemsItem) {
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
  @NotNull @Size(min = 0, max = 100) 
  @JsonProperty("items")
  public List<@Valid TrialStep> getItems() {
    return items;
  }

  @JsonProperty("items")
  public void setItems(List<@Valid TrialStep> items) {
    this.items = items;
  }

  public TrialStepPage total(Long total) {
    this.total = total;
    return this;
  }

  /**
   * Get total
   * minimum: 0
   * maximum: 9007199254740991
   * @return total
   */
  @NotNull @Min(value = 0L) @Max(value = 9007199254740991L) 
  @JsonProperty("total")
  public Long getTotal() {
    return total;
  }

  @JsonProperty("total")
  public void setTotal(Long total) {
    this.total = total;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (o == null || getClass() != o.getClass()) {
      return false;
    }
    TrialStepPage trialStepPage = (TrialStepPage) o;
    return Objects.equals(this.items, trialStepPage.items) &&
        Objects.equals(this.total, trialStepPage.total);
  }

  @Override
  public int hashCode() {
    return Objects.hash(items, total);
  }

  @Override
  public String toString() {
    StringBuilder sb = new StringBuilder();
    sb.append("class TrialStepPage {\n");
    sb.append("    items: ").append(toIndentedString(items)).append("\n");
    sb.append("    total: ").append(toIndentedString(total)).append("\n");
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

