package com.jobhub.controller.provider;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.*;

class ProviderCustomSubmissionControllerTest {
    @Test void ifMatchAcceptsTheEtagFormsAndRejectsGarbage() {
        assertThat(ProviderCustomSubmissionController.revision(null)).isNull();
        assertThat(ProviderCustomSubmissionController.revision("*")).isNull();
        assertThat(ProviderCustomSubmissionController.revision("\"7\"")).isEqualTo(7L);
        assertThat(ProviderCustomSubmissionController.revision("W/\"7\"")).isEqualTo(7L);
        assertThat(ProviderCustomSubmissionController.revision("7")).isEqualTo(7L);
        assertThatThrownBy(() -> ProviderCustomSubmissionController.revision("\"abc\""))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
