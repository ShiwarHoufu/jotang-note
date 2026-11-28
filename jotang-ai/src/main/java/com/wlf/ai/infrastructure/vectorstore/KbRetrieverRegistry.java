package com.wlf.ai.infrastructure.vectorstore;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 检索策略注册表：线上用哪个由 jotang.ai.rag.strategy 决定，评测可遍历全部。 */
@Component
public class KbRetrieverRegistry {

    private final Map<String, KbRetriever> retrieversByName = new LinkedHashMap<>();
    private final String activeName;

    public KbRetrieverRegistry(List<KbRetriever> retrievers,
                               @Value("${jotang.ai.rag.strategy}") String activeName) {
        for (KbRetriever retriever : retrievers) {
            if (retrieversByName.putIfAbsent(retriever.name(), retriever) != null) {
                throw new IllegalStateException("检索策略重名：" + retriever.name());
            }
        }
        if (!retrieversByName.containsKey(activeName)) {
            throw new IllegalStateException("未知检索策略 " + activeName + "，可选 " + retrieversByName.keySet());
        }
        this.activeName = activeName;
    }

    public KbRetriever active() {
        return retrieversByName.get(activeName);
    }

    public KbRetriever byName(String name) {
        KbRetriever retriever = retrieversByName.get(name);
        if (retriever == null) {
            throw new IllegalStateException("未知检索策略 " + name + "，可选 " + retrieversByName.keySet());
        }
        return retriever;
    }

    /** 按注册顺序返回全部策略，供评测遍历。 */
    public List<KbRetriever> all() {
        return List.copyOf(retrieversByName.values());
    }
}
