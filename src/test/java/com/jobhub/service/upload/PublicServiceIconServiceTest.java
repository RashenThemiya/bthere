package com.jobhub.service.upload;

import com.jobhub.exception.ResourceNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;

import java.io.ByteArrayInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class PublicServiceIconServiceTest {
    private S3Client s3;
    private PublicServiceIconService service;

    @BeforeEach
    void setUp() {
        s3 = mock(S3Client.class);
        service = new PublicServiceIconService(s3);
        ReflectionTestUtils.setField(service, "bucket", "private-uploads");
    }

    @Test
    void servesOnlyTheRequestedServiceIconWithBoundedRead() {
        var response = GetObjectResponse.builder().contentType("image/png").contentLength(3L).build();
        when(s3.getObject(any(GetObjectRequest.class))).thenReturn(new ResponseInputStream<>(response,
                AbortableInputStream.create(new ByteArrayInputStream(new byte[]{1, 2, 3}))));

        var icon = service.load("icon-1.png");

        assertThat(icon.contentType()).isEqualTo("image/png");
        assertThat(icon.bytes()).containsExactly(1, 2, 3);
        verify(s3).getObject(GetObjectRequest.builder().bucket("private-uploads")
                .key("service-icons/icon-1.png").range("bytes=0-10485760").build());
    }

    @Test
    void rejectsOtherPrefixesAndUnexpectedContentTypes() {
        assertThatThrownBy(() -> service.load("../documents/private.png")).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.load("secret.pdf")).isInstanceOf(ResourceNotFoundException.class);
        verifyNoInteractions(s3);
        var response = GetObjectResponse.builder().contentType("text/html").contentLength(3L).build();
        when(s3.getObject(any(GetObjectRequest.class))).thenReturn(new ResponseInputStream<>(response,
                AbortableInputStream.create(new ByteArrayInputStream(new byte[]{1, 2, 3}))));
        assertThatThrownBy(() -> service.load("icon.png")).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void rejectsOversizedObjects() {
        var response = GetObjectResponse.builder().contentType("image/png").contentLength(10485761L).build();
        when(s3.getObject(any(GetObjectRequest.class))).thenReturn(new ResponseInputStream<>(response,
                AbortableInputStream.create(new ByteArrayInputStream(new byte[]{1}))));
        assertThatThrownBy(() -> service.load("icon.png")).isInstanceOf(ResourceNotFoundException.class);
    }
}
