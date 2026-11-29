package com.wlf.note.infrastructure.persistence;

import com.wlf.note.infrastructure.persistence.po.UploadIdempotencyPO;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

/** note_upload_idempotency 的数据访问。 */
@Mapper
public interface UploadIdempotencyMapper {

    @Insert("""
            INSERT INTO note_upload_idempotency
                (uploader_id, request_key, status, claim_token, created_at, updated_at)
            VALUES (#{uploaderId}, #{requestKey}, 'PROCESSING', #{token}, NOW(), NOW())
            """)
    int insertProcessing(@Param("uploaderId") Long uploaderId,
                         @Param("requestKey") String requestKey,
                         @Param("token") String token);

    @Select("""
            SELECT uploader_id, request_key, status, claim_token, note_id, created_at, updated_at
            FROM note_upload_idempotency
            WHERE uploader_id = #{uploaderId} AND request_key = #{requestKey}
            """)
    UploadIdempotencyPO selectOne(@Param("uploaderId") Long uploaderId,
                                  @Param("requestKey") String requestKey);

    /** 接管过期的 PROCESSING 记录。先到者把 updated_at 推到当前时间，后来者条件不再命中。 */
    @Update("""
            UPDATE note_upload_idempotency
            SET claim_token = #{token}, updated_at = NOW()
            WHERE uploader_id = #{uploaderId} AND request_key = #{requestKey}
              AND status = 'PROCESSING' AND updated_at < #{staleBefore}
            """)
    int takeOver(@Param("uploaderId") Long uploaderId,
                 @Param("requestKey") String requestKey,
                 @Param("token") String token,
                 @Param("staleBefore") LocalDateTime staleBefore);

    @Update("""
            UPDATE note_upload_idempotency
            SET status = 'SUCCEEDED', note_id = #{noteId}, updated_at = NOW()
            WHERE uploader_id = #{uploaderId} AND request_key = #{requestKey}
              AND claim_token = #{token} AND status = 'PROCESSING'
            """)
    int complete(@Param("uploaderId") Long uploaderId,
                 @Param("requestKey") String requestKey,
                 @Param("token") String token,
                 @Param("noteId") Long noteId);

    @Delete("""
            DELETE FROM note_upload_idempotency
            WHERE uploader_id = #{uploaderId} AND request_key = #{requestKey}
              AND claim_token = #{token} AND status = 'PROCESSING'
            """)
    int release(@Param("uploaderId") Long uploaderId,
                @Param("requestKey") String requestKey,
                @Param("token") String token);

    @Delete("""
            DELETE FROM note_upload_idempotency
            WHERE updated_at < #{before}
            LIMIT #{limit}
            """)
    int deleteUpdatedBefore(@Param("before") LocalDateTime before, @Param("limit") int limit);
}
