package com.jobhub.service.customer;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobhub.dto.customer.CustomerRequirementsApi.Target;
import com.jobhub.entity.customer.*;
import com.jobhub.repository.customer.CustomerRepository;
import com.jobhub.service.engagement.GeneralNoticeCatalog;
import com.jobhub.service.engagement.GeneralNoticeWriter;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * Customer document notices: inbox row plus FCM push through the general notice writer, committed with the
 * review/edit transaction. One notice per document, even when the document serves several services. The operation
 * key makes each notice at-most-once. Push text is generic: no rejection reason, file key, URL or document value.
 */
@Component @RequiredArgsConstructor
public class CustomerDocumentNotices {
    public static final String APPROVED = "CUSTOMER_DOCUMENT_APPROVED", REJECTED = "CUSTOMER_DOCUMENT_REJECTED",
            ACTION_REQUIRED = "CUSTOMER_DOCUMENT_ACTION_REQUIRED", EXPIRING_SOON = "CUSTOMER_DOCUMENT_EXPIRING_SOON",
            EXPIRED = "CUSTOMER_DOCUMENT_EXPIRED";
    static final String REFERENCE = "CUSTOMER_REQUIREMENT";

    private final GeneralNoticeWriter writer;
    private final CustomerRepository customers;
    private final ObjectMapper mapper;

    /** After an admin review decision. */
    public void reviewed(CustomerRequirementSubmission s, CustomerRequirement r) {
        String type = "APPROVED".equals(s.getStatus()) ? APPROVED : "REJECTED".equals(s.getStatus()) ? REJECTED : null;
        if (type == null) return;
        send(s, r, type, "review:" + s.getSubmissionId() + ":" + s.getAnswerVersion() + ":" + s.getStatus(), s.getStatus());
    }

    /** The admin changed the requirement, so the customer's answer no longer counts until resubmitted. */
    public void actionRequired(CustomerRequirementSubmission s, CustomerRequirement r) {
        send(s, r, ACTION_REQUIRED, "definition:" + s.getSubmissionId() + ":" + r.getDefinitionVersion(), "MISSING");
    }

    public void expiringSoon(CustomerRequirementSubmission s, CustomerRequirement r) {
        send(s, r, EXPIRING_SOON, "expiring:" + s.getSubmissionId() + ":" + s.getAnswerVersion() + ":" + s.getExpiresOn(), s.getStatus());
    }

    public void expired(CustomerRequirementSubmission s, CustomerRequirement r) {
        send(s, r, EXPIRED, "expired:" + s.getSubmissionId() + ":" + s.getAnswerVersion() + ":" + s.getExpiresOn(), "EXPIRED");
    }

    private void send(CustomerRequirementSubmission s, CustomerRequirement r, String type, String key, String status) {
        var customer = customers.findById(s.getCustomerId()).orElse(null);
        if (customer == null || customer.getUserId() == null) return;
        Map<String, String> context = new LinkedHashMap<>();
        context.put("requirementId", r.getRequirementId().toString());
        context.put("requirementCode", r.getCode());
        context.put("status", status);
        context.put("answerVersion", String.valueOf(s.getAnswerVersion()));
        context.put("definitionVersion", String.valueOf(r.getDefinitionVersion()));
        Set<String> serviceIds = new LinkedHashSet<>(), optionIds = new LinkedHashSet<>();
        boolean global = false;
        for (var t : targets(r)) {
            if ("GLOBAL".equals(t.scope())) global = true;
            if (t.serviceTypeId() != null) serviceIds.add(t.serviceTypeId().toString());
            if (t.optionId() != null) optionIds.add(t.optionId().toString());
        }
        context.put("scope", global ? "GLOBAL" : "TARGETED");
        if (!serviceIds.isEmpty()) context.put("serviceTypeIds", String.join(",", serviceIds));
        if (!optionIds.isEmpty()) context.put("optionIds", String.join(",", optionIds));
        var text = GeneralNoticeCatalog.text(type);
        writer.write(customer.getUserId(), "CUSTOMER", type, text[0], text[1], REFERENCE, r.getRequirementId(),
                "creq:" + key, context);
    }

    private List<Target> targets(CustomerRequirement r) {
        try { return r.getTargetsJson() == null ? List.of() : mapper.readValue(r.getTargetsJson(), new TypeReference<>() {}); }
        catch (Exception e) { return List.of(); }
    }
}
