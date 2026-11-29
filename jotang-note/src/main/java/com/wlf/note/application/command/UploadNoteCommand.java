package com.wlf.note.application.command;

import com.wlf.note.domain.note.model.UploadRequestKey;

import java.util.List;

/** 上传笔记。 */
public record UploadNoteCommand(Long uploaderId,
                                UploadRequestKey requestKey,
                                UploadedFile file,
                                String title,
                                String summary,
                                String teacher,
                                Long courseId,
                                List<String> tags) {
}
