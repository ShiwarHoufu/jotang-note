package com.wlf.note.domain.note.model;

import java.util.Locale;
import java.util.regex.Pattern;

/** 上传幂等键：客户端生成，一次逻辑上传一个，重试时复用。 */
public record UploadRequestKey(String value) {

    /** 只收标准 UUID。{@link java.util.UUID#fromString} 会补零接受 {@code 1-1-1-1-1}，不能用它校验 */
    private static final Pattern UUID_PATTERN = Pattern.compile(
            "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");

    public static final String FIELD = "Idempotency-Key";

    public UploadRequestKey {
        value = value == null ? null : value.trim().toLowerCase(Locale.ROOT);
        if (value == null || value.isEmpty()) {
            throw NoteViolation.invalid(FIELD, "缺少幂等键");
        }
        if (!UUID_PATTERN.matcher(value).matches()) {
            throw NoteViolation.invalid(FIELD, "幂等键必须是 UUID");
        }
    }
}
