package com.jobhub.service.finance;

import com.jobhub.dto.customer.SavedCardsApi.SavedCard;
import com.jobhub.dto.job.BookingRequestsApi.Checkout;
import com.jobhub.entity.finance.GenieCustomer;
import com.jobhub.exception.ConflictException;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.payments.GenieBookingCheckout;
import com.jobhub.repository.auth.UserRepository;
import com.jobhub.repository.customer.CustomerRepository;
import com.jobhub.repository.finance.GenieCustomerRepository;
import com.jobhub.repository.provider.ServiceProviderRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * A user's saved cards (customers and providers). Cards and tokens are kept by Genie on the user's Genie customer; this server stores only
 * which Genie customer belongs to which user, so a user can see, remove and charge only their own cards.
 */
@Service
public class GenieCardService {
    private final GenieBookingCheckout genie;
    private final GenieCustomerRepository genieCustomers;
    private final UserRepository users;
    private final CustomerRepository customers;
    private final ServiceProviderRepository providers;
    private final String serverTag;

    public GenieCardService(GenieBookingCheckout genie, GenieCustomerRepository genieCustomers, UserRepository users,
                            CustomerRepository customers, ServiceProviderRepository providers,
                            @Value("${app.public-base-url:}") String publicBaseUrl) {
        this.genie = genie; this.genieCustomers = genieCustomers; this.users = users; this.customers = customers;
        this.providers = providers;
        this.serverTag = tag(publicBaseUrl);
    }

    /** Dev and staging share the Genie sandbox; the tag shows in the Genie dashboard which server made a customer. */
    static String tag(String publicBaseUrl) {
        try {
            String host = publicBaseUrl == null || publicBaseUrl.isBlank() ? null : URI.create(publicBaseUrl).getHost();
            return host == null ? "bthere" : host.toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException e) { return "bthere"; }
    }

    /** Saved cards are offered only while Genie is the selected, configured gateway. */
    public boolean available() { return genie.selected() && genie.configured(); }

    @Transactional(readOnly = true)
    public List<SavedCard> list(Long userId) {
        if (!available()) return List.of();
        return existing(userId).map(c -> genie.cards(c).stream()
                .map(t -> new SavedCard(t.id(), t.brand(), t.last4(), t.tokenExpiryMonth(), t.tokenExpiryYear())).toList())
                .orElse(List.of());
    }

    /** Genie page where the customer enters a card to save; nothing is charged. Reload the list afterwards. */
    @Transactional
    public Checkout startAddCard(Long userId) {
        genie.requireReady();
        return genie.addCard(customerFor(userId), "CARD-" + UUID.randomUUID(), userId);
    }

    @Transactional(readOnly = true)
    public void remove(Long userId, String cardId) {
        String customer = ownerOf(userId, cardId);
        genie.removeCard(customer, cardId);
    }

    /** The user's Genie customer id, if this card is one of theirs; otherwise 404 (never reveals other users' cards). */
    @Transactional(readOnly = true)
    public String ownerOf(Long userId, String cardId) {
        String customer = existing(userId).orElseThrow(() -> new ResourceNotFoundException("Saved card not found"));
        if (genie.cards(customer).stream().noneMatch(t -> t.id().equals(cardId)))
            throw new ResourceNotFoundException("Saved card not found");
        return customer;
    }

    /** The user's Genie customer, created at Genie on first use. The user row lock stops a double create. */
    @Transactional
    public String customerFor(Long userId) {
        var found = existing(userId);
        if (found.isPresent()) return found.get();
        var user = users.lockById(userId).filter(u -> "ACTIVE".equals(u.getStatus()))
                .orElseThrow(() -> new ConflictException("Inactive account"));
        found = existing(userId);
        if (found.isPresent()) return found.get();
        var profile = customers.findByUserId(userId).orElse(null);
        String first = profile == null ? null : profile.getFirstName(), last = profile == null ? null : profile.getLastName();
        if (profile == null) {
            var provider = providers == null ? null : providers.findByUserId(userId).orElse(null);
            if (provider != null) { first = provider.getFirstName(); last = provider.getLastName(); }
        }
        String name = ((first == null ? "" : first) + " " + (last == null ? "" : last)).trim();
        if (name == null || name.isBlank()) name = user.getUsername() == null ? "Customer " + userId : user.getUsername();
        // Genie requires an email; customers who signed up by phone get a non-deliverable placeholder.
        String email = user.getEmail() != null && !user.getEmail().isBlank() ? user.getEmail()
                : "customer-" + userId + "@no-email.bthere.invalid";
        String id = genie.createCustomer(name, email, serverTag + "-U" + userId);
        var row = new GenieCustomer(); row.setUserId(userId); row.setMode(genie.fundingMode()); row.setGenieCustomerId(id);
        genieCustomers.save(row);
        return id;
    }

    private java.util.Optional<String> existing(Long userId) {
        return genieCustomers.findByUserIdAndMode(userId, genie.fundingMode()).map(GenieCustomer::getGenieCustomerId);
    }
}
