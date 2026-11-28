package com.wlf.ai.infrastructure.rerank;

import org.springframework.ai.document.Document;

import java.util.List;

/** 对候选块重新排序。 */
public interface Reranker {

    /** 返回重排后的前 topK 个块，顺序即最终顺序。 */
    List<Document> rerank(String query, List<Document> documents, int topK);
}
