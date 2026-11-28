package com.wlf.ai.infrastructure.rerank;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.util.Assert;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 硅基流动 cross-encoder 重排。 */
@Slf4j
public class SiliconFlowReranker implements Reranker {

    private final RestClient client;
    private final String model;

    public SiliconFlowReranker(String baseUrl, String apiKey, String model) {
        Assert.hasText(baseUrl, "rerank base-url 不能为空");
        Assert.hasText(apiKey, "缺少 rerank api-key：设置 JOTANG_RERANK_API_KEY 或 JOTANG_EMBEDDING_API_KEY");
        Assert.hasText(model, "rerank model 不能为空");
        this.model = model;
        this.client = RestClient.builder()
                .baseUrl(baseUrl)
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .requestFactory(requestFactory())
                .build();
    }

    @Override
    public List<Document> rerank(String query, List<Document> documents, int topK) {
        if (documents.isEmpty()) {
            return List.of();
        }
        int limit = Math.min(topK, documents.size());
        List<String> texts = documents.stream()
                .map(document -> document.getText() == null ? "" : document.getText())
                .toList();

        long started = System.nanoTime();
        RerankResponse response;
        try {
            response = client.post()
                    .uri("/rerank")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new RerankRequest(model, query, texts, limit, false))
                    .retrieve()
                    .body(RerankResponse.class);
        } catch (RuntimeException e) {
            throw new IllegalStateException("rerank 调用失败：query=[" + query + "]", e);
        }

        if (response == null || response.results() == null || response.results().isEmpty()) {
            throw new IllegalStateException("rerank 返回为空：query=[" + query + "]");
        }

        List<RankedDocument> ranked = new ArrayList<>();
        Set<Integer> seen = new HashSet<>();
        for (Result result : response.results()) {
            if (result.index() < 0 || result.index() >= documents.size() || !seen.add(result.index())) {
                continue;
            }
            ranked.add(new RankedDocument(documents.get(result.index()), result.relevanceScore()));
        }
        ranked.sort(Comparator.comparingDouble(RankedDocument::score).reversed());

        List<Document> result = ranked.stream()
                .limit(limit)
                .map(RankedDocument::document)
                .toList();
        log.debug("rerank 完成：query=[{}]，候选 {}，返回 {}，耗时 {}ms",
                query, documents.size(), result.size(), (System.nanoTime() - started) / 1_000_000);
        return result;
    }

    private static SimpleClientHttpRequestFactory requestFactory() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(30));
        return factory;
    }

    record RerankRequest(
            String model,
            String query,
            List<String> documents,
            @JsonProperty("top_n") int topN,
            @JsonProperty("return_documents") boolean returnDocuments) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record RerankResponse(List<Result> results) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Result(int index, @JsonProperty("relevance_score") double relevanceScore) {
    }

    private record RankedDocument(Document document, double score) {
    }
}
