package com.wlf.note.domain.note;

import com.wlf.note.domain.note.model.UploadRequestKey;

import java.time.LocalDateTime;

/** 上传幂等记录：一次逻辑上传一行，主键 (uploaderId, requestKey)。 */
public interface UploadIdempotencyRepository {

    /**
     * 抢占。已有成功记录时直接返回结果；处理中且未过期时返回 IN_PROGRESS；
     * 处理中但早于 {@code staleBefore} 的记录视为持有者已失联，可换新 token 接管。
     */
    UploadClaim claim(Long uploaderId, UploadRequestKey key, LocalDateTime staleBefore);

    /**
     * 完成认领。仅在仍持有 token 且状态为 PROCESSING 时生效。
     *
     * @return false 表示租约已被别人拿走，调用方应回滚
     */
    boolean complete(Long uploaderId, UploadRequestKey key, String token, Long noteId);

    /** 释放认领。只删自己 token 且仍为 PROCESSING 的行，异常交给调用方决定是否吞。 */
    void release(Long uploaderId, UploadRequestKey key, String token);

    /** 删除更新时间早于 {@code before} 的记录，单轮最多 {@code limit} 条。 */
    int deleteUpdatedBefore(LocalDateTime before, int limit);
}
