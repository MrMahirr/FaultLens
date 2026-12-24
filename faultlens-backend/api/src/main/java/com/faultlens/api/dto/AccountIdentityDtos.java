package com.faultlens.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/** DTOs for external identity management under {@code /api/v1/account/identities} (P11 / 15). */
public final class AccountIdentityDtos {
    private AccountIdentityDtos() {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record LinkedIdentityDto(String provider, String email, Instant createdAt) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record AccountIdentitiesResponse(List<LinkedIdentityDto> identities, boolean hasPassword) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record LinkGoogleRequest(@NotBlank @Size(max = 256) String password) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record LinkGoogleResponse(String authorizeUrl) {
    }
}
