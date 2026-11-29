package com.wlf.ai.eval;

import com.wlf.ai.infrastructure.rerank.Reranker;
import com.wlf.ai.infrastructure.rerank.SiliconFlowReranker;
import com.wlf.ai.infrastructure.vectorstore.DenseKbRetriever;
import com.wlf.ai.infrastructure.vectorstore.KbRetriever;
import com.wlf.ai.infrastructure.vectorstore.KbVectorStore;
import com.wlf.ai.infrastructure.vectorstore.RerankKbRetriever;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** 重排评测变体：对照组取前 4，实验组召回 20 后重排取前 4。 */
@Configuration
@Profile("eval")
public class EvalRerankConfig {

    @Bean
    public Reranker reranker(
            @Value("${jotang.ai.rag.rerank.base-url}") String baseUrl,
            @Value("${jotang.ai.rag.rerank.api-key}") String apiKey,
            @Value("${jotang.ai.rag.rerank.model}") String model) {
        return new SiliconFlowReranker(baseUrl, apiKey, model);
    }

    /** 和实验组共用同一个候选池，但不重排，只按向量分数取前 4。 */
    @Bean
    public KbRetriever denseK4LowThreshold(KbVectorStore store) {
        return new DenseKbRetriever("dense-k4-t0.3", store, 4, 0.3);
    }

    @Bean
    public KbRetriever denseK20Rerank(KbVectorStore store, Reranker reranker) {
        KbRetriever recall = new DenseKbRetriever("dense-k20-t0.3-recall", store, 20, 0.3);
        return new RerankKbRetriever("dense-k20-t0.3-rerank-bge-k4", recall, reranker, 4);
    }
}
