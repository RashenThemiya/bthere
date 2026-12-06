package com.jobhub.service.upload;

import com.fasterxml.jackson.databind.JsonNode;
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
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Lists every admin-managed image the mobile apps show, so they can download them once and
 * keep them on the device. Image URLs are immutable (each upload gets a new random key), so a
 * changed icon appears here as a new URL. The version changes whenever any URL is added or removed.
 */
@Service
@RequiredArgsConstructor
public class IconManifestService {
    public static final String ICON = "ICON";
    public static final String COVER = "COVER";
    public static final String MAP_MARKER = "MAP_MARKER";
    public static final String BANNER = "BANNER";

    private final ServiceProviderTypeRepository serviceTypes;
    private final ServiceOptionRepository options;
    private final ServiceOptionMapMarkerRuleRepository markerRules;
    private final ServiceCustomFieldRepository fields;
    private final MarketBannerRepository banners;
    private final S3ImageUploadService images;
    private final ObjectMapper objectMapper;

    public record Asset(String url, String type) {}

    public record Manifest(String version, int count, List<Asset> assets) {}

    /**
     * @param marketId when given, only that market's banners are listed; service assets are
     *                 shared by all markets and are always listed
     */
    @Transactional(readOnly = true)
    public Manifest manifest(Long marketId) {
        // Sorted by URL so the version is stable regardless of database order.
        Map<String, String> assets = new TreeMap<>();

        for (ServiceProviderType type : serviceTypes.findAll()) {
            if (!active(type.getStatus())) continue;
            add(assets, type.getIconUrl(), ICON);
            addMedia(assets, type.getMedia());
        }
        for (ServiceOption option : options.findAll()) {
            if (!active(option.getStatus())) continue;
            addMedia(assets, option.getMedia());
        }
        for (ServiceOptionMapMarkerRule rule : markerRules.findAll()) {
            if (!active(rule.getStatus()) || rule.getMarkerIcon() == null) continue;
            add(assets, rule.getMarkerIcon().getUrl(), MAP_MARKER);
        }
        for (ServiceCustomField field : fields.findAll()) {
            if (!active(field.getStatus())) continue;
            add(assets, url(read(field.getIconJson())), ICON);
            addChoiceIcons(assets, read(field.getOptionsJson()));
        }
        Instant now = Instant.now();
        for (MarketBanner banner : banners.findAll()) {
            if (!active(banner.getStatus())) continue;
            if (marketId != null && !marketId.equals(banner.getMarketId())) continue;
            // Scheduled banners are included so they are already on the device when they start.
            if (banner.getEndsAt() != null && !banner.getEndsAt().isAfter(now)) continue;
            if (banner.getImageKey() == null) continue;
            add(assets, images.publicUrl(banner.getImageKey()), BANNER);
        }

        List<Asset> list = assets.entrySet().stream()
                .map(entry -> new Asset(entry.getKey(), entry.getValue()))
                .toList();
        return new Manifest(version(list), list.size(), list);
    }

    private void addMedia(Map<String, String> assets, List<ServiceMediaValue> media) {
        if (media == null) return;
        for (ServiceMediaValue item : media) {
            // Gallery photos are large and shown only on detail screens; apps load them on demand.
            String type = switch (String.valueOf(item.getMediaType())) {
                case "ICON" -> ICON;
                case "COVER" -> COVER;
                case "MAP_MARKER" -> MAP_MARKER;
                default -> null;
            };
            if (type != null) add(assets, item.getUrl(), type);
        }
    }

    private void addChoiceIcons(Map<String, String> assets, JsonNode choices) {
        if (choices == null || !choices.isArray()) return;
        for (JsonNode choice : choices) {
            if (!choice.isObject()) continue;
            add(assets, url(choice.get("icon")), ICON);
            add(assets, url(choice.get("mapMarkerIcon")), MAP_MARKER);
        }
    }

    private JsonNode read(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            return objectMapper.readTree(json);
        } catch (Exception exception) {
            // One malformed stored value must not break the whole manifest.
            return null;
        }
    }

    private static String url(JsonNode icon) {
        if (icon == null || !icon.isObject()) return null;
        JsonNode url = icon.get("url");
        return url != null && url.isTextual() ? url.asText() : null;
    }

    /** The first type recorded for a URL wins; the same file may serve as icon and marker. */
    private static void add(Map<String, String> assets, String url, String type) {
        String normalized = https(url);
        if (normalized != null) assets.putIfAbsent(normalized, type);
    }

    /** Mobile clients only load HTTPS images; legacy http:// URLs are upgraded like elsewhere. */
    static String https(String url) {
        if (url == null || url.isBlank()) return null;
        String trimmed = url.trim();
        if (trimmed.regionMatches(true, 0, "http://", 0, 7)) return "https://" + trimmed.substring(7);
        return trimmed.regionMatches(true, 0, "https://", 0, 8) ? trimmed : null;
    }

    private static boolean active(String status) {
        return "ACTIVE".equals(status);
    }

    private static String version(List<Asset> assets) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (Asset asset : assets) {
                digest.update((asset.type() + "|" + asset.url() + "\n").getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(digest.digest()).substring(0, 16);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
