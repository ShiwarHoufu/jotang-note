package com.wlf.note.interfaces.scheduler;

import com.wlf.note.application.service.UploadIdempotencyService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;

/** 清理过期的上传幂等记录，只负责调度。 */
@Slf4j
@Component
@ConditionalOnProperty(name = "jotang.upload.idempotency.cleanup.enabled",
        havingValue = "true", matchIfMissing = true)
public class UploadIdempotencyCleaner {

    private final UploadIdempotencyService uploadIdempotencyService;
    private final Duration retention;
    private final int batchSize;

    public UploadIdempotencyCleaner(UploadIdempotencyService uploadIdempotencyService,
                                    @Value("${jotang.upload.idempotency.retention}") Duration retention,
                                    @Value("${jotang.upload.idempotency.cleanup.batch-size}") int batchSize) {
        this.uploadIdempotencyService = uploadIdempotencyService;
        this.retention = retention;
        this.batchSize = batchSize;
    }

    @Scheduled(initialDelayString = "${jotang.upload.idempotency.cleanup.initial-delay}",
            fixedDelayString = "${jotang.upload.idempotency.cleanup.fixed-delay}")
    public void clean() {
        try {
            int deleted = uploadIdempotencyService.cleanup(
                    LocalDateTime.now().minus(retention), batchSize);
            if (deleted > 0) {
                log.info("清理了 {} 条过期的上传幂等记录", deleted);
            }
        } catch (RuntimeException e) {
            log.error("清理上传幂等记录失败，本轮放弃，下一轮重来", e);
        }
    }
}
