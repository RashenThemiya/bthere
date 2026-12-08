package com.jobhub.service.finance;

import com.jobhub.entity.auth.User;
import com.jobhub.entity.customer.Customer;
import com.jobhub.entity.finance.GenieCustomer;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.payments.GenieBookingCheckout;
import com.jobhub.payments.GenieBookingCheckout.CardToken;
import com.jobhub.repository.auth.UserRepository;
import com.jobhub.repository.customer.CustomerRepository;
import com.jobhub.repository.finance.GenieCustomerRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Optional;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class GenieCardServiceTest {
    GenieBookingCheckout genie = mock(GenieBookingCheckout.class);
    GenieCustomerRepository rows = mock(GenieCustomerRepository.class);
    UserRepository users = mock(UserRepository.class);
    CustomerRepository customers = mock(CustomerRepository.class);
    GenieCardService service = new GenieCardService(genie, rows, users, customers, mock(com.jobhub.repository.provider.ServiceProviderRepository.class), "https://staging-api.bthere.site");
    GenieCustomer saved;

    @BeforeEach void setup() {
        when(genie.fundingMode()).thenReturn("GENIE");
        when(genie.selected()).thenReturn(true); when(genie.configured()).thenReturn(true);
        when(rows.findByUserIdAndMode(eq(5L), eq("GENIE"))).thenAnswer(i -> Optional.ofNullable(saved));
        when(rows.save(any())).thenAnswer(i -> saved = i.getArgument(0));
        var user = new User(); user.setStatus("ACTIVE"); user.setUsername("ann");
        when(users.lockById(5L)).thenReturn(Optional.of(user));
        var profile = new Customer(); profile.setFirstName("Ann"); profile.setLastName("Silva");
        when(customers.findByUserId(5L)).thenReturn(Optional.of(profile));
    }

    @Test void createsGenieCustomerOnceWithPlaceholderEmailForPhoneUsers() {
        when(genie.createCustomer("Ann Silva", "customer-5@no-email.bthere.invalid", "staging-api.bthere.site-U5")).thenReturn("cust-1");
        assertThat(service.customerFor(5L)).isEqualTo("cust-1");
        assertThat(service.customerFor(5L)).isEqualTo("cust-1");
        verify(genie, times(1)).createCustomer(any(), any(), any());
        assertThat(saved.getMode()).isEqualTo("GENIE"); assertThat(saved.getUserId()).isEqualTo(5L);
    }

    @Test void listShowsOnlyMaskedDetailsAndIsEmptyWithoutGenie() {
        assertThat(service.list(5L)).isEmpty();
        saved = new GenieCustomer(); saved.setGenieCustomerId("cust-1");
        when(genie.cards("cust-1")).thenReturn(List.of(new CardToken("tok-1", "VISA", "450875xxxxxx1019", "01", "2039", null)));
        var cards = service.list(5L);
        assertThat(cards).singleElement().satisfies(c -> {
            assertThat(c.cardId()).isEqualTo("tok-1"); assertThat(c.last4()).isEqualTo("1019"); assertThat(c.brand()).isEqualTo("VISA");
        });
        when(genie.selected()).thenReturn(false);
        assertThat(service.list(5L)).isEmpty();
    }

    @Test void onlyOwnCardsCanBeChargedOrRemoved() {
        assertThatThrownBy(() -> service.ownerOf(5L, "tok-1")).isInstanceOf(ResourceNotFoundException.class);
        saved = new GenieCustomer(); saved.setGenieCustomerId("cust-1");
        when(genie.cards("cust-1")).thenReturn(List.of(new CardToken("tok-1", "VISA", "x1019", "01", "2039", null)));
        assertThat(service.ownerOf(5L, "tok-1")).isEqualTo("cust-1");
        assertThatThrownBy(() -> service.remove(5L, "tok-other")).isInstanceOf(ResourceNotFoundException.class);
        verify(genie, never()).removeCard(any(), any());
        service.remove(5L, "tok-1"); verify(genie).removeCard("cust-1", "tok-1");
    }

    @Test void serverTagComesFromPublicUrl() {
        assertThat(GenieCardService.tag("https://jobhub.pentarixlabs.com")).isEqualTo("jobhub.pentarixlabs.com");
        assertThat(GenieCardService.tag("")).isEqualTo("bthere");
    }
}
