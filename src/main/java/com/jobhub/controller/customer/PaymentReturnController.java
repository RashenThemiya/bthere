package com.jobhub.controller.customer;

import com.jobhub.payments.PaymentReturnLinks;
import com.jobhub.security.AuthenticatedUser;
import com.jobhub.service.finance.PaymentReturnService;
import com.jobhub.service.finance.PaymentReturnService.PaymentReturn;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Coming back from a Genie hosted page (add card, booking, top-up, saved-card bank authentication).
 * <ul>
 * <li>GET /api/v1/payments/genie/return?r=... — public browser page; opens the app and shows a "Return to BThere" button.
 *     It never shows or decides the payment outcome.</li>
 * <li>GET /api/v1/payments/returns/{token} — signed-in owner only: the outcome from the server's own records.</li>
 * <li>GET /pay/{flow} and /.well-known/* — the App Link / Universal Link host (fallback page and association files).</li>
 * </ul>
 */
@RestController
public class PaymentReturnController {
    private static final String TOKEN = "[A-Za-z0-9_-]{40,200}";
    private final PaymentReturnService service;
    private final PaymentReturnLinks links;
    private final List<String> androidPackages, androidFingerprints, iosAppIds;

    public PaymentReturnController(PaymentReturnService service, PaymentReturnLinks links,
                                   @Value("${payments.app-links.android-packages:}") String androidPackages,
                                   @Value("${payments.app-links.android-sha256:}") String androidFingerprints,
                                   @Value("${payments.app-links.ios-app-ids:}") String iosAppIds) {
        this.service = service; this.links = links;
        this.androidPackages = list(androidPackages, "[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+");
        this.androidFingerprints = list(androidFingerprints.toUpperCase(), "([0-9A-F]{2}:){31}[0-9A-F]{2}");
        this.iosAppIds = list(iosAppIds, "[A-Z0-9]{10}\\.[A-Za-z0-9.-]+");
    }

    @GetMapping("/api/v1/payments/returns/{token}")
    @PreAuthorize("hasAnyRole('CUSTOMER','SERVICE_PROVIDER')")
    public ResponseEntity<PaymentReturn> status(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable String token) {
        if (!token.matches(TOKEN)) throw new com.jobhub.exception.ResourceNotFoundException("Payment return not found");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.status(user.id(), token));
    }

    /** Where Genie sends the browser. Without a valid token this is the original neutral page, for older app versions. */
    @GetMapping(value = "/api/v1/payments/genie/return", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> returned(@RequestParam(value = "r", required = false) String token) {
        var ticket = token == null || !token.matches(TOKEN) ? null : links.read(token).orElse(null);
        if (ticket == null)
            return html(page("Payment finished", "You can return to the BThere app now.", null, null, false));
        String app = links.appLink(ticket.flow(), token), scheme = links.schemeLink(ticket.flow(), token);
        String button = app != null ? app : scheme;
        return html(page(title(ticket.flow()), "We are opening BThere to show the result. "
                + "If it does not open, tap the button below.", button, app != null ? scheme : null, button != null));
    }

    /** App Link host fallback, shown only when the app did not open (not installed, or links not verified yet). */
    @GetMapping(value = "/pay/{flow}", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> appLinkFallback(@PathVariable String flow, @RequestParam(value = "r", required = false) String token) {
        var ticket = token == null || !token.matches(TOKEN) ? null : links.read(token).orElse(null);
        String scheme = ticket == null ? null : links.schemeLink(ticket.flow(), token);
        return html(page("Open BThere", "Open the BThere app to see the result. "
                + "If the app is not installed, install BThere and sign in.", scheme, null, false));
    }

    @GetMapping(value = "/.well-known/assetlinks.json", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<List<Map<String, Object>>> assetLinks() {
        if (androidPackages.isEmpty() || androidFingerprints.isEmpty()) return ResponseEntity.notFound().build();
        var statements = androidPackages.stream().<Map<String, Object>>map(p -> Map.of(
                "relation", List.of("delegate_permission/common.handle_all_urls"),
                "target", Map.of("namespace", "android_app", "package_name", p, "sha256_cert_fingerprints", androidFingerprints)))
                .toList();
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofHours(1))).body(statements);
    }

    @GetMapping(value = {"/.well-known/apple-app-site-association", "/apple-app-site-association"},
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> appleAppSiteAssociation() {
        if (iosAppIds.isEmpty()) return ResponseEntity.notFound().build();
        var detail = new LinkedHashMap<String, Object>();
        detail.put("appIDs", iosAppIds);
        detail.put("components", List.of(Map.of("/", "/pay/*", "comment", "Return from BThere payment pages")));
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofHours(1)))
                .body(Map.of("applinks", Map.of("details", List.of(detail))));
    }

    static String title(PaymentReturnLinks.Flow flow) {
        return switch (flow) {
            case ADD_CARD -> "Card details sent";
            case BOOKING, BOOKING_SAVED_CARD -> "Booking payment finished";
            case TOPUP, TOPUP_SAVED_CARD -> "Wallet top-up finished";
        };
    }

    private static ResponseEntity<String> html(String body) {
        return ResponseEntity.ok().contentType(MediaType.TEXT_HTML)
                .cacheControl(CacheControl.noStore())
                .header("Referrer-Policy", "no-referrer")
                .header("X-Robots-Tag", "noindex, nofollow")
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy",
                        "default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'")
                .body(body);
    }

    static String page(String title, String text, String button, String secondButton, boolean autoOpen) {
        StringBuilder b = new StringBuilder("<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
                .append("<meta name=\"referrer\" content=\"no-referrer\">");
        if (autoOpen && button != null) b.append("<meta http-equiv=\"refresh\" content=\"1;url=").append(esc(button)).append("\">");
        b.append("<title>").append(esc(title)).append(" · BThere</title><style>")
                .append("body{margin:0;font-family:system-ui,-apple-system,Segoe UI,Roboto,sans-serif;background:#f5f7fb;color:#1b2333}")
                .append(".c{max-width:420px;margin:0 auto;padding:56px 24px;text-align:center}")
                .append(".l{font-weight:800;font-size:28px;letter-spacing:-.5px;color:#0b5fff;margin-bottom:32px}")
                .append("h1{font-size:22px;margin:0 0 12px}p{font-size:16px;line-height:1.5;color:#4a5568;margin:0 0 28px}")
                .append("a.b{display:block;padding:16px;border-radius:12px;background:#0b5fff;color:#fff;font-weight:700;")
                .append("font-size:17px;text-decoration:none;margin-bottom:12px}a.s{background:#e7eefc;color:#0b5fff}")
                .append("small{color:#8a94a6}</style></head><body><main class=\"c\"><div class=\"l\">BThere</div><h1>")
                .append(esc(title)).append("</h1><p>").append(esc(text)).append("</p>");
        if (button != null) b.append("<a class=\"b\" href=\"").append(esc(button)).append("\">Return to BThere</a>");
        if (secondButton != null) b.append("<a class=\"b s\" href=\"").append(esc(secondButton)).append("\">Open the app</a>");
        return b.append("<small>The app checks the result with BThere. This page does not confirm a payment.</small>")
                .append("</main></body></html>").toString();
    }

    private static String esc(String v) {
        return v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
    }
    private static List<String> list(String csv, String pattern) {
        if (csv == null || csv.isBlank()) return List.of();
        return Arrays.stream(csv.split(",")).map(String::trim).filter(s -> s.matches(pattern)).distinct().toList();
    }
}
