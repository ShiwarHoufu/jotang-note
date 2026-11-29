package com.wlf.ai.infrastructure.vectorstore;

import org.springframework.ai.document.Document;

import java.util.List;

/** 知识库检索策略：新增策略只需实现本接口并注册为 Bean。 */
public interface KbRetriever {

    /** 策略名，配置与评测目录都用它，必须唯一且稳定。 */
    String name();

    List<Document> retrieve(String query);
}
