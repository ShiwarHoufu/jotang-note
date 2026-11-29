package com.wlf.note.infrastructure.persistence.repository;

import com.wlf.note.domain.note.UploadClaim;
import com.wlf.note.domain.note.model.UploadRequestKey;
import com.wlf.note.infrastructure.persistence.UploadIdempotencyMapper;
import com.wlf.note.infrastructure.persistence.po.UploadIdempotencyPO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UploadIdempotencyRepositoryImplTest {

    private static final Long UPLOADER_ID = 1L;
    private static final String KEY_VALUE = "123e4567-e89b-12d3-a456-426614174000";
    private static final UploadRequestKey KEY = new UploadRequestKey(KEY_VALUE);
    private static final LocalDateTime STALE_BEFORE = LocalDateTime.of(2026, 11, 29, 10, 0);

    @Mock
    private UploadIdempotencyMapper mapper;

    private UploadIdempotencyRepositoryImpl repository;

    private UploadIdempotencyRepositoryImpl repository() {
        if (repository == null) {
            repository = new UploadIdempotencyRepositoryImpl(mapper);
        }
        return repository;
    }

    @Test
    void firstClaimAcquiresWithToken() {
        when(mapper.insertProcessing(eq(UPLOADER_ID), eq(KEY_VALUE), anyString())).thenReturn(1);

        UploadClaim claim = repository().claim(UPLOADER_ID, KEY, STALE_BEFORE);

        assertThat(claim.outcome()).isEqualTo(UploadClaim.Outcome.ACQUIRED);
        assertThat(claim.token()).isNotBlank();
    }

    @Test
    void duplicateKeyWithSucceededRecordReplays() {
        when(mapper.insertProcessing(eq(UPLOADER_ID), eq(KEY_VALUE), anyString()))
                .thenThrow(new DuplicateKeyException("dup"));
        when(mapper.selectOne(UPLOADER_ID, KEY_VALUE)).thenReturn(po("SUCCEEDED", 42L));

        UploadClaim claim = repository().claim(UPLOADER_ID, KEY, STALE_BEFORE);

        assertThat(claim.isSucceeded()).isTrue();
        assertThat(claim.noteId()).isEqualTo(42L);
        verify(mapper, never()).takeOver(any(), any(), any(), any());
    }

    @Test
    void staleProcessingRecordIsTakenOver() {
        when(mapper.insertProcessing(eq(UPLOADER_ID), eq(KEY_VALUE), anyString()))
                .thenThrow(new DuplicateKeyException("dup"));
        when(mapper.selectOne(UPLOADER_ID, KEY_VALUE)).thenReturn(po("PROCESSING", null));
        when(mapper.takeOver(eq(UPLOADER_ID), eq(KEY_VALUE), anyString(), eq(STALE_BEFORE)))
                .thenReturn(1);

        UploadClaim claim = repository().claim(UPLOADER_ID, KEY, STALE_BEFORE);

        assertThat(claim.outcome()).isEqualTo(UploadClaim.Outcome.ACQUIRED);
    }

    @Test
    void failedTakeOverReReadsAndReplaysWinner() {
        when(mapper.insertProcessing(eq(UPLOADER_ID), eq(KEY_VALUE), anyString()))
                .thenThrow(new DuplicateKeyException("dup"));
        when(mapper.selectOne(UPLOADER_ID, KEY_VALUE))
                .thenReturn(po("PROCESSING", null), po("SUCCEEDED", 43L));
        when(mapper.takeOver(any(), any(), any(), any())).thenReturn(0);

        UploadClaim claim = repository().claim(UPLOADER_ID, KEY, STALE_BEFORE);

        assertThat(claim.isSucceeded()).isTrue();
        assertThat(claim.noteId()).isEqualTo(43L);
    }

    @Test
    void failedTakeOverWithoutWinnerIsInProgress() {
        when(mapper.insertProcessing(eq(UPLOADER_ID), eq(KEY_VALUE), anyString()))
                .thenThrow(new DuplicateKeyException("dup"));
        when(mapper.selectOne(UPLOADER_ID, KEY_VALUE))
                .thenReturn(po("PROCESSING", null), po("PROCESSING", null));
        when(mapper.takeOver(any(), any(), any(), any())).thenReturn(0);

        UploadClaim claim = repository().claim(UPLOADER_ID, KEY, STALE_BEFORE);

        assertThat(claim.isInProgress()).isTrue();
    }

    @Test
    void recordReleasedBeforeReadRetriesInsert() {
        when(mapper.insertProcessing(eq(UPLOADER_ID), eq(KEY_VALUE), anyString()))
                .thenThrow(new DuplicateKeyException("dup"))
                .thenReturn(1);
        when(mapper.selectOne(UPLOADER_ID, KEY_VALUE)).thenReturn(null);

        UploadClaim claim = repository().claim(UPLOADER_ID, KEY, STALE_BEFORE);

        assertThat(claim.outcome()).isEqualTo(UploadClaim.Outcome.ACQUIRED);
    }

    @Test
    void recordReleasedAndAnotherClaimsFirstIsInProgress() {
        when(mapper.insertProcessing(eq(UPLOADER_ID), eq(KEY_VALUE), anyString()))
                .thenThrow(new DuplicateKeyException("dup"), new DuplicateKeyException("dup2"));
        when(mapper.selectOne(UPLOADER_ID, KEY_VALUE)).thenReturn(null);

        UploadClaim claim = repository().claim(UPLOADER_ID, KEY, STALE_BEFORE);

        assertThat(claim.isInProgress()).isTrue();
    }

    @Test
    void completeAndReleaseReportAffectedRows() {
        when(mapper.complete(UPLOADER_ID, KEY_VALUE, "token", 9L)).thenReturn(1);
        when(mapper.release(UPLOADER_ID, KEY_VALUE, "token")).thenReturn(0);
        when(mapper.deleteUpdatedBefore(STALE_BEFORE, 100)).thenReturn(5);

        assertThat(repository().complete(UPLOADER_ID, KEY, "token", 9L)).isTrue();
        repository().release(UPLOADER_ID, KEY, "token");
        assertThat(repository().deleteUpdatedBefore(STALE_BEFORE, 100)).isEqualTo(5);
    }

    private static UploadIdempotencyPO po(String status, Long noteId) {
        UploadIdempotencyPO po = new UploadIdempotencyPO();
        po.setStatus(status);
        po.setNoteId(noteId);
        return po;
    }
}
