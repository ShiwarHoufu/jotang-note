package com.wlf.ai.infrastructure.vectorstore;

import org.springframework.ai.document.Document;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;

/** 向量相似度检索。 */
@Component
public class DenseKbRetriever implements KbRetriever {

    private final String name;
    private final KbVectorStore store;
    private final int topK;
    private final double threshold;

    @Autowired
    public DenseKbRetriever(KbVectorStore store,
                            @Value("${jotang.ai.rag.top-k}") int topK,
                            @Value("${jotang.ai.rag.threshold}") double threshold) {
        this("dense", store, topK, threshold);
    }

    /** 命名构造：评测变体用。 */
    public DenseKbRetriever(String name, KbVectorStore store, int topK, double threshold) {
        this.name = name;
        this.store = store;
        this.topK = topK;
        this.threshold = threshold;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public List<Document> retrieve(String query) {
        return store.search(query, topK, threshold);
    }
}
