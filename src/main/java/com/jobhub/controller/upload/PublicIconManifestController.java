package com.jobhub.controller.upload;

import com.jobhub.service.upload.IconManifestService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public list of the admin-managed images the apps should keep on the device. Clients send the
 * last ETag in If-None-Match and receive 304 with no body when nothing changed.
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/public/icon-manifest")
public class PublicIconManifestController {
    private final IconManifestService service;

    @GetMapping
    public ResponseEntity<IconManifestService.Manifest> manifest(
            @RequestParam(required = false) Long marketId,
            @RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch) {
        IconManifestService.Manifest manifest = service.manifest(marketId);
        String etag = "\"" + manifest.version() + "\"";
        // Always revalidate: the list itself changes whenever an admin changes an image.
        CacheControl cacheControl = CacheControl.noCache().cachePublic();
        if (etag.equals(ifNoneMatch)) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED).eTag(etag).cacheControl(cacheControl).build();
        }
        return ResponseEntity.ok().eTag(etag).cacheControl(cacheControl).body(manifest);
    }
}
