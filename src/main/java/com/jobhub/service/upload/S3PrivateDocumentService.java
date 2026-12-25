package com.jobhub.service.upload;

import com.jobhub.dto.upload.FileUploadResponse;
import com.jobhub.dto.upload.PresignedUrlResponse;
import com.jobhub.security.AuthenticatedUser;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class S3PrivateDocumentService {

    /** The single per-file limit for private uploads: 10 MiB. The multipart request limit is set slightly higher. */
    public static final long MAX_DOCUMENT_BYTES = 10L * 1024L * 1024L;
    private static final Map<String, String> EXTENSIONS = Map.of(
            "application/pdf", ".pdf",
            "image/jpeg", ".jpg",
            "image/png", ".png",
            "image/webp", ".webp"
    );

    private final S3Client s3Client;
    private final S3Presigner s3Presigner;
    /** Optional so standalone tests keep their constructor; production records every customer upload. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.jobhub.repository.customer.CustomerDocumentUploadRepository customerUploads;

    @Value("${app.storage.s3.bucket}")
    private String bucket;

    public FileUploadResponse upload(Long userId, MultipartFile file) {
        return uploadToPrefix("providers/" + userId + "/documents/", file, false);
    }

    /**
     * Customer evidence: the declared type must match the file's content. The upload is recorded so it can be
     * found if it is never submitted.
     */
    public FileUploadResponse uploadCustomer(Long userId, MultipartFile file) {
        var response = uploadToPrefix("customers/" + userId + "/documents/", file, true);
        if (customerUploads != null) {
            var row = new com.jobhub.entity.customer.CustomerDocumentUpload();
            row.setUserId(userId); row.setObjectKey(response.key()); row.setContentType(response.contentType());
            row.setSizeBytes(response.size()); row.setStatus("UPLOADED"); row.setCreatedAt(Instant.now());
            customerUploads.save(row);
        }
        return response;
    }

    private FileUploadResponse uploadToPrefix(String prefix, MultipartFile file, boolean strict) {
        var checked = inspect(file, strict);
        String key = prefix + UUID.randomUUID() + EXTENSIONS.get(checked.contentType());
        return put(key, checked);
    }

    /** Internal entry point for durably reserved registration keys and existing flat private-document uploads. */
    public FileUploadResponse uploadRegistrationObject(String key, MultipartFile file) {
        var checked = inspect(file, false);
        if (!key.matches("providers/[0-9]+/documents/(?:registration|revisions)/[a-f0-9-]+/[a-f0-9-]+\\.(pdf|jpg|png|webp)")) {
            // Normal document uploads retain their original flat namespace.
            if (!key.matches("(?:providers|customers)/[0-9]+/documents/[a-f0-9-]+\\.(pdf|jpg|png|webp)"))
                throw new IllegalArgumentException("Invalid private upload key");
        }
        return put(key, checked);
    }

    private FileUploadResponse put(String key, Checked checked) {
        s3Client.putObject(
                PutObjectRequest.builder()
                        .bucket(requireBucket())
                        .key(key)
                        .contentType(checked.contentType())
                        .contentLength((long) checked.bytes().length)
                        .build(),
                RequestBody.fromBytes(checked.bytes())
        );
        return new FileUploadResponse(key, "s3://" + bucket + "/" + key, checked.contentType(), checked.bytes().length);
    }

    /** Cleanup worker only: a tracked, unsubmitted customer upload past its retention period. */
    public void deleteCustomerUpload(String key) {
        if (key == null || !key.matches("customers/[0-9]+/documents/[a-f0-9-]+\\.(pdf|jpg|png|webp)"))
            throw new IllegalArgumentException("Invalid customer cleanup key");
        s3Client.deleteObject(software.amazon.awssdk.services.s3.model.DeleteObjectRequest.builder()
                .bucket(requireBucket()).key(key).build());
    }

    /** Only unused, tracked registration objects may be passed by the cleanup worker. */
    public void deleteRegistrationObject(String key) {
        if (key == null || !key.matches("providers/[0-9]+/documents/registration/[a-f0-9-]+/[a-f0-9-]+\\.(pdf|jpg|png|webp)"))
            throw new IllegalArgumentException("Invalid registration cleanup key");
        s3Client.deleteObject(software.amazon.awssdk.services.s3.model.DeleteObjectRequest.builder()
                .bucket(requireBucket()).key(key).build());
    }
    /** The evidence worker calls this only after ownership/reservation and reference checks. */
    public void deleteEvidenceObject(String key) {
        if(key==null || !key.matches("providers/[0-9]+/documents/(?:revisions/[a-f0-9-]+/)?[a-f0-9-]+\\.(pdf|jpg|png|webp)")) throw new IllegalArgumentException("Invalid evidence cleanup key");
        s3Client.deleteObject(software.amazon.awssdk.services.s3.model.DeleteObjectRequest.builder().bucket(requireBucket()).key(key).build());
    }

    public PresignedUrlResponse createViewUrl(AuthenticatedUser user, String key) {
        String normalizedKey = normalizeKey(key);
        boolean admin = user.roles().stream().anyMatch(role ->
                "SUPER_ADMIN".equals(role) || role.endsWith("_ADMIN") || "ADMIN".equals(role)
        );
        if(normalizedKey.contains("/documents/revisions/"))
            admin=user.roles().stream().anyMatch(role -> "SUPER_ADMIN".equals(role) || "VERIFICATION_ADMIN".equals(role));
        boolean ownProvider = normalizedKey.startsWith("providers/" + user.id() + "/");
        boolean ownCustomer = user.roles().contains("CUSTOMER")
                && normalizedKey.startsWith("customers/" + user.id() + "/documents/");
        if (!admin && !ownProvider && !ownCustomer) {
            throw new IllegalArgumentException("You cannot access this file");
        }

        return signedViewUrl(normalizedKey);
    }

    /**
     * No-show complaint photo: must be the provider's own private image (POST /uploads/documents). Returns the
     * storage upload time, which the server trusts instead of the phone's clock.
     */
    public java.time.Instant providerPhotoUploadedAt(Long userId, String key) {
        if (userId == null || key == null
                || !key.matches("providers/" + userId + "/documents/[A-Za-z0-9_-]+\\.(?:jpg|png|webp)")) {
            throw new IllegalArgumentException("Photo must be a JPG, PNG or WebP you uploaded with POST /api/v1/uploads/documents");
        }
        try {
            var head = s3Client.headObject(software.amazon.awssdk.services.s3.model.HeadObjectRequest.builder()
                    .bucket(requireBucket()).key(key).build());
            if (!java.util.Set.of("image/jpeg", "image/png", "image/webp").contains(
                    head.contentType() == null ? "" : head.contentType().toLowerCase(java.util.Locale.ROOT))) {
                throw new IllegalArgumentException("Photo must be a JPG, PNG or WebP image");
            }
            return head.lastModified();
        } catch (software.amazon.awssdk.services.s3.model.S3Exception exception) {
            if (exception.statusCode() == 404) throw new IllegalArgumentException("Uploaded photo does not exist");
            throw exception;
        }
    }

    /** Admin review of complaint evidence: a 10-minute link to a provider's private file. */
    public PresignedUrlResponse adminViewUrl(String key) {
        return signedViewUrl(normalizeKey(key));
    }

    /** Only call after resolving an approved, explicitly customer-visible image answer. */
    public PresignedUrlResponse createPublishedProviderImageUrl(Long userId, String key) {
        if (userId == null || key == null
                || !key.matches("providers/" + userId + "/(?:images|documents)/[A-Za-z0-9_-]+\\.(?:jpg|png|webp)")) {
            throw new IllegalArgumentException("Published image must belong to this provider");
        }
        try {
            var head = s3Client.headObject(software.amazon.awssdk.services.s3.model.HeadObjectRequest.builder()
                    .bucket(requireBucket()).key(key).build());
            if (!java.util.Set.of("image/jpeg", "image/png", "image/webp").contains(
                    head.contentType() == null ? "" : head.contentType().toLowerCase(java.util.Locale.ROOT))) {
                throw new IllegalArgumentException("Published file must be a JPG, PNG or WebP image");
            }
        } catch (software.amazon.awssdk.services.s3.model.S3Exception exception) {
            if (exception.statusCode() == 404) throw new IllegalArgumentException("Uploaded image does not exist");
            throw exception;
        }
        return signedViewUrl(key);
    }

    /** Only call for approved, explicitly customer-visible document/file answers. */
    public PresignedUrlResponse createPublishedProviderFileUrl(Long userId, String key) {
        if (userId == null || key == null
                || !key.matches("providers/" + userId + "/(?:images|documents)/[A-Za-z0-9_-]+\\.(?:pdf|jpg|png|webp)")) {
            throw new IllegalArgumentException("Published file must belong to this provider");
        }
        try {
            var head = s3Client.headObject(software.amazon.awssdk.services.s3.model.HeadObjectRequest.builder()
                    .bucket(requireBucket()).key(key).build());
            if (head.contentType() == null || !EXTENSIONS.containsKey(head.contentType().toLowerCase(java.util.Locale.ROOT))) {
                throw new IllegalArgumentException("Published file must be PDF, JPG, PNG or WebP");
            }
        } catch (software.amazon.awssdk.services.s3.model.S3Exception exception) {
            if (exception.statusCode() == 404) throw new IllegalArgumentException("Uploaded file does not exist");
            throw exception;
        }
        return signedViewUrl(key);
    }

    private PresignedUrlResponse signedViewUrl(String normalizedKey) {
        Duration duration = Duration.ofMinutes(10);
        String url = s3Presigner.presignGetObject(
                GetObjectPresignRequest.builder()
                        .signatureDuration(duration)
                        .getObjectRequest(GetObjectRequest.builder()
                                .bucket(requireBucket())
                                .key(normalizedKey)
                                .build())
                        .build()
        ).url().toString();
        return new PresignedUrlResponse(
                normalizedKey,
                url,
                Instant.now().plus(duration)
        );
    }

    record Checked(String contentType, byte[] bytes) {}

    /**
     * Size and declared type for every upload. strict (customer evidence) also checks the actual content: it must be
     * a well-formed PDF, JPEG, PNG or WebP matching the declared type. Provider flows (strict=false) keep their
     * original behaviour unchanged; hardening them is a separate, approved change.
     */
    Checked inspect(MultipartFile file, boolean strict) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Document file is required");
        }
        if (file.getSize() > MAX_DOCUMENT_BYTES) {
            throw new com.jobhub.exception.ApiException(org.springframework.http.HttpStatus.PAYLOAD_TOO_LARGE,
                    "FILE_TOO_LARGE", "File must not exceed 10 MiB (10485760 bytes)");
        }
        String declared = file.getContentType() == null ? null : file.getContentType().toLowerCase(java.util.Locale.ROOT);
        if (declared == null || !EXTENSIONS.containsKey(declared)) {
            throw new com.jobhub.exception.ApiException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "UNSUPPORTED_FILE_TYPE", "Only PDF, JPG, PNG and WebP files are allowed");
        }
        byte[] bytes;
        try { bytes = file.getBytes(); }
        catch (IOException exception) { throw new IllegalStateException("Could not read the uploaded document", exception); }
        if (!strict) return new Checked(declared, bytes);
        String actual = FileSignatures.detect(bytes);
        if (actual == null) {
            throw new com.jobhub.exception.ApiException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "INVALID_FILE_CONTENT", "The file is damaged or is not a PDF, JPG, PNG or WebP file");
        }
        if (strict && !actual.equals(declared)) {
            throw new com.jobhub.exception.ApiException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "FILE_CONTENT_MISMATCH", "The file content does not match its type (" + declared + ")");
        }
        return new Checked(actual, bytes);
    }

    private String normalizeKey(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("File key is required");
        }
        String prefix = "s3://" + requireBucket() + "/";
        String result = value.startsWith(prefix) ? value.substring(prefix.length()) : value;
        if (result.contains("..") || result.startsWith("/")
                || !(result.startsWith("providers/") || result.startsWith("customers/"))) {
            throw new IllegalArgumentException("File key is invalid");
        }
        return result;
    }

    private String requireBucket() {
        if (bucket == null || bucket.isBlank()) {
            throw new IllegalStateException("AWS_S3_BUCKET is not configured");
        }
        return bucket;
    }

    public record CustomerFile(String contentType, long size) {}

    public CustomerFile inspectProviderFile(Long userId, String key) {
        if (key == null || key.contains("..")
                || !key.matches("providers/" + userId + "/documents/[A-Za-z0-9/_-]+\\.[A-Za-z0-9]+")) {
            throw new IllegalArgumentException("File must be a private document owned by this provider");
        }
        try {
            var head = s3Client.headObject(software.amazon.awssdk.services.s3.model.HeadObjectRequest.builder()
                    .bucket(requireBucket()).key(key).build());
            return new CustomerFile(head.contentType(), head.contentLength());
        } catch (software.amazon.awssdk.services.s3.model.S3Exception exception) {
            if (exception.statusCode() == 404) throw new IllegalArgumentException("Uploaded file does not exist");
            throw exception;
        }
    }

    public CustomerFile inspectCustomerFile(Long userId, String key) {
        if (key == null || key.contains("..")
                || !key.matches("customers/" + userId + "/documents/[A-Za-z0-9_-]+\\.[A-Za-z0-9]+")) {
            throw new IllegalArgumentException("File must be a private document owned by this customer");
        }
        try {
            var head = s3Client.headObject(software.amazon.awssdk.services.s3.model.HeadObjectRequest.builder()
                    .bucket(requireBucket()).key(key).build());
            return new CustomerFile(head.contentType(), head.contentLength());
        } catch (software.amazon.awssdk.services.s3.model.S3Exception exception) {
            if (exception.statusCode() == 404) throw new IllegalArgumentException("Uploaded file does not exist");
            throw exception;
        }
    }
}
