package com.wlf.note.domain.note;

/**
 * 一次上传请求的幂等认领结果。
 *
 * @param outcome 抢到 / 已成功 / 处理中
 * @param token   抢到时持有者的令牌；完成与释放都要带上它
 * @param noteId  已成功时的笔记 id
 */
public record UploadClaim(Outcome outcome, String token, Long noteId) {

    public enum Outcome {
        ACQUIRED, SUCCEEDED, IN_PROGRESS
    }

    public static UploadClaim acquired(String token) {
        return new UploadClaim(Outcome.ACQUIRED, token, null);
    }

    public static UploadClaim succeeded(Long noteId) {
        return new UploadClaim(Outcome.SUCCEEDED, null, noteId);
    }

    public static UploadClaim inProgress() {
        return new UploadClaim(Outcome.IN_PROGRESS, null, null);
    }

    public boolean isSucceeded() {
        return outcome == Outcome.SUCCEEDED;
    }

    public boolean isInProgress() {
        return outcome == Outcome.IN_PROGRESS;
    }
}
