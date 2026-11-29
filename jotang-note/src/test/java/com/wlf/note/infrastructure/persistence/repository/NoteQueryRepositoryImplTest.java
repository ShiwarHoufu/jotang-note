package com.wlf.note.infrastructure.persistence.repository;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wlf.note.domain.note.NoteSort;
import com.wlf.note.domain.note.query.AdminNoteSnapshot;
import com.wlf.note.domain.note.query.NoteListCriteria;
import com.wlf.note.domain.note.query.NoteListSnapshot;
import com.wlf.note.infrastructure.persistence.NoteMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NoteQueryRepositoryImplTest {

    @Mock
    private NoteMapper noteMapper;

    private NoteQueryRepositoryImpl repository;

    @BeforeEach
    void setUp() {
        repository = new NoteQueryRepositoryImpl(noteMapper);
    }

    @Test
    void findPageEscapesLikeWildcards() {
        when(noteMapper.selectListPage(any(), anyString(), anyString(), any(), any(), anyString()))
                .thenReturn(new Page<NoteListSnapshot>());

        repository.findPage(new NoteListCriteria(1, 10, null, null, " 50%_/x ", NoteSort.LATEST));

        verify(noteMapper).selectListPage(any(), eq("ONLINE"), eq("LATEST"),
                isNull(), isNull(), eq("50/%/_//x"));
    }

    @Test
    void findOfflinePageEscapesLikeWildcards() {
        when(noteMapper.selectOfflinePage(any(), anyString(), anyString()))
                .thenReturn(new Page<AdminNoteSnapshot>());

        repository.findOfflinePage(1, 10, "a_b");

        verify(noteMapper).selectOfflinePage(any(), eq("OFFLINE"), eq("a/_b"));
    }
}
