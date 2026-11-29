package com.wlf.note.application.service;

import com.wlf.common.BusinessException;
import com.wlf.common.ErrorCode;
import com.wlf.note.application.policy.NoteDetailLoader;
import com.wlf.note.application.query.NoteListQuery;
import com.wlf.note.application.result.NoteDetailResult;
import com.wlf.note.domain.note.NoteQueryRepository;
import com.wlf.note.domain.note.NoteSort;
import com.wlf.note.domain.note.query.NoteDetailSnapshot;
import com.wlf.note.domain.note.query.NoteDetailView;
import com.wlf.note.domain.note.query.NoteListCriteria;
import com.wlf.note.domain.shared.PageSlice;
import com.wlf.note.domain.uploader.UploaderProfileReader;
import com.wlf.storage.StorageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NoteQueryServiceTest {

    private static final Long NOTE_ID = 10L;
    private static final Long UPLOADER_ID = 7L;

    @Mock
    private NoteQueryRepository noteQueryRepository;
    @Mock
    private NoteDetailLoader noteDetailLoader;
    @Mock
    private ViewCountService viewCountService;
    @Mock
    private FavoriteService favoriteService;
    @Mock
    private UploaderProfileReader uploaderProfileReader;
    @Mock
    private StorageService storageService;

    private NoteQueryService service;

    @BeforeEach
    void setUp() {
        service = new NoteQueryService(noteQueryRepository, noteDetailLoader, viewCountService,
                favoriteService, uploaderProfileReader, storageService);
        lenient().when(uploaderProfileReader.batchGet(any())).thenReturn(Map.of());
    }

    @Test
    void detailUsesLoadedView() {
        when(noteDetailLoader.load(NOTE_ID)).thenReturn(view("cached"));

        NoteDetailResult result = service.detail(NOTE_ID, null, false);

        assertThat(result.title()).isEqualTo("cached");
        verifyNoInteractions(noteQueryRepository);
    }

    @Test
    void missingDetailThrowsNotFound() {
        when(noteDetailLoader.load(NOTE_ID)).thenReturn(null);

        assertThatThrownBy(() -> service.detail(NOTE_ID, null, false))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND));
        verifyNoInteractions(noteQueryRepository);
    }

    @Test
    void listPassesRawKeywordToRepository() {
        when(noteQueryRepository.findPage(any())).thenReturn(new PageSlice<>(List.of(), 0));

        service.list(null, new NoteListQuery(1, 10, null, null, " 50%_/x ", NoteSort.LATEST));

        ArgumentCaptor<NoteListCriteria> captor = ArgumentCaptor.forClass(NoteListCriteria.class);
        verify(noteQueryRepository).findPage(captor.capture());
        assertThat(captor.getValue().keyword()).isEqualTo(" 50%_/x ");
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
