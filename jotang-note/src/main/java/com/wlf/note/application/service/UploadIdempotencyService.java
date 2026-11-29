package com.wlf.note.application.service;

import com.wlf.note.domain.note.UploadClaim;
import com.wlf.note.domain.note.UploadIdempotencyRepository;
import com.wlf.note.domain.note.model.UploadRequestKey;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;

/** 上传幂等的认领、完成与释放。 */
@Slf4j
@Service
public class UploadIdempotencyService {

    private final UploadIdempotencyRepository repository;
    private final Duration lease;

    public UploadIdempotencyService(UploadIdempotencyRepository repository,
                                    @Value("${jotang.upload.idempotency.lease}") Duration lease) {
        this.repository = repository;
        this.lease = lease;
    }

    public UploadClaim claim(Long uploaderId, UploadRequestKey key) {
        return repository.claim(uploaderId, key, LocalDateTime.now().minus(lease));
    }

    /**
     * 必须在落库事务内调用。
     *
     * @return false 表示租约已被别人接管，调用方应回滚并拒绝本次请求
     */
    public boolean complete(Long uploaderId, UploadRequestKey key, String token, Long noteId) {
        return repository.complete(uploaderId, key, token, noteId);
    }

    /** 失败路径用：释放本身出错只记日志，不掩盖原始异常。 */
    public void releaseQuietly(Long uploaderId, UploadRequestKey key, String token) {
        try {
            repository.release(uploaderId, key, token);
        } catch (RuntimeException e) {
            log.warn("释放上传幂等认领失败，租约过期后可重试 uploaderId={} key={}",
                    uploaderId, key.value(), e);
        }
    }

    public int cleanup(LocalDateTime before, int limit) {
        return repository.deleteUpdatedBefore(before, limit);
    }
}
