package com.jobhub.service.provider;

import com.jobhub.dto.provider.ProviderPersonalAddressApi.Address;
import com.jobhub.dto.provider.ProviderPersonalAddressApi.Request;
import com.jobhub.dto.provider.ProviderPersonalAddressApi.Response;
import com.jobhub.entity.provider.ProviderPersonalAddress;
import com.jobhub.entity.provider.ServiceProvider;
import com.jobhub.exception.InvalidFieldsException;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.repository.provider.ProviderPersonalAddressRepository;
import com.jobhub.repository.provider.ServiceProviderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The provider's personal (home) address. It is stored on its own and deliberately touches nothing else: service
 * areas, coverage, matching and the provider's market are unchanged by every call here.
 */
@Service
@RequiredArgsConstructor
public class ProviderPersonalAddressService {
    private final ServiceProviderRepository providers;
    private final ProviderPersonalAddressRepository addresses;

    @Transactional(readOnly = true)
    public Response get(Long userId) {
        return new Response(addresses.findById(providerId(userId)).map(ProviderPersonalAddressService::toApi).orElse(null));
    }

    /** Full replacement of the address (creates it on first save). */
    @Transactional
    public Response replace(Long userId, Request in) {
        Long providerId = providerId(userId);
        if ((in.latitude() == null) != (in.longitude() == null)) {
            Map<String, String> errors = new LinkedHashMap<>();
            String message = "Send both latitude and longitude, or neither";
            errors.put(in.latitude() == null ? "latitude" : "longitude", message);
            throw new InvalidFieldsException(message, "COORDINATES_INCOMPLETE", errors);
        }
        ProviderPersonalAddress a = addresses.findById(providerId).orElseGet(() -> {
            ProviderPersonalAddress created = new ProviderPersonalAddress();
            created.setServiceProviderId(providerId);
            return created;
        });
        a.setAddressLine1(in.addressLine1().trim());
        a.setAddressLine2(optional(in.addressLine2()));
        a.setCity(in.city().trim());
        a.setDistrict(optional(in.district()));
        a.setProvince(optional(in.province()));
        String postal = optional(in.postalCode());
        a.setPostalCode(postal == null ? null : postal.toUpperCase(Locale.ROOT));
        String country = optional(in.countryCode());
        a.setCountryCode(country == null ? null : country.toUpperCase(Locale.ROOT));
        a.setLatitude(coordinate(in.latitude()));
        a.setLongitude(coordinate(in.longitude()));
        return new Response(toApi(addresses.saveAndFlush(a)));
    }

    /** Clears the address. Idempotent: clearing an address that is not set is not an error. */
    @Transactional
    public void clear(Long userId) {
        Long providerId = providerId(userId);
        addresses.findById(providerId).ifPresent(addresses::delete);
    }

    private Long providerId(Long userId) {
        return providers.findByUserId(userId).map(ServiceProvider::getServiceProviderId)
                .orElseThrow(() -> new ResourceNotFoundException("Service provider profile has not been completed",
                        "PROVIDER_PROFILE_NOT_FOUND"));
    }

    private static Address toApi(ProviderPersonalAddress a) {
        return new Address(a.getAddressLine1(), a.getAddressLine2(), a.getCity(), a.getDistrict(), a.getProvince(),
                a.getPostalCode(), a.getCountryCode(), a.getLatitude(), a.getLongitude(),
                a.getUpdatedAt() == null ? null : a.getUpdatedAt().atZone(ZoneId.systemDefault()).toInstant());
    }

    private static BigDecimal coordinate(BigDecimal value) {
        return value == null ? null : value.setScale(6, RoundingMode.HALF_UP);
    }

    private static String optional(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
