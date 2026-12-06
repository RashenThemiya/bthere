package com.jobhub.controller.upload;

import com.jobhub.service.upload.PublicServiceIconService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/public/service-icons")
public class PublicServiceIconController {
    private final PublicServiceIconService service;

    @GetMapping("/{file}")
    public ResponseEntity<byte[]> icon(@PathVariable String file) {
        var icon = service.load(file);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(icon.contentType()))
                // Every upload gets a new random file name, so a URL's bytes never change:
                // clients may keep it for a year and must never revalidate it.
                .cacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "default-src 'none'; sandbox")
                .header("Content-Disposition", "inline")
                .body(icon.bytes());
    }
}
