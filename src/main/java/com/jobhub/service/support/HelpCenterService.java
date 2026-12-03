package com.jobhub.service.support;

import com.jobhub.dto.support.SupportApi.*;
import com.jobhub.entity.market.Market;
import com.jobhub.entity.support.HelpFaq;
import com.jobhub.entity.support.SupportContact;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.repository.market.MarketRepository;
import com.jobhub.repository.support.HelpFaqRepository;
import com.jobhub.repository.support.SupportContactRepository;
import com.jobhub.security.AuthenticatedUser;
import com.jobhub.service.provider.ProviderMarketLookupService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.ZoneId;
import java.util.List;
import java.util.Locale;

/** FAQs, support contacts and support categories for Help & Support, plus their admin maintenance. */
@Service
@RequiredArgsConstructor
public class HelpCenterService {
    public static final String DEFAULT_LANGUAGE = "en";
    /** Fixed support-request categories (code → English label). */
    public static final List<Category> CATEGORIES = List.of(
            new Category("BOOKING", "Bookings"),
            new Category("PAYMENT", "Payments and refunds"),
            new Category("PAYOUT", "Earnings and withdrawals"),
            new Category("ACCOUNT", "Account and profile"),
            new Category("TECHNICAL", "App problem"),
            new Category("SAFETY", "Safety concern"),
            new Category("FEEDBACK", "Feedback"),
            new Category("OTHER", "Something else"));

    private final HelpFaqRepository faqs;
    private final SupportContactRepository contacts;
    private final MarketRepository markets;
    private final ProviderMarketLookupService providerMarkets;

    public static boolean validCategory(String code) {
        return code != null && CATEGORIES.stream().anyMatch(c -> c.code().equals(code));
    }

    @Transactional(readOnly = true)
    public Help help(AuthenticatedUser user, Long marketId, String lang, String audienceParam) {
        String audience = SupportAudience.resolve(user.roles(), audienceParam);
        Market market = null;
        if (marketId != null) market = market(marketId);
        else if (SupportAudience.PROVIDER.equals(audience)) {
            Long own = providerMarkets.findActiveMarketId(user.id());
            if (own != null) market = markets.findById(own).orElse(null);
        }
        Long effectiveMarket = market == null ? null : market.getMarketId();
        String requested = SupportAudience.language(lang);
        if (requested == null && market != null) requested = SupportAudience.language(market.getLocale());
        if (requested == null) requested = DEFAULT_LANGUAGE;

        List<String> audiences = List.of(audience, SupportAudience.ALL);
        String used = requested;
        List<HelpFaq> list = faqs.findVisible(requested, audiences, effectiveMarket);
        if (list.isEmpty() && !DEFAULT_LANGUAGE.equals(requested)) {
            used = DEFAULT_LANGUAGE;
            list = faqs.findVisible(DEFAULT_LANGUAGE, audiences, effectiveMarket);
        }
        return new Help(effectiveMarket, audience, used, requested,
                list.stream().map(f -> new Faq(f.getFaqId(), f.getCategory(), f.getQuestion(), f.getAnswer())).toList(),
                contacts.findVisible(requested, audiences, effectiveMarket).stream()
                        .map(c -> new Contact(c.getChannel(), c.getLabel(), c.getValue(), c.getAvailabilityText())).toList(),
                CATEGORIES);
    }

    // ---- admin ----

    @Transactional(readOnly = true)
    public Page<AdminFaq> listFaqs(Long marketId, String language, String audience, String status, int page, int size) {
        return faqs.search(marketId, SupportAudience.language(language), upper(audience), upper(status), PageRequest.of(page, size))
                .map(HelpCenterService::adminFaq);
    }

    @Transactional
    public AdminFaq createFaq(FaqWrite in) {
        return adminFaq(faqs.save(apply(new HelpFaq(), in)));
    }

    @Transactional
    public AdminFaq updateFaq(Long faqId, FaqWrite in) {
        return adminFaq(faqs.save(apply(faq(faqId), in)));
    }

    @Transactional
    public void deleteFaq(Long faqId) {
        faqs.delete(faq(faqId));
    }

    @Transactional(readOnly = true)
    public List<AdminContact> listContacts(Long marketId, String status) {
        return contacts.search(marketId, upper(status)).stream().map(HelpCenterService::adminContact).toList();
    }

    @Transactional
    public AdminContact createContact(ContactWrite in) {
        return adminContact(contacts.save(apply(new SupportContact(), in)));
    }

    @Transactional
    public AdminContact updateContact(Long contactId, ContactWrite in) {
        return adminContact(contacts.save(apply(contact(contactId), in)));
    }

    @Transactional
    public void deleteContact(Long contactId) {
        contacts.delete(contact(contactId));
    }

    private HelpFaq apply(HelpFaq f, FaqWrite in) {
        if (in.marketId() != null) market(in.marketId());
        f.setMarketId(in.marketId());
        f.setLanguage(SupportAudience.language(in.language()));
        f.setAudience(in.audience());
        f.setCategory(blankToNull(in.category()));
        f.setQuestion(in.question().trim());
        f.setAnswer(in.answer().trim());
        f.setSortOrder(in.sortOrder() == null ? 0 : in.sortOrder());
        f.setStatus(in.status());
        return f;
    }

    private SupportContact apply(SupportContact c, ContactWrite in) {
        if (in.marketId() != null) market(in.marketId());
        c.setMarketId(in.marketId());
        c.setLanguage(SupportAudience.language(in.language()));
        c.setAudience(in.audience());
        c.setChannel(in.channel());
        c.setLabel(in.label().trim());
        c.setValue(in.value().trim());
        c.setAvailabilityText(blankToNull(in.availabilityText()));
        c.setSortOrder(in.sortOrder() == null ? 0 : in.sortOrder());
        c.setStatus(in.status());
        return c;
    }

    private Market market(Long marketId) {
        return markets.findById(marketId).orElseThrow(() -> new ResourceNotFoundException("Market not found", "MARKET_NOT_FOUND"));
    }

    private HelpFaq faq(Long id) {
        return faqs.findById(id).orElseThrow(() -> new ResourceNotFoundException("FAQ not found", "FAQ_NOT_FOUND"));
    }

    private SupportContact contact(Long id) {
        return contacts.findById(id).orElseThrow(() -> new ResourceNotFoundException("Support contact not found", "SUPPORT_CONTACT_NOT_FOUND"));
    }

    private static AdminFaq adminFaq(HelpFaq f) {
        return new AdminFaq(f.getFaqId(), f.getMarketId(), f.getLanguage(), f.getAudience(), f.getCategory(),
                f.getQuestion(), f.getAnswer(), f.getSortOrder(), f.getStatus(),
                f.getUpdatedAt() == null ? null : f.getUpdatedAt().atZone(ZoneId.systemDefault()).toInstant());
    }

    private static AdminContact adminContact(SupportContact c) {
        return new AdminContact(c.getContactId(), c.getMarketId(), c.getLanguage(), c.getAudience(), c.getChannel(),
                c.getLabel(), c.getValue(), c.getAvailabilityText(), c.getSortOrder(), c.getStatus(),
                c.getUpdatedAt() == null ? null : c.getUpdatedAt().atZone(ZoneId.systemDefault()).toInstant());
    }

    private static String upper(String value) {
        return value == null || value.isBlank() ? null : value.trim().toUpperCase(Locale.ROOT);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
