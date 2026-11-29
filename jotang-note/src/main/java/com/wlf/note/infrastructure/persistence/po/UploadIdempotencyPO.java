package com.wlf.note.infrastructure.persistence.po;

import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/** note_upload_idempotency 表映射。复合主键，不继承 BaseMapper。 */
@Getter
@Setter
public class UploadIdempotencyPO {

    private Long uploaderId;
    private String requestKey;
    private String status;
    private String claimToken;
    private Long noteId;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
