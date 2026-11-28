package com.wlf.ai.infrastructure.vectorstore;

import com.wlf.ai.infrastructure.rerank.Reranker;
import org.springframework.ai.document.Document;

import java.util.List;

/** 先召回候选，再交给 reranker 重排。 */
public class RerankKbRetriever implements KbRetriever {

    private final String name;
    private final KbRetriever recall;
    private final Reranker reranker;
    private final int topK;

    public RerankKbRetriever(String name, KbRetriever recall, Reranker reranker, int topK) {
        this.name = name;
        this.recall = recall;
        this.reranker = reranker;
        this.topK = topK;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public List<Document> retrieve(String query) {
        return reranker.rerank(query, recall.retrieve(query), topK);
    }
}
