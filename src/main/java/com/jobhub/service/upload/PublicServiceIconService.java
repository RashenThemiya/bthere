package com.jobhub.service.upload;

import com.jobhub.exception.ResourceNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.io.IOException;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Serves only admin-managed public assets from an otherwise private uploads bucket. */
@Service
@RequiredArgsConstructor
public class PublicServiceIconService {
    private static final int MAX_BYTES = 10 * 1024 * 1024;
    private static final Pattern FILE = Pattern.compile("[A-Za-z0-9_-]{1,100}\\.(jpg|png|webp|svg)");
    private static final Map<String, String> TYPES = Map.of(
            "jpg", "image/jpeg", "png", "image/png", "webp", "image/webp", "svg", "image/svg+xml");
    private final S3Client s3;

    @Value("${app.storage.s3.bucket:}")
    private String bucket;

    public record Icon(byte[] bytes, String contentType) {}

    public Icon load(String file) {
        if (file == null || !FILE.matcher(file).matches()) throw notFound();
        if (bucket == null || bucket.isBlank()) throw new IllegalStateException("AWS_S3_BUCKET is not configured");
        String expected = TYPES.get(file.substring(file.lastIndexOf('.') + 1));
        var request = GetObjectRequest.builder().bucket(bucket).key("service-icons/" + file)
                .range("bytes=0-" + MAX_BYTES).build();
        try (ResponseInputStream<GetObjectResponse> object = s3.getObject(request)) {
            String contentType = object.response().contentType();
            if (contentType == null || !expected.equals(contentType.toLowerCase(Locale.ROOT))) throw notFound();
            Long size = object.response().contentLength();
            if (size != null && size > MAX_BYTES) {
                object.abort();
                throw notFound();
            }
            byte[] bytes = object.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) {
                object.abort();
                throw notFound();
            }
            return new Icon(bytes, expected);
        } catch (S3Exception exception) {
            if (exception.statusCode() == 404 || exception.statusCode() == 403) throw notFound();
            throw exception;
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to read service icon", exception);
        }
    }

    private ResourceNotFoundException notFound() {
        return new ResourceNotFoundException("Service icon not found");
    }
}
