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


    @Bean
    public KbRetriever dense(KbVectorStore store) {
        return new DenseKbRetriever("dense-k4-t0.5", store, 4, 0.5);
    }

    @Bean
    public KbRetriever denseRerank(KbVectorStore store, Reranker reranker) {
        KbRetriever recall = new DenseKbRetriever("dense-k15-t0.5-recall", store, 15, 0.5);
        return new RerankKbRetriever("dense-k15-t0.5-rerank-bge-k4", recall, reranker, 4);
    }
}
