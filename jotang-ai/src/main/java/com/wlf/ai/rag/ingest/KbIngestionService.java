package com.wlf.ai.rag.ingest;

import com.wlf.ai.infrastructure.vectorstore.KbChunkFields;
import com.wlf.ai.infrastructure.vectorstore.KbVectorStore;
import com.wlf.ai.rag.ingest.persistence.KbDocumentStateStore;
import com.wlf.common.BusinessException;
import com.wlf.common.ErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

/** 知识库导入：先把目录下的文件加载成 {@link Resource}。 */
@Slf4j
@Service
public class KbIngestionService {

    /** 目标块大小（token）。中文约 400~600 字 */
    private static final int CHUNK_SIZE = 600;
    /** 相邻块重叠的 token 数 */
    private static final int CHUNK_OVERLAP = 100;
    /** 按标点回退时，块短于这个字符数就不回退，避免切出碎块 */
    private static final int MIN_CHUNK_SIZE_CHARS = 200;
    /** 短于这个长度的块直接丢弃 */
    private static final int MIN_CHUNK_LENGTH_TO_EMBED = 10;
    /** 单篇文档最多切多少块，防止异常文件把索引撑爆 */
    private static final int MAX_NUM_CHUNKS = 5000;

    /**
     * 切块参数快照，写进状态表：参数一变旧行的指纹就失效，整库重新索引。
     * 改标点表或 keepSeparator 这类非数字选项要手动 force，不在快照里。
     */
    private static final String CHUNK_CONFIG =
            CHUNK_SIZE + "x" + CHUNK_OVERLAP + "x" + MIN_CHUNK_SIZE_CHARS + "x" + MIN_CHUNK_LENGTH_TO_EMBED + "x" + MAX_NUM_CHUNKS;

    /** 英文标点之外补上中文句读，切分点更自然 */
    private static final List<Character> PUNCTUATION =
            List.of('.', '?', '!', '\n', '。', '？', '！', '；', ';');

    private final TokenTextSplitter splitter = TokenTextSplitter.builder()
            .withChunkSize(CHUNK_SIZE)
            .withChunkOverlap(CHUNK_OVERLAP)
            .withMinChunkSizeChars(MIN_CHUNK_SIZE_CHARS)
            .withMinChunkLengthToEmbed(MIN_CHUNK_LENGTH_TO_EMBED)
            .withMaxNumChunks(MAX_NUM_CHUNKS)
            .withKeepSeparator(true)
            .withPunctuationMarks(PUNCTUATION)
            .build();

    private final ResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();

    private final String kbDir;
    private final String embeddingModel;
    private final KbDocumentReader documentReader;
    private final KbVectorStore kbVectorStore;
    private final KbDocumentStateStore stateStore;

    /** 同一 JVM 内只允许一个重建在跑；多实例部署时挡不住，需换分布式锁 */
    private final ReentrantLock reindexLock = new ReentrantLock();

    public KbIngestionService(@Value("${jotang.ai.kb.dir}") String kbDir,
                              @Value("${spring.ai.openai.embedding.model:unknown}") String embeddingModel,
                              KbDocumentReader documentReader,
                              KbVectorStore kbVectorStore,
                              KbDocumentStateStore stateStore) {
        this.kbDir = kbDir;
        this.embeddingModel = embeddingModel;
        this.documentReader = documentReader;
        this.kbVectorStore = kbVectorStore;
        this.stateStore = stateStore;
    }


    /** 增量导入整个知识库目录：内容未变的文件跳过，最后清理已消失文件的块与状态。 */
    public IngestReport ingestAll(boolean force) {
        if (!reindexLock.tryLock()) {
            throw new BusinessException(ErrorCode.KB_REBUILD_RUNNING);
        }
        try {
            return doIngestAll(force);
        } finally {
            reindexLock.unlock();
        }
    }

    private IngestReport doIngestAll(boolean force) {
        List<Resource> resources = loadResources();

        Set<String> currentPaths = resources.stream()
                .map(this::relativePath)
                .collect(Collectors.toSet());

        Map<String, String> indexedHashes = force
                ? Map.of()
                : stateStore.findHashes(embeddingModel, CHUNK_CONFIG);

        List<String> failed = new ArrayList<>();
        int indexed = 0;
        int skipped = 0;

        for (Resource resource : resources) {
            try {
                String path = relativePath(resource);
                String hash = contentHash(resource);
                if (hash.equals(indexedHashes.get(path))) {
                    skipped++;
                    continue;
                }

                int chunks = ingest(resource);
                stateStore.save(path, sha256(path), hash, chunks, embeddingModel, CHUNK_CONFIG);
                indexed++;
                log.info("已导入 {}，{} 个块", resource.getFilename(), chunks);
            } catch (BusinessException e) {
                failed.add(resource.getFilename() + "：" + e.getMessage());
                log.warn("导入失败 {}：{}", resource.getFilename(), e.getMessage());
            } catch (RuntimeException e) {
                failed.add(resource.getFilename() + "：" + e.getMessage());
                log.error("导入失败 {}", resource.getFilename(), e);
            }
        }

        kbVectorStore.removeStale(currentPaths);
        stateStore.deleteNotIn(currentPaths);

        log.info("知识库导入完成：文件 {} 个，成功 {} 个，跳过 {} 个，失败 {} 个",
                resources.size(), indexed, skipped, failed.size());
        return new IngestReport(resources.size(), indexed, skipped, failed);
    }


    /** 导入单个文件：解析 → 切块 → 补元数据 → 覆盖该文档在向量库里的旧块。 */
    private int ingest(Resource resource) {
        KbMetadata metadata = metadataOf(resource);
        List<Document> rawChunks = splitter.apply(documentReader.read(resource));
        List<Document> enrichedChunks = enrich(rawChunks, metadata);
        kbVectorStore.replaceDocument(metadata.documentId(), enrichedChunks);
        return enrichedChunks.size();
    }


    /** 加载知识库目录下的所有普通文件，按路径排序；不支持的类型留给读取阶段拒绝。 */
    public List<Resource> loadResources() {
        Path root = Paths.get(kbDir).toAbsolutePath().normalize();
        if (!Files.isDirectory(root)) {
            throw new BusinessException(ErrorCode.SERVER_ERROR, "知识库目录不存在：" + root);
        }

        String base = root.toUri().toString();
        if (!base.endsWith("/")) {
            base += "/";
        }

        Resource[] found;
        try {
            found = resolver.getResources(base + "**/*");
        } catch (IOException e) {
            log.error("扫描知识库目录失败：{}", root, e);
            throw new BusinessException(ErrorCode.SERVER_ERROR, "扫描知识库目录失败");
        }

        List<Resource> resources = Arrays.stream(found)
                // 去掉目录、隐藏文件（.DS_Store 之类）
                .filter(resource -> resource instanceof FileSystemResource file && file.getFile().isFile())
                .filter(resource -> {
                    String filename = resource.getFilename();
                    return filename != null && !filename.startsWith(".");
                })
                .sorted(Comparator.comparing(Resource::getDescription))
                .toList();

        log.info("知识库目录 {} 加载到 {} 个文件", root, resources.size());
        return resources;
    }




    private List<Document> enrich(List<Document> chunks, KbMetadata metadata) {
        return chunks.stream().map(chunk -> {
            int chunkIndex = intValue(chunk.getMetadata().get(KbChunkFields.CHUNK_INDEX));
            int totalChunks = intValue(chunk.getMetadata().get(KbChunkFields.TOTAL_CHUNKS));

            // Qdrant payload 只接受标量；TextReader 的 charset 等对象字段不能带进去
            Map<String, Object> payload = new HashMap<>();
            payload.put(KbChunkFields.DOCUMENT_ID, metadata.documentId());
            payload.put(KbChunkFields.DOCUMENT_PATH, metadata.path());
            payload.put(KbChunkFields.TITLE, metadata.title());
            payload.put(KbChunkFields.SOURCE_URL, metadata.sourceUrl());
            payload.put(KbChunkFields.STATUS, KbChunkFields.STATUS_ACTIVE);
            payload.put(KbChunkFields.CHUNK_INDEX, chunkIndex);
            payload.put(KbChunkFields.TOTAL_CHUNKS, totalChunks);

            return Document.builder()
                    .id(pointId(metadata.documentId(), chunkIndex))
                    .text(chunk.getText())
                    .metadata(payload)
                    .build();
        }).toList();
    }

    private KbMetadata metadataOf(Resource resource) {
        String path = relativePath(resource);
        String filename = resource.getFilename();
        String title = stripExtension(filename);
        // source_url 等官网来源信息等 manifest 接入后再补
        return new KbMetadata(sha256(path), path, title, "");
    }

    private String relativePath(Resource resource) {
        if (!(resource instanceof FileSystemResource file)) {
            throw new BusinessException(ErrorCode.SERVER_ERROR, "无法解析文件路径：" + resource);
        }
        Path root = Paths.get(kbDir).toAbsolutePath().normalize();
        Path path = file.getFile().toPath().toAbsolutePath().normalize();
        if (!path.startsWith(root)) {
            throw new BusinessException(ErrorCode.SERVER_ERROR, "文件不在知识库目录内：" + path);
        }
        return root.relativize(path).toString().replace('\\', '/');
    }

    private static int intValue(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }

    /** Qdrant 的 point id 必须是 UUID；用文档 id + 块序号生成，重复导入会覆盖同一个点。 */
    private static String pointId(String documentId, int chunkIndex) {
        String seed = documentId + ":" + chunkIndex;
        return UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8)).toString();
    }

    /** 文件字节的 SHA-256；边读边算，大 PDF 不进内存。 */
    private static String contentHash(Resource resource) {
        try (InputStream in = resource.getInputStream();
             DigestInputStream digest = new DigestInputStream(
                     in, MessageDigest.getInstance("SHA-256"))) {
            digest.transferTo(OutputStream.nullOutputStream());
            return HexFormat.of().formatHex(digest.getMessageDigest().digest());
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.SERVER_ERROR,
                    "读取文件失败：" + resource.getFilename());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM 不支持 SHA-256", e);
        }
    }

    /** 文档 id 取相对路径的哈希：文件挪动或改名视为新文档，重跑是幂等的。 */
    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM 不支持 SHA-256", e);
        }
    }

    private static String stripExtension(String filename) {
        int dot = filename.lastIndexOf('.');
        return dot > 0 ? filename.substring(0, dot) : filename;
    }


    private record KbMetadata(String documentId, String path, String title, String sourceUrl) {
    }

    /** 一次增量导入的结果。 */
    public record IngestReport(int total, int indexed, int skipped, List<String> failed) {

        public IngestReport {
            failed = List.copyOf(failed);
        }
    }
}
