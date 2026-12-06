package com.jobhub.service.upload;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobhub.entity.market.MarketBanner;
import com.jobhub.entity.provider.ServiceCustomField;
import com.jobhub.entity.provider.ServiceMediaValue;
import com.jobhub.entity.provider.ServiceOption;
import com.jobhub.entity.provider.ServiceOptionMapMarkerRule;
import com.jobhub.entity.provider.ServiceProviderType;
import com.jobhub.repository.market.MarketBannerRepository;
import com.jobhub.repository.provider.ServiceCustomFieldRepository;
import com.jobhub.repository.provider.ServiceOptionMapMarkerRuleRepository;
import com.jobhub.repository.provider.ServiceOptionRepository;
import com.jobhub.repository.provider.ServiceProviderTypeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class IconManifestServiceTest {
    private static final String BASE = "https://api.example.com/api/v1/public/service-icons/";

    private ServiceProviderTypeRepository serviceTypes;
    private ServiceOptionRepository options;
    private ServiceOptionMapMarkerRuleRepository markerRules;
    private ServiceCustomFieldRepository fields;
    private MarketBannerRepository banners;
    private IconManifestService service;

    @BeforeEach
    void setUp() {
        serviceTypes = mock(ServiceProviderTypeRepository.class);
        options = mock(ServiceOptionRepository.class);
        markerRules = mock(ServiceOptionMapMarkerRuleRepository.class);
        fields = mock(ServiceCustomFieldRepository.class);
        banners = mock(MarketBannerRepository.class);
        S3ImageUploadService images = mock(S3ImageUploadService.class);
        when(images.publicUrl("service-icons/banner-1.png")).thenReturn(BASE + "banner-1.png");
        when(images.publicUrl("service-icons/banner-2.png")).thenReturn(BASE + "banner-2.png");
        when(images.publicUrl("service-icons/old.png")).thenReturn(BASE + "old.png");
        service = new IconManifestService(serviceTypes, options, markerRules, fields, banners, images, new ObjectMapper());

        when(serviceTypes.findAll()).thenReturn(List.of(
                type("ACTIVE", "http://api.example.com/api/v1/public/service-icons/legacy.png",
                        media("ICON", BASE + "caregiver.png"), media("GALLERY", BASE + "photo.jpg")),
                type("INACTIVE", BASE + "hidden.png")));
        when(options.findAll()).thenReturn(List.of(option("ACTIVE",
                media("ICON", BASE + "hospital.png"), media("MAP_MARKER", BASE + "caregiver.png"))));
        when(markerRules.findAll()).thenReturn(List.of(rule("ACTIVE", BASE + "marker.png"), rule("INACTIVE", BASE + "x.png")));
        when(fields.findAll()).thenReturn(List.of(field("ACTIVE", "{\"key\":\"k\",\"url\":\"" + BASE + "field.png\"}",
                "[\"plain\",{\"value\":\"CAR\",\"icon\":{\"key\":\"k\",\"url\":\"" + BASE + "car.png\"}},"
                        + "{\"value\":\"VAN\",\"mapMarkerIcon\":{\"key\":\"k\",\"url\":\"" + BASE + "van.png\"}}]")));
        when(banners.findAll()).thenReturn(List.of(
                banner(1L, "ACTIVE", "service-icons/banner-1.png", null),
                banner(2L, "ACTIVE", "service-icons/banner-2.png", Instant.now().plusSeconds(3600)),
                banner(1L, "ACTIVE", "service-icons/old.png", Instant.now().minusSeconds(60))));
    }

    @Test
    void listsActiveImagesOnceWithHttpsUrlsAndSkipsGalleryAndExpiredBanners() {
        var manifest = service.manifest(null);

        assertThat(manifest.assets()).extracting(IconManifestService.Asset::url).containsExactly(
                BASE + "banner-1.png", BASE + "banner-2.png", BASE + "car.png", BASE + "caregiver.png",
                BASE + "field.png", BASE + "hospital.png", BASE + "legacy.png", BASE + "marker.png", BASE + "van.png");
        assertThat(manifest.count()).isEqualTo(9);
        assertThat(manifest.assets()).filteredOn(a -> a.url().endsWith("banner-1.png"))
                .extracting(IconManifestService.Asset::type).containsExactly("BANNER");
        assertThat(manifest.assets()).filteredOn(a -> a.url().endsWith("van.png"))
                .extracting(IconManifestService.Asset::type).containsExactly("MAP_MARKER");
    }

    @Test
    void marketFilterAppliesOnlyToBanners() {
        var manifest = service.manifest(1L);

        assertThat(manifest.assets()).extracting(IconManifestService.Asset::url)
                .contains(BASE + "banner-1.png", BASE + "caregiver.png")
                .doesNotContain(BASE + "banner-2.png");
    }

    @Test
    void versionIsStableAndChangesWhenAnImageChanges() {
        String first = service.manifest(null).version();
        assertThat(service.manifest(null).version()).isEqualTo(first).hasSize(16);

        when(options.findAll()).thenReturn(List.of(option("ACTIVE", media("ICON", BASE + "hospital-v2.png"))));

        assertThat(service.manifest(null).version()).isNotEqualTo(first);
    }

    @Test
    void malformedStoredJsonIsIgnored() {
        when(fields.findAll()).thenReturn(List.of(field("ACTIVE", "{not json", "also not json")));

        assertThat(service.manifest(null).assets()).isNotEmpty();
    }

    private static ServiceMediaValue media(String type, String url) {
        ServiceMediaValue value = new ServiceMediaValue();
        value.setMediaType(type);
        value.setObjectKey("service-icons/" + url.substring(url.lastIndexOf('/') + 1));
        value.setUrl(url);
        value.setDisplayOrder(0);
        return value;
    }

    private static ServiceProviderType type(String status, String iconUrl, ServiceMediaValue... media) {
        ServiceProviderType type = new ServiceProviderType();
        type.setStatus(status);
        type.setIconUrl(iconUrl);
        type.setMedia(new ArrayList<>(List.of(media)));
        return type;
    }

    private static ServiceOption option(String status, ServiceMediaValue... media) {
        ServiceOption option = new ServiceOption();
        option.setStatus(status);
        option.setMedia(new ArrayList<>(List.of(media)));
        return option;
    }

    private static ServiceOptionMapMarkerRule rule(String status, String url) {
        ServiceOptionMapMarkerRule rule = new ServiceOptionMapMarkerRule();
        rule.setStatus(status);
        rule.setMarkerIcon(media("MAP_MARKER", url));
        return rule;
    }

    private static ServiceCustomField field(String status, String iconJson, String optionsJson) {
        ServiceCustomField field = new ServiceCustomField();
        field.setStatus(status);
        field.setIconJson(iconJson);
        field.setOptionsJson(optionsJson);
        return field;
    }

    private static MarketBanner banner(Long marketId, String status, String key, Instant endsAt) {
        MarketBanner banner = new MarketBanner();
        banner.setMarketId(marketId);
        banner.setStatus(status);
        banner.setImageKey(key);
        banner.setEndsAt(endsAt);
        return banner;
    }
}
