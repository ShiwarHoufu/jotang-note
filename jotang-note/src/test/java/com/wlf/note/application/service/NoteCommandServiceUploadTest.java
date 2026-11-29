package com.wlf.note.application.service;

import com.wlf.common.BusinessException;
import com.wlf.common.ErrorCode;
import com.wlf.note.application.command.UploadNoteCommand;
import com.wlf.note.application.command.UploadedFile;
import com.wlf.note.application.result.NoteCreatedResult;
import com.wlf.note.domain.note.Note;
import com.wlf.note.domain.note.NoteDetailCache;
import com.wlf.note.domain.note.NoteFilePolicy;
import com.wlf.note.domain.note.NoteRepository;
import com.wlf.note.domain.note.UploadClaim;
import com.wlf.note.domain.note.model.UploadRequestKey;
import com.wlf.storage.Bucket;
import com.wlf.storage.OrphanObjectPublisher;
import com.wlf.storage.StorageService;
import com.wlf.storage.StoredObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NoteCommandServiceUploadTest {

    private static final Long UPLOADER_ID = 7L;
    private static final Long COURSE_ID = 3L;
    private static final Long NOTE_ID = 42L;
    private static final UploadRequestKey KEY =
            new UploadRequestKey("123e4567-e89b-12d3-a456-426614174000");
    private static final String TOKEN = "token-1";
    private static final String STORAGE_KEY =
            "notes/2026/11/123e4567-e89b-12d3-a456-426614174000.md";
    private static final String TAG = "tag";

    @Mock
    private NoteRepository noteRepository;
    @Mock
    private NoteDetailCache noteDetailCache;
    @Mock
    private CourseService courseService;
    @Mock
    private TagService tagService;
    @Mock
    private StorageService storageService;
    @Mock
    private OrphanObjectPublisher orphanObjectPublisher;
    @Mock
    private UploadIdempotencyService uploadIdempotencyService;

    private NoteCommandService service;

    @BeforeEach
    void setUp() {
        PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
        lenient().when(transactionManager.getTransaction(any()))
                .thenReturn(new SimpleTransactionStatus());
        service = new NoteCommandService(noteRepository, noteDetailCache, courseService, tagService,
                new NoteFilePolicy(), storageService, orphanObjectPublisher,
                uploadIdempotencyService, transactionManager);
    }

    @Test
    void succeededClaimReplaysWithoutSideEffects() {
        when(uploadIdempotencyService.claim(UPLOADER_ID, KEY))
                .thenReturn(UploadClaim.succeeded(99L));

        NoteCreatedResult result = service.upload(command());

        assertThat(result.id()).isEqualTo(99L);
        assertThat(result.replayed()).isTrue();
        verifyNoInteractions(courseService, tagService, storageService, noteRepository);
    }

    @Test
    void inProgressClaimIsRejected() {
        when(uploadIdempotencyService.claim(UPLOADER_ID, KEY))
                .thenReturn(UploadClaim.inProgress());

        assertThatThrownBy(() -> service.upload(command()))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.UPLOAD_IN_PROGRESS));
        verifyNoInteractions(courseService, storageService, noteRepository);
    }

    @Test
    void successfulUploadCompletesClaimAndEvictsCache() {
        when(uploadIdempotencyService.claim(UPLOADER_ID, KEY))
                .thenReturn(UploadClaim.acquired(TOKEN));
        stubStoredObject();
        when(uploadIdempotencyService.complete(UPLOADER_ID, KEY, TOKEN, NOTE_ID)).thenReturn(true);

        NoteCreatedResult result = service.upload(command());

        assertThat(result.id()).isEqualTo(NOTE_ID);
        assertThat(result.replayed()).isFalse();
        verify(uploadIdempotencyService).complete(UPLOADER_ID, KEY, TOKEN, NOTE_ID);
        verify(noteDetailCache).evict(NOTE_ID);
        verify(orphanObjectPublisher, never()).publish(any(), anyString());
    }

    @Test
    void missingCourseReleasesClaim() {
        when(uploadIdempotencyService.claim(UPLOADER_ID, KEY))
                .thenReturn(UploadClaim.acquired(TOKEN));
        when(courseService.exists(COURSE_ID)).thenReturn(false);

        assertThatThrownBy(() -> service.upload(command()))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
        verify(uploadIdempotencyService).releaseQuietly(UPLOADER_ID, KEY, TOKEN);
        verifyNoInteractions(storageService, noteRepository);
    }

    @Test
    void insertFailurePurgesObjectAndReleasesClaim() {
        when(uploadIdempotencyService.claim(UPLOADER_ID, KEY))
                .thenReturn(UploadClaim.acquired(TOKEN));
        when(courseService.exists(COURSE_ID)).thenReturn(true);
        when(tagService.resolveIds(List.of(TAG))).thenReturn(List.of(11L));
        when(storageService.upload(eq(Bucket.NOTE), anyString(), any(InputStream.class),
                anyLong(), eq("text/markdown"), isNull()))
                .thenReturn(new StoredObject(STORAGE_KEY, "text/markdown", 4L));
        doThrow(new RuntimeException("db down")).when(noteRepository).insert(any(Note.class));

        assertThatThrownBy(() -> service.upload(command()))
                .hasMessage("db down");
        verify(orphanObjectPublisher).publish(Bucket.NOTE, STORAGE_KEY);
        verify(storageService).delete(Bucket.NOTE, STORAGE_KEY);
        verify(uploadIdempotencyService).releaseQuietly(UPLOADER_ID, KEY, TOKEN);
    }

    @Test
    void lostLeaseDuringCompleteRollsBackAndReleases() {
        when(uploadIdempotencyService.claim(UPLOADER_ID, KEY))
                .thenReturn(UploadClaim.acquired(TOKEN));
        stubStoredObject();
        when(uploadIdempotencyService.complete(UPLOADER_ID, KEY, TOKEN, NOTE_ID)).thenReturn(false);

        assertThatThrownBy(() -> service.upload(command()))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.UPLOAD_IN_PROGRESS));
        verify(storageService).delete(Bucket.NOTE, STORAGE_KEY);
        verify(uploadIdempotencyService).releaseQuietly(UPLOADER_ID, KEY, TOKEN);
    }

    private void stubStoredObject() {
        when(courseService.exists(COURSE_ID)).thenReturn(true);
        when(tagService.resolveIds(List.of(TAG))).thenReturn(List.of(11L));
        when(storageService.upload(eq(Bucket.NOTE), anyString(), any(InputStream.class),
                anyLong(), eq("text/markdown"), isNull()))
                .thenReturn(new StoredObject(STORAGE_KEY, "text/markdown", 4L));
        doAnswer(invocation -> {
            ((Note) invocation.getArgument(0)).assignId(NOTE_ID);
            return null;
        }).when(noteRepository).insert(any(Note.class));
    }

    private static UploadNoteCommand command() {
        return new UploadNoteCommand(UPLOADER_ID, KEY, new FakeFile("笔记.md", "# hi"),
                "标题", null, null, COURSE_ID, List.of(TAG));
    }

    private record FakeFile(String originalFilename, byte[] content) implements UploadedFile {

        FakeFile(String originalFilename, String text) {
            this(originalFilename, text.getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public long size() {
            return content.length;
        }

        @Override
        public InputStream open() {
            return new ByteArrayInputStream(content);
        }
    }
}
