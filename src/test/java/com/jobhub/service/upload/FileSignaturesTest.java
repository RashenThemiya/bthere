package com.jobhub.service.upload;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import com.jobhub.exception.ApiException;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** D6: content is checked from the bytes; synthetic files only. */
class FileSignaturesTest {
    static byte[] pdf() { return "%PDF-1.4\n1 0 obj<<>>endobj\ntrailer<<>>\n%%EOF\n".getBytes(StandardCharsets.ISO_8859_1); }
    static byte[] png(int w, int h) {
        var out = new ByteArrayOutputStream();
        out.writeBytes(new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13, 'I', 'H', 'D', 'R'});
        out.writeBytes(new byte[]{(byte) (w >>> 24), (byte) (w >>> 16), (byte) (w >>> 8), (byte) w,
                (byte) (h >>> 24), (byte) (h >>> 16), (byte) (h >>> 8), (byte) h, 8, 2, 0, 0, 0, 0, 0, 0, 0});
        return out.toByteArray();
    }
    static byte[] jpeg(int w, int h) {
        return new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 4, 'J', 'F',
                (byte) 0xFF, (byte) 0xC0, 0, 11, 8, (byte) (h >> 8), (byte) h, (byte) (w >> 8), (byte) w, 3, 1, 1, 0,
                (byte) 0xFF, (byte) 0xD9};
    }
    static byte[] webp() {
        byte[] b = new byte[30]; System.arraycopy("RIFF".getBytes(), 0, b, 0, 4); b[4] = 22;
        System.arraycopy("WEBPVP8 ".getBytes(), 0, b, 8, 8); return b;
    }

    @Test void detectsEachSupportedTypeFromItsBytes() {
        assertThat(FileSignatures.detect(pdf())).isEqualTo("application/pdf");
        assertThat(FileSignatures.detect(png(800, 600))).isEqualTo("image/png");
        assertThat(FileSignatures.detect(jpeg(800, 600))).isEqualTo("image/jpeg");
        assertThat(FileSignatures.detect(webp())).isEqualTo("image/webp");
    }

    @Test void rejectsUnknownTruncatedAndOversizedContent() {
        assertThat(FileSignatures.detect("<html><script>alert(1)</script></html>".getBytes())).isNull();
        assertThat(FileSignatures.detect("%PDF-1.4 truncated without end marker".getBytes())).isNull();
        assertThat(FileSignatures.detect(png(20000, 20000))).isNull(); // 400 megapixels: decompression bomb
        assertThat(FileSignatures.detect(new byte[]{1, 2, 3})).isNull();
        assertThat(FileSignatures.detect(null)).isNull();
    }

    private S3PrivateDocumentService service(S3Client s3) {
        var service = new S3PrivateDocumentService(s3, mock(S3Presigner.class));
        ReflectionTestUtils.setField(service, "bucket", "test-private");
        return service;
    }

    @Test void customerUploadRejectsMislabelledContentAndStoresNothing() {
        var s3 = mock(S3Client.class);
        var file = new MockMultipartFile("file", "id.jpg", "image/jpeg", pdf());
        assertThatThrownBy(() -> service(s3).uploadCustomer(25L, file))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("FILE_CONTENT_MISMATCH"));
        verifyNoInteractions(s3);
    }

    @Test void customerUploadRejectsDisguisedScripts() {
        var s3 = mock(S3Client.class);
        var file = new MockMultipartFile("file", "id.pdf", "application/pdf", "<script>bad()</script> padding....".getBytes());
        assertThatThrownBy(() -> service(s3).uploadCustomer(25L, file))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("INVALID_FILE_CONTENT"));
        verifyNoInteractions(s3);
    }

    @Test void validCustomerUploadIsStoredWithDetectedTypeUnderOwnPrefix() {
        var s3 = mock(S3Client.class);
        var result = service(s3).uploadCustomer(25L, new MockMultipartFile("file", "a.png", "image/png", png(10, 10)));
        assertThat(result.key()).matches("customers/25/documents/[a-f0-9-]+\\.png");
        assertThat(result.contentType()).isEqualTo("image/png");
        verify(s3).putObject(argThat((PutObjectRequest r) -> "image/png".equals(r.contentType())), any(RequestBody.class));
    }

    @Test void providerUploadBehaviourIsUnchanged() {
        var s3 = mock(S3Client.class);
        var result = service(s3).upload(9L, new MockMultipartFile("file", "a.pdf", "application/pdf", "%PDF-test".getBytes()));
        assertThat(result.contentType()).isEqualTo("application/pdf");
        assertThat(result.key()).startsWith("providers/9/documents/").endsWith(".pdf");
    }

    @Test void limitIsExactlyTenMebibytesWithStructuredError() {
        var s3 = mock(S3Client.class);
        byte[] big = new byte[(int) S3PrivateDocumentService.MAX_DOCUMENT_BYTES + 1];
        System.arraycopy(pdf(), 0, big, 0, pdf().length);
        assertThatThrownBy(() -> service(s3).uploadCustomer(25L, new MockMultipartFile("file", "a.pdf", "application/pdf", big)))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("FILE_TOO_LARGE");
                    assertThat(e.getStatus().value()).isEqualTo(413);
                });
        assertThat(S3PrivateDocumentService.MAX_DOCUMENT_BYTES).isEqualTo(10_485_760L);
    }
}
