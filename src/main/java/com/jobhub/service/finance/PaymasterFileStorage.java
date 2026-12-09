package com.jobhub.service.finance;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import java.util.UUID;

/** Paymaster files in the private bucket, under paymaster_exports/. Never served by a public or presigned URL. */
@Component
public class PaymasterFileStorage {
    private final S3Client s3;
    private final String bucket;

    public PaymasterFileStorage(S3Client s3, @Value("${app.storage.s3.bucket:}") String bucket) {
        this.s3 = s3; this.bucket = bucket;
    }

    public String put(long exportId, String fileName, byte[] content) {
        String key = "paymaster_exports/" + exportId + "/" + UUID.randomUUID() + ".txt";
        s3.putObject(PutObjectRequest.builder().bucket(bucket()).key(key).contentType("text/plain; charset=windows-1252")
                .contentLength((long) content.length).build(), RequestBody.fromBytes(content));
        return key;
    }

    public byte[] get(String key) {
        return s3.getObjectAsBytes(GetObjectRequest.builder().bucket(bucket()).key(key).build()).asByteArray();
    }

    public void deleteQuietly(String key) {
        try { s3.deleteObject(DeleteObjectRequest.builder().bucket(bucket()).key(key).build()); }
        catch (RuntimeException ignored) { /* the database rolls back; a stray object is harmless and private */ }
    }

    private String bucket() {
        if (bucket == null || bucket.isBlank()) throw new IllegalStateException("File storage is not configured");
        return bucket;
    }
}
