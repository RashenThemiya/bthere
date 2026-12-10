package com.jobhub.service.provider;

import com.jobhub.entity.provider.ProviderServiceOption;
import com.jobhub.entity.provider.ServiceProviderTypeAssignment;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RegistrationEditGuardTest {
    private ServiceProviderTypeAssignment assignment(String status, String admin, String provider) {
        var a = new ServiceProviderTypeAssignment();
        a.setStatus(status); a.setAdminStatus(admin); a.setProviderStatus(provider);
        return a;
    }

    private ProviderServiceOption option(String admin) {
        var o = new ProviderServiceOption(); o.setAdminStatus(admin); return o;
    }

    @Test void matrixOfRegistrationStates() {
        assertThat(RegistrationEditGuard.assignmentRestriction(assignment("ACTIVE", "ACTIVE", "ACTIVE"))).isNull();
        assertThat(RegistrationEditGuard.assignmentRestriction(assignment(null, null, null))).isNull();
        assertThat(RegistrationEditGuard.assignmentRestriction(assignment("INACTIVE", "ACTIVE", "INACTIVE"))).isNull();
        assertThat(RegistrationEditGuard.assignmentRestriction(assignment("INACTIVE", "INACTIVE", "ACTIVE")))
                .isEqualTo("REGISTRATION_RESTRICTED");
        assertThat(RegistrationEditGuard.assignmentRestriction(assignment("ACTIVE", "SUSPENDED", "ACTIVE")))
                .isEqualTo("REGISTRATION_STATUS_UNKNOWN");
        assertThat(RegistrationEditGuard.assignmentRestriction(assignment("REMOVED", "ACTIVE", "ACTIVE")))
                .isEqualTo("REGISTRATION_STATUS_UNKNOWN");
    }

    @Test void matrixOfOptionStates() {
        for (String ok : new String[]{null, "PENDING", "APPROVED", "REJECTED", "ACTIVE"}) {
            assertThat(RegistrationEditGuard.optionRestriction(option(ok))).isNull();
        }
        assertThat(RegistrationEditGuard.optionRestriction(option("SUSPENDED"))).isEqualTo("OPTION_RESTRICTED");
        assertThat(RegistrationEditGuard.optionRestriction(option("INACTIVE"))).isEqualTo("OPTION_RESTRICTED");
        assertThat(RegistrationEditGuard.optionRestriction(option("ARCHIVED"))).isEqualTo("OPTION_STATUS_UNKNOWN");
    }

    @Test void policyReportsTheSameDecision() {
        var open = assignment("ACTIVE", "ACTIVE", "ACTIVE");
        assertThat(RegistrationEditGuard.policy(open, option("SUSPENDED")))
                .isEqualTo(new RegistrationEditGuard.EditPolicy(true, false, "OPTION_RESTRICTED"));
        assertThat(RegistrationEditGuard.policy(assignment("INACTIVE", "INACTIVE", "ACTIVE"), option("APPROVED")))
                .isEqualTo(new RegistrationEditGuard.EditPolicy(false, false, "REGISTRATION_RESTRICTED"));
        assertThat(RegistrationEditGuard.policy(open)).isEqualTo(new RegistrationEditGuard.EditPolicy(true, true, null));
    }
}
