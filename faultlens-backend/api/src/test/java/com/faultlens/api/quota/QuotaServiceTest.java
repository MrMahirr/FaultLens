package com.faultlens.api.quota;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faultlens.common.exception.ConflictException;
import org.junit.jupiter.api.Test;

class QuotaServiceTest {
    @Test
    void atTheLimitTheMessageNamesTheKindAndTheLimit() {
        assertThatThrownBy(() -> QuotaService.require(3, "projects", 3))
                .isInstanceOf(ConflictException.class)
                .hasMessage("This workspace has reached its limit of 3 projects")
                .hasFieldOrPropertyWithValue("errorCode", "QUOTA_EXCEEDED");
    }

    @Test
    void aWorkspaceOverALoweredLimitCannotAddEither() {
        assertThatThrownBy(() -> QuotaService.require(2, "members", 5)).isInstanceOf(ConflictException.class);
    }

    @Test
    void belowTheLimitThereIsRoom() {
        assertThatCode(() -> QuotaService.require(3, "projects", 2)).doesNotThrowAnyException();
        assertThat(new WorkspaceLimits(1, 2, 3, 4).sources()).isEqualTo(4);
    }
}
