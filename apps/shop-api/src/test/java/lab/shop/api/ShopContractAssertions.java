package lab.shop.api;

import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import lab.contracts.json.ContractJsonSupport;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

final class ShopContractAssertions {

    private static final JsonMapper JSON = ContractJsonSupport.createJsonMapper();
    private static final SchemaRegistry SCHEMAS = SchemaRegistry.withDefaultDialect(
            SpecificationVersion.DRAFT_2020_12,
            builder -> builder.schemaRegistryConfig(SchemaRegistryConfig.builder()
                    .formatAssertionsEnabled(true)
                    .locale(Locale.ENGLISH)
                    .build()));

    private ShopContractAssertions() {
    }

    /** Validate the original JSON, preserving missing, null and unexpected properties. */
    static JsonNode assertBodyMatchesResponse(String body, String responseName) {
        String mediaType = responseName.equals("Error") ? "application~1problem+json" : "application~1json";
        var schema = SCHEMAS.getSchema(SchemaLocation.of(
                "classpath:contracts/shop-api.openapi.yaml#/components/responses/"
                        + responseName + "/content/" + mediaType + "/schema"));
        JsonNode json = JSON.readTree(body);
        assertThat(schema.validate(json))
                .as("Shop response %s: %s", responseName, body)
                .isEmpty();
        return json;
    }
}
