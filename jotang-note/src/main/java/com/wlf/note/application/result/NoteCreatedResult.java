package com.wlf.note.application.result;

/**
 * 上传成功。
 *
 * @param replayed 本次是否只是重放之前同键请求的结果
 */
public record NoteCreatedResult(Long id, boolean replayed) {
}
