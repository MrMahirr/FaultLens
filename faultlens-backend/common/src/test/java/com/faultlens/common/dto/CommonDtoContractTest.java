package com.faultlens.common.dto;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;
import tools.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;

class CommonDtoContractTest {
    @Test
    void restEnvelopeUsesSnakeCaseJsonNaming() {
        JsonNaming naming = ApiResponse.class.getAnnotation(JsonNaming.class);

        assertThat(naming).isNotNull();
        assertThat(naming.value()).isEqualTo(PropertyNamingStrategies.SnakeCaseStrategy.class);
    }

    @Test
    void logGroupDtoUsesSnakeCaseJsonNaming() {
        JsonNaming naming = LogGroupDto.class.getAnnotation(JsonNaming.class);

        assertThat(naming).isNotNull();
        assertThat(naming.value()).isEqualTo(PropertyNamingStrategies.SnakeCaseStrategy.class);
    }

    @Test
    void apiResponseFactoryPopulatesSuccessEnvelope() {
        ApiResponse<String> response = ApiResponse.ok("payload");

        assertThat(response.isSuccess()).isTrue();
        assertThat(response.getData()).isEqualTo("payload");
        assertThat(response.getMessage()).isEqualTo("OK");
        assertThat(response.getTimestamp()).isNotNull();
    }

    @Test
    void pagedResponseSerializesHasNextAndNullableTotals() {
        JsonMapper mapper = JsonMapper.builder().build();
        PagedResponse<String> slice = PagedResponse.<String>builder()
                .content(List.of("a"))
                .page(0)
                .size(1)
                .totalElements(null)
                .totalPages(null)
                .hasNext(true)
                .build();

        JsonNode tree = mapper.readTree(mapper.writeValueAsString(slice));

        assertThat(tree.propertyNames())
                .containsExactlyInAnyOrder("content", "page", "size", "total_elements", "total_pages", "has_next");
        assertThat(tree.get("total_elements").isNull()).isTrue();
        assertThat(tree.get("total_pages").isNull()).isTrue();
        assertThat(tree.get("has_next").asBoolean()).isTrue();
    }
}
