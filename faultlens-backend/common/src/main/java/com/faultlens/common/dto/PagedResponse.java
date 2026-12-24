package com.faultlens.common.dto;

import jakarta.annotation.Nullable;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public class PagedResponse<T> {
    private List<T> content;
    private int page;
    private int size;
    /** Total matching rows, or {@code null} when the endpoint did not run a count query (e.g. text search). */
    @Nullable
    private Long totalElements;
    /** Total pages, or {@code null} when {@link #totalElements} was not counted. */
    @Nullable
    private Integer totalPages;
    /** Whether at least one more page follows this one. */
    private boolean hasNext;
}
