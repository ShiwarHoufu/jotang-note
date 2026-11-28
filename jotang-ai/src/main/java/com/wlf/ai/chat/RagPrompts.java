package com.wlf.ai.chat;

/** RAG 提示词模板。 */
public final class RagPrompts {

    /** 检索结果拼进用户消息的模板；{context} 与 {query} 由调用方填充。 */
    public static final String AUGMENT = """
            以下是知识库中检索到的内容：

            ---------------------
            {context}
            ---------------------

            请严格依据以上内容回答用户的问题；
            不要复述这段说明。

            用户的问题：{query}
            """;

    private RagPrompts() {
    }
}
