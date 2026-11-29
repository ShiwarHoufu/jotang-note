package com.wlf.note.infrastructure.persistence.repository;

import com.wlf.note.domain.note.UploadClaim;
import com.wlf.note.domain.note.UploadIdempotencyRepository;
import com.wlf.note.domain.note.model.UploadRequestKey;
import com.wlf.note.infrastructure.persistence.UploadIdempotencyMapper;
import com.wlf.note.infrastructure.persistence.po.UploadIdempotencyPO;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.UUID;

/** 上传幂等记录的 MyBatis 实现。 */
@Repository
public class UploadIdempotencyRepositoryImpl implements UploadIdempotencyRepository {

    private static final String SUCCEEDED = "SUCCEEDED";

    private final UploadIdempotencyMapper mapper;

    public UploadIdempotencyRepositoryImpl(UploadIdempotencyMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public UploadClaim claim(Long uploaderId, UploadRequestKey key, LocalDateTime staleBefore) {
        String token = UUID.randomUUID().toString();
        try {
            mapper.insertProcessing(uploaderId, key.value(), token);
            return UploadClaim.acquired(token);
        } catch (DuplicateKeyException ignored) {
        }

        UploadIdempotencyPO existing = mapper.selectOne(uploaderId, key.value());
        if (existing == null) {
            // 读之前记录刚被释放或清理：再抢一次
            try {
                mapper.insertProcessing(uploaderId, key.value(), token);
                return UploadClaim.acquired(token);
            } catch (DuplicateKeyException e) {
                return UploadClaim.inProgress();
            }
        }
        if (SUCCEEDED.equals(existing.getStatus())) {
            return UploadClaim.succeeded(existing.getNoteId());
        }
        if (mapper.takeOver(uploaderId, key.value(), token, staleBefore) == 1) {
            return UploadClaim.acquired(token);
        }

        UploadIdempotencyPO latest = mapper.selectOne(uploaderId, key.value());
        if (latest != null && SUCCEEDED.equals(latest.getStatus())) {
            return UploadClaim.succeeded(latest.getNoteId());
        }
        return UploadClaim.inProgress();
    }

    @Override
    public boolean complete(Long uploaderId, UploadRequestKey key, String token, Long noteId) {
        return mapper.complete(uploaderId, key.value(), token, noteId) == 1;
    }

    @Override
    public void release(Long uploaderId, UploadRequestKey key, String token) {
        mapper.release(uploaderId, key.value(), token);
    }

    @Override
    public int deleteUpdatedBefore(LocalDateTime before, int limit) {
        return mapper.deleteUpdatedBefore(before, limit);
    }
}
