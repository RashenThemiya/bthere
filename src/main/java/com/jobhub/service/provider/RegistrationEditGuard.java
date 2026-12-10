package com.jobhub.service.provider;

import com.jobhub.entity.provider.ProviderServiceOption;
import com.jobhub.entity.provider.ServiceProviderTypeAssignment;
import com.jobhub.exception.ApiException;
import org.springframework.http.HttpStatus;

import java.util.Collection;
import java.util.Set;

/**
 * Decides whether a provider may change the information of one service registration. Every provider-side mutation
 * of registration information calls this, and the completion summary reports the same decision as editPolicy, so
 * the advisory view and the enforcement can never disagree.
 *
 * <p>Administrative restrictions block edits. A registration the provider paused (providerStatus INACTIVE) stays
 * editable, and no edit ever changes activity. Status values this class does not recognise block edits.</p>
 */
public final class RegistrationEditGuard {
    public static final String REGISTRATION_RESTRICTED = "REGISTRATION_RESTRICTED";
    public static final String REGISTRATION_STATUS_UNKNOWN = "REGISTRATION_STATUS_UNKNOWN";
    public static final String OPTION_RESTRICTED = "OPTION_RESTRICTED";
    public static final String OPTION_STATUS_UNKNOWN = "OPTION_STATUS_UNKNOWN";

    private static final Set<String> ACTIVITY = Set.of("ACTIVE", "INACTIVE");
    private static final Set<String> OPTION_RESTRICTIONS = Set.of("SUSPENDED", "INACTIVE");
    private static final Set<String> OPTION_ADMIN_OK = Set.of("PENDING", "APPROVED", "REJECTED", "ACTIVE");

    private RegistrationEditGuard() {}

    public record EditPolicy(boolean canEditCommon, boolean canEditOptionFields, String reason) {}

    /** Null when the registration itself may be edited, otherwise the reason code. Null statuses are legacy ACTIVE. */
    public static String assignmentRestriction(ServiceProviderTypeAssignment a) {
        String admin = a.getAdminStatus() == null ? "ACTIVE" : a.getAdminStatus();
        String provider = a.getProviderStatus() == null ? "ACTIVE" : a.getProviderStatus();
        String status = a.getStatus() == null ? "ACTIVE" : a.getStatus();
        if (!ACTIVITY.contains(admin) || !ACTIVITY.contains(provider) || !ACTIVITY.contains(status)) {
            return REGISTRATION_STATUS_UNKNOWN;
        }
        return "ACTIVE".equals(admin) ? null : REGISTRATION_RESTRICTED;
    }

    /** Null when the option's own information may be edited, otherwise the reason code. */
    public static String optionRestriction(ProviderServiceOption o) {
        String admin = o.getAdminStatus();
        if (admin == null || OPTION_ADMIN_OK.contains(admin)) return null;
        return OPTION_RESTRICTIONS.contains(admin) ? OPTION_RESTRICTED : OPTION_STATUS_UNKNOWN;
    }

    public static void requireAssignmentEditable(ServiceProviderTypeAssignment a) {
        String reason = assignmentRestriction(a);
        if (reason != null) throw forbidden(reason);
    }

    /** The registration and every listed option must be editable, e.g. all selected options a shared field affects. */
    public static void requireOptionsEditable(ServiceProviderTypeAssignment a, Collection<ProviderServiceOption> options) {
        requireAssignmentEditable(a);
        for (ProviderServiceOption o : options) {
            String reason = optionRestriction(o);
            if (reason != null) throw forbidden(reason);
        }
    }

    public static EditPolicy policy(ServiceProviderTypeAssignment a) {
        String reason = assignmentRestriction(a);
        return new EditPolicy(reason == null, reason == null, reason);
    }

    public static EditPolicy policy(ServiceProviderTypeAssignment a, ProviderServiceOption o) {
        String reason = assignmentRestriction(a);
        if (reason != null) return new EditPolicy(false, false, reason);
        String optionReason = optionRestriction(o);
        return new EditPolicy(true, optionReason == null, optionReason);
    }

    private static ApiException forbidden(String code) {
        return new ApiException(HttpStatus.FORBIDDEN, code, switch (code) {
            case REGISTRATION_RESTRICTED -> "This service registration is restricted and cannot be changed";
            case OPTION_RESTRICTED -> "This service option is restricted and its information cannot be changed";
            default -> "This registration's status does not allow changes";
        });
    }
}
