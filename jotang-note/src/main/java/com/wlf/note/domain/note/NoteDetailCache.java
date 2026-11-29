package com.wlf.note.domain.note;

import com.wlf.note.domain.note.query.NoteDetailView;

import java.time.Duration;
import java.util.Optional;

/** 详情缓存端口。未命中返回 null；负缓存返回 detail 为 null 的视图。 */
public interface NoteDetailCache {

    NoteDetailView get(Long noteId);

    void put(Long noteId, NoteDetailView view, Duration ttl);

    void evict(Long noteId);

    /** 尝试获取回源锁；拿不到返回空，租约到期自动释放。 */
    Optional<Lease> tryLock(Long noteId, Duration lease);

    /** 回源锁句柄，关闭即释放（只释放自己持有的锁）。 */
    interface Lease extends AutoCloseable {

        @Override
        void close();
    }
}
