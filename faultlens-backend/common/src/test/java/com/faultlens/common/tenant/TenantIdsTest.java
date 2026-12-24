package com.faultlens.common.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class TenantIdsTest {
    @Test
    void readsPositiveNumbers() {
        assertThat(TenantIds.parse("1")).hasValue(1L);
        assertThat(TenantIds.parse("9223372036854775807")).hasValue(Long.MAX_VALUE);
    }

    @Test
    void everythingElseIsEmpty() {
        for (String value : new String[] {null, "", " ", "0", "-1", "+1", "01", "1.5", "1e3", "0x1", "abc", "1 ", " 1",
                "1,2", "9223372036854775808", "99999999999999999999", "١"}) {
            assertThat(TenantIds.parse(value)).as("value '%s'", value).isEmpty();
        }
    }
}
