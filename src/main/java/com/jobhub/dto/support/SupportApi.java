package com.jobhub.dto.support;

import jakarta.validation.constraints.*;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** Help & Support, support requests and legal documents. See docs/HELP_PRIVACY_SECURITY_API.md. */
public final class SupportApi {
    private SupportApi() {}

    public static final String LANGUAGE_REGEX = "^[A-Za-z]{2,3}$";
    public static final String AUDIENCE_REGEX = "^(ALL|CUSTOMER|SERVICE_PROVIDER)$";
    public static final String STATUS_REGEX = "^(ACTIVE|HIDDEN)$";

    // ---- Help content (user) ----

    public record Faq(Long faqId, String category, String question, String answer) {}

    public record Contact(String channel, String label, String value, String availabilityText) {}

    public record Category(String code, String label) {}

    /** language: the language actually used (falls back to "en" when the requested one has no FAQs). */
    public record Help(Long marketId, String audience, String language, String requestedLanguage, List<Faq> faqs,
                       List<Contact> contacts, List<Category> supportCategories) {}

    // ---- Support tickets (user) ----

    public record NewTicket(
            @NotBlank(message = "Category is required")
            String category,
            @NotBlank(message = "Subject is required")
            @Size(min = 3, max = 150, message = "Subject must contain between 3 and 150 characters")
            String subject,
            @NotBlank(message = "Message is required")
            @Size(max = 4000, message = "Message must not exceed 4000 characters")
            String message,
            @Positive(message = "Booking id must be positive")
            Long bookingId
    ) {}

    public record NewMessage(
            @NotBlank(message = "Message is required")
            @Size(max = 4000, message = "Message must not exceed 4000 characters")
            String message
    ) {}

    public record TicketSummary(Long ticketId, String reference, String category, String subject, String status,
                                Long bookingId, Instant createdAt, Instant lastMessageAt, String lastMessageBy,
                                int unreadReplies) {}

    /** authorType USER or SUPPORT. Support replies never carry the agent's identity. */
    public record Message(Long messageId, String authorType, String body, Instant createdAt) {}

    public record Ticket(Long ticketId, String reference, String audience, Long marketId, String category,
                         String subject, String status, Long bookingId, Instant createdAt, Instant lastMessageAt,
                         Instant resolvedAt, Instant closedAt, boolean canReply, List<Message> messages) {}

    public record TicketPage(List<TicketSummary> items, String nextCursor, boolean hasMore) {}

    // ---- Legal documents (public) ----

    public record LegalDocument(Long documentId, String type, String audience, Long marketId, String language,
                                String version, String title, String url, String content, LocalDate effectiveDate,
                                Instant publishedAt) {}

    public record LegalDocuments(List<LegalDocument> documents) {}

    // ---- Legal acceptance (signed-in customer or provider) ----

    /** One document in effect for the caller's app, and whether the caller accepted that exact version. */
    public record LegalRequirement(LegalDocument document, boolean accepted, Instant acceptedAt) {}

    /** allAccepted: every document in effect is accepted (true when none is published). */
    public record LegalAcceptanceStatus(String audience, Long marketId, boolean allAccepted, List<LegalRequirement> documents) {}

    public record LegalAccept(
            @NotEmpty(message = "documentIds is required") @Size(max = 10, message = "At most 10 documentIds")
            List<@NotNull @Positive Long> documentIds,
            @Pattern(regexp = "^(CUSTOMER|SERVICE_PROVIDER)$", message = "Audience must be CUSTOMER or SERVICE_PROVIDER")
            String audience,
            @Positive Long marketId,
            String lang
    ) {}

    // ---- Admin ----

    public record FaqWrite(
            @Positive Long marketId,
            @NotBlank(message = "Language is required") @Pattern(regexp = LANGUAGE_REGEX, message = "Language must be a 2-3 letter code")
            String language,
            @NotBlank(message = "Audience is required") @Pattern(regexp = AUDIENCE_REGEX, message = "Audience must be ALL, CUSTOMER or SERVICE_PROVIDER")
            String audience,
            @Size(max = 50, message = "Category must not exceed 50 characters") String category,
            @NotBlank(message = "Question is required") @Size(max = 300, message = "Question must not exceed 300 characters")
            String question,
            @NotBlank(message = "Answer is required") @Size(max = 10000, message = "Answer must not exceed 10000 characters")
            String answer,
            @Min(0) @Max(100000) Integer sortOrder,
            @NotBlank(message = "Status is required") @Pattern(regexp = STATUS_REGEX, message = "Status must be ACTIVE or HIDDEN")
            String status
    ) {}

    public record AdminFaq(Long faqId, Long marketId, String language, String audience, String category,
                           String question, String answer, int sortOrder, String status, Instant updatedAt) {}

    public record ContactWrite(
            @Positive Long marketId,
            @Pattern(regexp = "^$|" + LANGUAGE_REGEX, message = "Language must be a 2-3 letter code") String language,
            @NotBlank(message = "Audience is required") @Pattern(regexp = AUDIENCE_REGEX, message = "Audience must be ALL, CUSTOMER or SERVICE_PROVIDER")
            String audience,
            @NotBlank(message = "Channel is required") @Pattern(regexp = "^(PHONE|EMAIL|WHATSAPP|WEBSITE)$", message = "Channel must be PHONE, EMAIL, WHATSAPP or WEBSITE")
            String channel,
            @NotBlank(message = "Label is required") @Size(max = 100, message = "Label must not exceed 100 characters")
            String label,
            @NotBlank(message = "Value is required") @Size(max = 255, message = "Value must not exceed 255 characters")
            String value,
            @Size(max = 200, message = "Availability text must not exceed 200 characters") String availabilityText,
            @Min(0) @Max(100000) Integer sortOrder,
            @NotBlank(message = "Status is required") @Pattern(regexp = STATUS_REGEX, message = "Status must be ACTIVE or HIDDEN")
            String status
    ) {}

    public record AdminContact(Long contactId, Long marketId, String language, String audience, String channel,
                               String label, String value, String availabilityText, int sortOrder, String status,
                               Instant updatedAt) {}

    public record LegalWrite(
            @NotBlank(message = "Type is required") @Pattern(regexp = "^(PRIVACY_POLICY|TERMS_OF_SERVICE)$", message = "Type must be PRIVACY_POLICY or TERMS_OF_SERVICE")
            String type,
            @NotBlank(message = "Audience is required") @Pattern(regexp = AUDIENCE_REGEX, message = "Audience must be ALL, CUSTOMER or SERVICE_PROVIDER")
            String audience,
            @Positive Long marketId,
            @NotBlank(message = "Language is required") @Pattern(regexp = LANGUAGE_REGEX, message = "Language must be a 2-3 letter code")
            String language,
            @NotBlank(message = "Version is required") @Size(max = 30, message = "Version must not exceed 30 characters")
            String version,
            @NotBlank(message = "Title is required") @Size(max = 200, message = "Title must not exceed 200 characters")
            String title,
            @Size(max = 500, message = "URL must not exceed 500 characters")
            @Pattern(regexp = "^$|^https://\\S+$", message = "URL must start with https://")
            String url,
            @Size(max = 500000, message = "Content must not exceed 500000 characters") String content,
            @NotNull(message = "Effective date is required") LocalDate effectiveDate
    ) {}

    public record AdminLegalDocument(Long documentId, String type, String audience, Long marketId, String language,
                                     String version, String title, String url, String content, LocalDate effectiveDate,
                                     String status, Instant publishedAt, Instant updatedAt) {}

    public record AdminReply(
            @NotBlank(message = "Message is required") @Size(max = 4000, message = "Message must not exceed 4000 characters")
            String message,
            /** Status after the reply; default AWAITING_USER. */
            @Pattern(regexp = "^(IN_PROGRESS|AWAITING_USER|RESOLVED)$", message = "Status must be IN_PROGRESS, AWAITING_USER or RESOLVED")
            String status
    ) {}

    public record AdminStatus(
            @NotBlank(message = "Status is required")
            @Pattern(regexp = "^(OPEN|IN_PROGRESS|AWAITING_USER|RESOLVED|CLOSED)$", message = "Invalid status")
            String status
    ) {}

    /** Admin view: adds the requester's user id; message authorUserId is visible to admins only. */
    public record AdminMessage(Long messageId, String authorType, Long authorUserId, String body, Instant createdAt) {}

    public record AdminTicket(Long ticketId, String reference, Long userId, String audience, Long marketId,
                              String category, String subject, String status, Long bookingId, Instant createdAt,
                              Instant lastMessageAt, String lastMessageBy, Instant resolvedAt, Instant closedAt,
                              List<AdminMessage> messages) {}
}
