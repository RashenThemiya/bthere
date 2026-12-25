package com.jobhub.service.customer;

import com.jobhub.entity.customer.*;
import com.jobhub.repository.customer.*;
import com.jobhub.service.upload.S3PrivateDocumentService;
import org.junit.jupiter.api.*;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.*;
import java.util.*;
import java.util.function.Consumer;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** D5 cleanup safety and D2 expiry notices, with synthetic rows only. */
class CustomerDocumentLifecycleTest {
    CustomerRequirementSubmissionRepository submissions = mock(CustomerRequirementSubmissionRepository.class);
    CustomerRequirementRepository requirements = mock(CustomerRequirementRepository.class);
    CustomerDocumentUploadRepository uploads = mock(CustomerDocumentUploadRepository.class);
    CustomerDocumentNotices notices = mock(CustomerDocumentNotices.class);
    S3PrivateDocumentService files = mock(S3PrivateDocumentService.class);
    TransactionTemplate tx = mock(TransactionTemplate.class);
    CustomerDocumentLifecycle lifecycle;

    @BeforeEach @SuppressWarnings("unchecked")
    void setup() {
        when(tx.execute(any())).thenAnswer(i -> ((TransactionCallback<Object>) i.getArgument(0)).doInTransaction(null));
        doAnswer(i -> { ((Consumer<Object>) i.getArgument(0)).accept(null); return null; }).when(tx).executeWithoutResult(any());
        lifecycle = new CustomerDocumentLifecycle(submissions, requirements, uploads, notices, files, tx);
    }

    private CustomerDocumentUpload upload(long id, String status, Duration age) {
        var u = new CustomerDocumentUpload(); u.setUploadId(id); u.setUserId(25L); u.setStatus(status);
        u.setObjectKey("customers/25/documents/0000000" + id + "-aaaa.pdf"); u.setCreatedAt(Instant.now().minus(age));
        when(uploads.lockById(id)).thenReturn(Optional.of(u));
        return u;
    }

    @Test void removesOnlyUnreferencedUploadsPastRetentionAndKeepsAuditRow() {
        var old = upload(1, "UPLOADED", Duration.ofDays(10));
        when(uploads.findAbandonedIds(any(), any())).thenReturn(List.of(1L));
        assertThat(lifecycle.cleanupAbandonedUploads(100)).isEqualTo(1);
        verify(files).deleteCustomerUpload(old.getObjectKey());
        assertThat(old.getStatus()).isEqualTo("DELETED");
        assertThat(old.getDeletedAt()).isNotNull();
    }

    @Test void neverDeletesAFileStillNamedByAnAnswer() {
        var used = upload(2, "UPLOADED", Duration.ofDays(10));
        when(uploads.findAbandonedIds(any(), any())).thenReturn(List.of(2L));
        when(submissions.existsByValueJsonContaining("\"" + used.getObjectKey() + "\"")).thenReturn(true);
        assertThat(lifecycle.cleanupAbandonedUploads(100)).isZero();
        verify(files, never()).deleteCustomerUpload(any());
        assertThat(used.getStatus()).isEqualTo("SUBMITTED");
    }

    @Test void recheckUnderLockSkipsRowsSubmittedOrTooRecentMeanwhile() {
        upload(3, "SUBMITTED", Duration.ofDays(10));
        upload(4, "UPLOADED", Duration.ofHours(1));
        when(uploads.findAbandonedIds(any(), any())).thenReturn(List.of(3L, 4L));
        assertThat(lifecycle.cleanupAbandonedUploads(100)).isZero();
        verify(files, never()).deleteCustomerUpload(any());
    }

    @Test void storageFailureLeavesTheRowForALaterRun() {
        var u = upload(5, "UPLOADED", Duration.ofDays(10));
        when(uploads.findAbandonedIds(any(), any())).thenReturn(List.of(5L));
        doThrow(new RuntimeException("s3 down")).when(files).deleteCustomerUpload(any());
        assertThat(lifecycle.cleanupAbandonedUploads(100)).isZero();
        assertThat(u.getStatus()).isEqualTo("UPLOADED");
    }

    @Test void expiryNoticesSkipStaleDefinitions() {
        var r = new CustomerRequirement(); r.setRequirementId(1L); r.setStatus("ACTIVE"); r.setDefinitionVersion(2);
        when(requirements.findById(1L)).thenReturn(Optional.of(r));
        var current = new CustomerRequirementSubmission(); current.setRequirementId(1L); current.setDefinitionVersion(2);
        var stale = new CustomerRequirementSubmission(); stale.setRequirementId(1L); stale.setDefinitionVersion(1);
        when(submissions.findAllByExpiresOnBetweenAndStatusIn(any(), any(), anyCollection()))
                .thenReturn(List.of(current, stale), List.of(current));
        assertThat(lifecycle.sendExpiryNotices()).isEqualTo(2);
        verify(notices).expiringSoon(current, r);
        verify(notices).expired(current, r);
        verify(notices, never()).expiringSoon(eq(stale), any());
    }
}
