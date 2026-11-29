package com.wlf.note.application.policy;

import com.wlf.note.domain.note.NoteDetailCache;
import com.wlf.note.domain.note.NoteQueryRepository;
import com.wlf.note.domain.note.query.NoteDetailSnapshot;
import com.wlf.note.domain.note.query.NoteDetailView;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NoteDetailLoaderTest {

    private static final Long NOTE_ID = 10L;
    private static final Long UPLOADER_ID = 7L;

    @Mock
    private NoteQueryRepository noteQueryRepository;
    @Mock
    private NoteDetailCache noteDetailCache;

    private NoteDetailLoader loader;

    @BeforeEach
    void setUp() {
        loader = new NoteDetailLoader(noteQueryRepository, noteDetailCache);
    }

    @Test
    void cacheHitSkipsDatabaseAndLock() {
        when(noteDetailCache.get(NOTE_ID)).thenReturn(view("cached"));

        NoteDetailView result = loader.load(NOTE_ID);

        assertThat(result.detail().title()).isEqualTo("cached");
        verifyNoInteractions(noteQueryRepository);
        verify(noteDetailCache, never()).tryLock(anyLong(), any());
    }

    @Test
    void negativeCacheHitReturnsNull() {
        when(noteDetailCache.get(NOTE_ID)).thenReturn(new NoteDetailView(null, List.of()));

        assertThat(loader.load(NOTE_ID)).isNull();
        verifyNoInteractions(noteQueryRepository);
    }

    @Test
    void missUnderLockLoadsFromDbAndFillsCache() {
        NoteDetailCache.Lease lease = mock(NoteDetailCache.Lease.class);
        when(noteDetailCache.tryLock(eq(NOTE_ID), any(Duration.class))).thenReturn(Optional.of(lease));
        when(noteQueryRepository.findDetail(NOTE_ID)).thenReturn(Optional.of(row("fresh")));
        when(noteQueryRepository.findTags(NOTE_ID)).thenReturn(List.of());

        NoteDetailView result = loader.load(NOTE_ID);

        assertThat(result.detail().title()).isEqualTo("fresh");
        verify(noteQueryRepository, times(1)).findDetail(NOTE_ID);
        verify(noteDetailCache).put(eq(NOTE_ID), any(NoteDetailView.class), any(Duration.class));
        verify(lease).close();
    }

    @Test
    void doubleCheckHitUnderLockSkipsDatabase() {
        NoteDetailCache.Lease lease = mock(NoteDetailCache.Lease.class);
        when(noteDetailCache.get(NOTE_ID)).thenReturn(null, view("refilled"));
        when(noteDetailCache.tryLock(eq(NOTE_ID), any(Duration.class))).thenReturn(Optional.of(lease));

        NoteDetailView result = loader.load(NOTE_ID);

        assertThat(result.detail().title()).isEqualTo("refilled");
        verifyNoInteractions(noteQueryRepository);
        verify(lease).close();
    }

    @Test
    void lockLoserWaitsForRefillInsteadOfHittingDb() {
        when(noteDetailCache.get(NOTE_ID)).thenReturn(null, view("refilled"));
        when(noteDetailCache.tryLock(eq(NOTE_ID), any(Duration.class))).thenReturn(Optional.empty());

        NoteDetailView result = loader.load(NOTE_ID);

        assertThat(result.detail().title()).isEqualTo("refilled");
        verifyNoInteractions(noteQueryRepository);
    }

    @Test
    void lockLoserFallsBackToDbWhenRefillNeverArrives() {
        when(noteDetailCache.tryLock(eq(NOTE_ID), any(Duration.class))).thenReturn(Optional.empty());
        when(noteQueryRepository.findDetail(NOTE_ID)).thenReturn(Optional.of(row("db")));
        when(noteQueryRepository.findTags(NOTE_ID)).thenReturn(List.of());

        NoteDetailView result = loader.load(NOTE_ID);

        assertThat(result.detail().title()).isEqualTo("db");
        verify(noteQueryRepository).findDetail(NOTE_ID);
        verify(noteDetailCache, never()).put(anyLong(), any(), any());
    }

    @Test
    void cacheFailureDegradesToDbWithoutLock() {
        when(noteDetailCache.get(NOTE_ID)).thenThrow(new RuntimeException("redis down"));
        when(noteQueryRepository.findDetail(NOTE_ID)).thenReturn(Optional.of(row("db")));
        when(noteQueryRepository.findTags(NOTE_ID)).thenReturn(List.of());

        NoteDetailView result = loader.load(NOTE_ID);

        assertThat(result.detail().title()).isEqualTo("db");
        verify(noteDetailCache, never()).tryLock(anyLong(), any());
        verify(noteDetailCache, never()).put(anyLong(), any(), any());
    }

    @Test
    void lockFailureDegradesToDb() {
        when(noteDetailCache.tryLock(eq(NOTE_ID), any(Duration.class)))
                .thenThrow(new RuntimeException("redis down"));
        when(noteQueryRepository.findDetail(NOTE_ID)).thenReturn(Optional.of(row("db")));
        when(noteQueryRepository.findTags(NOTE_ID)).thenReturn(List.of());

        NoteDetailView result = loader.load(NOTE_ID);

        assertThat(result.detail().title()).isEqualTo("db");
        verify(noteQueryRepository).findDetail(NOTE_ID);
        verify(noteDetailCache, never()).put(anyLong(), any(), any());
    }

    private static NoteDetailView view(String title) {
        return new NoteDetailView(row(title), List.of());
    }

    private static NoteDetailSnapshot row(String title) {
        LocalDateTime now = LocalDateTime.now();
        return new NoteDetailSnapshot(NOTE_ID, title, "summary", "teacher", "ONLINE",
                3L, 0L, 0L, now, now,
                "a.pdf", 10L, "application/pdf", 1L, "数学", UPLOADER_ID);
    }
}
