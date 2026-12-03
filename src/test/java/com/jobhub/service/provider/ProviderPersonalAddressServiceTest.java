package com.jobhub.service.provider;

import com.jobhub.dto.provider.ProviderPersonalAddressApi.Request;
import com.jobhub.entity.provider.ProviderPersonalAddress;
import com.jobhub.entity.provider.ServiceProvider;
import com.jobhub.exception.InvalidFieldsException;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.repository.provider.ProviderPersonalAddressRepository;
import com.jobhub.repository.provider.ServiceProviderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ProviderPersonalAddressServiceTest {
    @Mock ServiceProviderRepository providers;
    @Mock ProviderPersonalAddressRepository addresses;
    @InjectMocks ProviderPersonalAddressService service;

    @BeforeEach void setup() {
        ServiceProvider p = new ServiceProvider(); p.setServiceProviderId(7L); p.setUserId(70L);
        when(providers.findByUserId(70L)).thenReturn(Optional.of(p));
        when(addresses.findById(7L)).thenReturn(Optional.empty());
        when(addresses.saveAndFlush(any())).thenAnswer(i -> {
            ProviderPersonalAddress a = i.getArgument(0);
            a.setUpdatedAt(LocalDateTime.of(2026, 12, 3, 10, 0));
            return a;
        });
    }

    private static Request full() {
        return new Request(" 12 Lake Road ", "", " Colombo ", "Colombo", "Western", "00500", "lk",
                new BigDecimal("6.9271"), new BigDecimal("79.8612"));
    }

    @Test void emptyAddressIsNull() {
        assertThat(service.get(70L).address()).isNull();
    }

    @Test void putTrimsNormalisesAndOnlyWritesTheAddressTable() {
        var a = service.replace(70L, full()).address();
        assertThat(a.addressLine1()).isEqualTo("12 Lake Road");
        assertThat(a.addressLine2()).isNull();
        assertThat(a.city()).isEqualTo("Colombo");
        assertThat(a.countryCode()).isEqualTo("LK");
        assertThat(a.latitude()).isEqualByComparingTo("6.927100");
        assertThat(a.updatedAt()).isNotNull();
        verify(providers, never()).save(any());
    }

    @Test void putIsFullReplacement() {
        ProviderPersonalAddress existing = new ProviderPersonalAddress();
        existing.setServiceProviderId(7L); existing.setProvince("Western"); existing.setPostalCode("00500");
        when(addresses.findById(7L)).thenReturn(Optional.of(existing));
        var a = service.replace(70L, new Request("1 Main St", null, "Kandy", null, null, null, null, null, null)).address();
        assertThat(a.province()).isNull();
        assertThat(a.postalCode()).isNull();
        assertThat(a.latitude()).isNull();
    }

    @Test void oneCoordinateAloneIsRejected() {
        assertThatThrownBy(() -> service.replace(70L,
                new Request("1 Main St", null, "Kandy", null, null, null, null, new BigDecimal("7.29"), null)))
                .isInstanceOfSatisfying(InvalidFieldsException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("COORDINATES_INCOMPLETE");
                    assertThat(e.getErrors()).containsKey("longitude");
                });
        verify(addresses, never()).saveAndFlush(any());
    }

    @Test void clearIsIdempotent() {
        service.clear(70L);
        verify(addresses, never()).delete(any());
        ProviderPersonalAddress existing = new ProviderPersonalAddress(); existing.setServiceProviderId(7L);
        when(addresses.findById(7L)).thenReturn(Optional.of(existing));
        service.clear(70L);
        verify(addresses).delete(existing);
    }

    @Test void noProviderProfileIs404WithCode() {
        assertThatThrownBy(() -> service.get(71L))
                .isInstanceOf(ResourceNotFoundException.class).extracting("code").isEqualTo("PROVIDER_PROFILE_NOT_FOUND");
    }
}
