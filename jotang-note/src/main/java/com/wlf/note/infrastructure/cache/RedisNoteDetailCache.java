package com.wlf.note.infrastructure.cache;

import com.wlf.note.domain.note.NoteDetailCache;
import com.wlf.note.domain.note.query.NoteDetailView;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Repository;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** 详情缓存的 Redis 实现。 */
@Slf4j
@Repository
public class RedisNoteDetailCache implements NoteDetailCache {

    private static final String PREFIX = "note:meta:";
    private static final String LOCK_PREFIX = "note:meta:lock:";

    /** 租约过期后锁可能已归别人，只能删自己的。 */
    private static final DefaultRedisScript<Long> RELEASE_LOCK = new DefaultRedisScript<>("""
            if redis.call('GET', KEYS[1]) == ARGV[1] then
                return redis.call('DEL', KEYS[1])
            end
            return 0
            """, Long.class);

    private final RedisTemplate<String, Object> redisTemplate;
    /** 锁值用纯字符串，Lua 里 GET 比较才不会被 JSON 序列化污染。 */
    private final StringRedisTemplate stringRedisTemplate;

    public RedisNoteDetailCache(RedisTemplate<String, Object> redisTemplate,
                                StringRedisTemplate stringRedisTemplate) {
        this.redisTemplate = redisTemplate;
        this.stringRedisTemplate = stringRedisTemplate;
    }

    @Override
    public NoteDetailView get(Long noteId) {
        Object value = redisTemplate.opsForValue().get(PREFIX + noteId);
        return value instanceof NoteDetailView view ? view : null;
    }

    @Override
    public void put(Long noteId, NoteDetailView view, Duration ttl) {
        redisTemplate.opsForValue().set(PREFIX + noteId, view, ttl);
    }

    @Override
    public void evict(Long noteId) {
        redisTemplate.delete(PREFIX + noteId);
    }

    @Override
    public Optional<Lease> tryLock(Long noteId, Duration lease) {
        String key = LOCK_PREFIX + noteId;
        String token = UUID.randomUUID().toString();
        Boolean acquired = stringRedisTemplate.opsForValue().setIfAbsent(key, token, lease);
        return Boolean.TRUE.equals(acquired)
                ? Optional.of(new RedisLease(stringRedisTemplate, key, token))
                : Optional.empty();
    }

    private record RedisLease(StringRedisTemplate template, String key, String token) implements Lease {

        @Override
        public void close() {
            try {
                template.execute(RELEASE_LOCK, List.of(key), token);
            } catch (RuntimeException e) {
                log.warn("释放详情回源锁失败，等租约到期 key={}", key, e);
            }
        }
    }
}
