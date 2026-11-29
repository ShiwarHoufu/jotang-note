package com.wlf.note.application.policy;

import com.wlf.note.domain.note.NoteDetailCache;
import com.wlf.note.domain.note.NoteQueryRepository;
import com.wlf.note.domain.note.query.NoteDetailSnapshot;
import com.wlf.note.domain.note.query.NoteDetailView;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

/** 详情回源：Cache-Aside + 互斥锁；返回 null 表示笔记不存在。 */
@Slf4j
@Component
public class NoteDetailLoader {

    private static final Duration DETAIL_TTL = Duration.ofMinutes(10);
    private static final Duration ABSENT_TTL = Duration.ofMinutes(1);
    private static final Duration LOCK_LEASE = Duration.ofSeconds(3);
    private static final Duration WAIT_STEP = Duration.ofMillis(20);
    private static final int WAIT_ROUNDS = 10;
    private static final NoteDetailView ABSENT = new NoteDetailView(null, List.of());

    private final NoteQueryRepository noteQueryRepository;
    private final NoteDetailCache noteDetailCache;

    public NoteDetailLoader(NoteQueryRepository noteQueryRepository, NoteDetailCache noteDetailCache) {
        this.noteQueryRepository = noteQueryRepository;
        this.noteDetailCache = noteDetailCache;
    }

    /**
     * 缓存 → 抢回源锁 → 双重检查 → 回源。
     * 没抢到锁的请求短暂等持锁者回填，超时才降级直查库。
     */
    public NoteDetailView load(Long noteId) {
        CacheRead cached = readCacheQuietly(noteId);
        if (cached.unavailable()) {
            return queryDetail(noteId);
        }
        if (cached.hit()) {
            return cached.view();
        }

        Optional<NoteDetailCache.Lease> lease;
        try {
            lease = noteDetailCache.tryLock(noteId, LOCK_LEASE);
        } catch (RuntimeException e) {
            log.warn("获取详情回源锁失败，降级直查库 noteId={}", noteId, e);
            return queryDetail(noteId);
        }
        if (lease.isEmpty()) {
            return awaitRefill(noteId);
        }

        try (NoteDetailCache.Lease ignored = lease.get()) {
            // 从第一次读缓存 miss 到抢到锁之间，别的线程可能刚好回填完并释放锁，
            // 所以拿到锁后要再读一次，命中就直接用
            CacheRead rechecked = readCacheQuietly(noteId);
            if (rechecked.unavailable()) {
                return queryDetail(noteId);
            }
            return rechecked.hit() ? rechecked.view() : loadFromDb(noteId);
        }
    }

    private NoteDetailView awaitRefill(Long noteId) {
        for (int i = 0; i < WAIT_ROUNDS; i++) {
            if (!sleep(WAIT_STEP)) {
                break;
            }
            CacheRead cached = readCacheQuietly(noteId);
            if (cached.unavailable()) {
                return queryDetail(noteId);
            }
            if (cached.hit()) {
                return cached.view();
            }
        }
        log.debug("等待详情缓存回填超时，直查库 noteId={}", noteId);
        return queryDetail(noteId);
    }

    private CacheRead readCacheQuietly(Long noteId) {
        try {
            NoteDetailView view = noteDetailCache.get(noteId);
            if (view == null) {
                return CacheRead.MISS;
            }
            return CacheRead.hit(view.detail() == null ? null : view);
        } catch (RuntimeException e) {
            log.warn("读笔记详情缓存失败，降级直查库 noteId={}", noteId, e);
            return CacheRead.UNAVAILABLE;
        }
    }

    private NoteDetailView loadFromDb(Long noteId) {
        NoteDetailSnapshot row = noteQueryRepository.findDetail(noteId).orElse(null);
        if (row == null) {
            cacheQuietly(noteId, ABSENT, ABSENT_TTL);
            return null;
        }
        NoteDetailView loaded = new NoteDetailView(row, noteQueryRepository.findTags(noteId));
        cacheQuietly(noteId, loaded, DETAIL_TTL);
        return loaded;
    }

    /** 不走缓存也不回填：用于 Redis 异常或等锁超时的降级路径。 */
    private NoteDetailView queryDetail(Long noteId) {
        return noteQueryRepository.findDetail(noteId)
                .map(row -> new NoteDetailView(row, noteQueryRepository.findTags(noteId)))
                .orElse(null);
    }

    private void cacheQuietly(Long noteId, NoteDetailView view, Duration ttl) {
        try {
            noteDetailCache.put(noteId, view, ttl);
        } catch (RuntimeException e) {
            log.warn("回填笔记详情缓存失败，不影响本次请求 noteId={}", noteId, e);
        }
    }

    private static boolean sleep(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** 缓存读取结果：unavailable=Redis 异常；hit 时 view=null 表示负缓存。 */
    private record CacheRead(boolean unavailable, boolean hit, NoteDetailView view) {

        static final CacheRead MISS = new CacheRead(false, false, null);
        static final CacheRead UNAVAILABLE = new CacheRead(true, false, null);

        static CacheRead hit(NoteDetailView view) {
            return new CacheRead(false, true, view);
        }
    }
}
