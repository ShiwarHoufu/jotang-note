package com.wlf.note.application.service;

import com.wlf.note.domain.note.UploadClaim;
import com.wlf.note.domain.note.UploadIdempotencyRepository;
import com.wlf.note.domain.note.model.UploadRequestKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UploadIdempotencyServiceTest {

    private static final Long UPLOADER_ID = 1L;
    private static final UploadRequestKey KEY =
            new UploadRequestKey("123e4567-e89b-12d3-a456-426614174000");
    private static final Duration LEASE = Duration.ofMinutes(10);

    @Mock
    private UploadIdempotencyRepository repository;

    private UploadIdempotencyService service() {
        return new UploadIdempotencyService(repository, LEASE);
    }

    @Test
    void claimUsesLeaseAsStaleWindow() {
        UploadClaim acquired = UploadClaim.acquired("token");
        when(repository.claim(eq(UPLOADER_ID), eq(KEY), any(LocalDateTime.class))).thenReturn(acquired);

        assertThat(service().claim(UPLOADER_ID, KEY)).isSameAs(acquired);

        ArgumentCaptor<LocalDateTime> staleBefore = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(repository).claim(eq(UPLOADER_ID), eq(KEY), staleBefore.capture());
        assertThat(staleBefore.getValue())
                .isBetween(LocalDateTime.now().minus(LEASE).minusSeconds(1),
                        LocalDateTime.now().minus(LEASE).plusSeconds(1));
    }

    @Test
    void completeDelegates() {
        when(repository.complete(UPLOADER_ID, KEY, "token", 9L)).thenReturn(true);

        assertThat(service().complete(UPLOADER_ID, KEY, "token", 9L)).isTrue();
    }

    @Test
    void releaseQuietlySwallowsRepositoryFailure() {
        doThrow(new RuntimeException("db down")).when(repository).release(UPLOADER_ID, KEY, "token");

        assertThatCode(() -> service().releaseQuietly(UPLOADER_ID, KEY, "token"))
                .doesNotThrowAnyException();
    }

    @Test
    void cleanupDelegates() {
        LocalDateTime before = LocalDateTime.of(2026, 11, 28, 10, 0);
        when(repository.deleteUpdatedBefore(before, 100)).thenReturn(3);

        assertThat(service().cleanup(before, 100)).isEqualTo(3);
    }
}
