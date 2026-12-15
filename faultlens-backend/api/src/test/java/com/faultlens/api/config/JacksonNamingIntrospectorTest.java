package com.faultlens.api.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.faultlens.api.dto.AlarmDto;
import com.faultlens.common.dto.PagedResponse;
import io.swagger.v3.core.converter.AnnotatedType;
import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.core.util.Json31;
import io.swagger.v3.oas.models.media.Schema;
import jakarta.annotation.Nullable;
import jakarta.validation.constraints.Positive;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;
import tools.jackson.databind.json.JsonMapper;

/**
 * The OpenAPI model resolver must name properties exactly like the Jackson 3 mapper that writes
 * the JSON: per class, from the Jackson 3 {@code @JsonNaming}.
 */
class JacksonNamingIntrospectorTest {

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record Snake(String retryCount, int maxValue) {}

    /** No @JsonNaming: the mapper writes the Java names, so the document must too. */
    record Plain(String retryCount) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record Explicit(@JsonProperty("customName") String retryCount, String otherField) {}

    @JsonNaming(PropertyNamingStrategies.KebabCaseStrategy.class)
    record Kebab(String retryCount) {}

    record Constrained(@Nullable String note, @Positive int count) {}

    private static Map<String, Schema> resolve(Class<?> type) {
        ModelConverters converters = new ModelConverters();
        converters.addConverter(new OpenApiConfig().wireNamingModelResolver());
        return converters.readAll(new AnnotatedType(type));
    }

    private static Schema<?> property(Class<?> type, String name) {
        return (Schema<?>) resolve(type).get(type.getSimpleName()).getProperties().get(name);
    }

    private static Iterable<String> properties(Class<?> type) {
        return resolve(type).get(type.getSimpleName()).getProperties().keySet();
    }

    @Test
    void appliesTheJackson3NamingOfTheClass() {
        assertThat(properties(Snake.class)).containsExactlyInAnyOrder("retry_count", "max_value");
    }

    @Test
    void keepsJavaNamesWithoutJsonNaming() {
        assertThat(properties(Plain.class)).containsExactly("retryCount");
    }

    @Test
    void explicitJsonPropertyWins() {
        assertThat(properties(Explicit.class)).containsExactlyInAnyOrder("customName", "other_field");
    }

    @Test
    void delegatesToTheDeclaredStrategy() {
        assertThat(properties(Kebab.class)).containsExactly("retry-count");
    }

    @Test
    void realDtoMatchesItsJson() throws Exception {
        AlarmDto alarm = new AlarmDto();
        Iterable<String> json = JsonMapper.builder().build()
                .readTree(JsonMapper.builder().build().writeValueAsString(alarm)).propertyNames();
        assertThat(properties(AlarmDto.class)).containsExactlyInAnyOrderElementsOf(json);
    }

    /**
     * The document is OpenAPI 3.1, so are its schemas: nullability as a type array (not the 3.0
     * `nullable` flag), exclusiveMinimum as a number (not the 3.0 boolean).
     */
    @Test
    void emitsOpenApi31Schemas() {
        assertThat(property(Constrained.class, "note").getTypes()).containsExactlyInAnyOrder("string", "null");
        assertThat(property(Constrained.class, "note").getNullable()).isNull();
        assertThat(property(Constrained.class, "count").getExclusiveMinimumValue()).isEqualByComparingTo("0");
    }

    @Test
    void pagedResponseSchemaIncludesHasNextAndTotals() throws Exception {
        assertThat(properties(PagedResponse.class))
                .containsExactlyInAnyOrder("content", "has_next", "page", "size", "total_elements", "total_pages");
        assertThat(property(PagedResponse.class, "has_next").getTypes()).containsExactly("boolean");
        Schema<?> totalElements = property(PagedResponse.class, "total_elements");
        assertThat(totalElements.getTypes()).containsExactly("integer", "null");
        assertThat(totalElements.getNullable()).isNull();
        assertThat(totalElements.getFormat()).isEqualTo("int64");
        assertThat(Json31.mapper().writeValueAsString(totalElements))
                .isEqualTo("{\"type\":[\"integer\",\"null\"],\"format\":\"int64\"}");
        Schema<?> totalPages = property(PagedResponse.class, "total_pages");
        assertThat(totalPages.getTypes()).containsExactly("integer", "null");
        assertThat(totalPages.getNullable()).isNull();
        assertThat(totalPages.getFormat()).isEqualTo("int32");
        assertThat(Json31.mapper().writeValueAsString(totalPages))
                .isEqualTo("{\"type\":[\"integer\",\"null\"],\"format\":\"int32\"}");
    }
}
