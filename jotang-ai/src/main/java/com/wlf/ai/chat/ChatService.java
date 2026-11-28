package com.wlf.ai.chat;

import com.wlf.ai.chat.dto.ChatStreamEvent;
import com.wlf.ai.chat.persistence.ConversationStore;
import com.wlf.ai.chat.tool.KbHit;
import com.wlf.ai.chat.tool.KbSearchTool;
import com.wlf.ai.chat.tool.NoteReadTool;
import com.wlf.ai.chat.tool.NoteSearchTool;
import com.wlf.ai.infrastructure.llm.LlmClient;
import com.wlf.ai.infrastructure.llm.LlmMessage;
import com.wlf.ai.infrastructure.note.NoteGateway;
import com.wlf.ai.infrastructure.quota.AiQuota;
import com.wlf.ai.infrastructure.quota.FixedWindowRateLimiter;
import com.wlf.ai.infrastructure.vectorstore.KbRetriever;
import com.wlf.ai.infrastructure.vectorstore.KbRetrieverRegistry;
import com.wlf.common.BusinessException;
import com.wlf.common.ErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * AI 对话：一轮问答与恢复最近一次会话。
 *
 * <p>对话会把消息写进 {@code ai_message}；模型可经工具检索笔记与知识库。
 */
@Slf4j
@Service
public class ChatService {

    /** 送模型的上下文窗口：只保留最近这么多条消息 */
    private static final int CONTEXT_MESSAGES = 40;

    private static final PromptTemplate AUGMENT_PROMPT = new PromptTemplate(RagPrompts.AUGMENT);

    private final LlmClient llmClient;
    /** 对话与摘要各算各的额度：两者代价差一个数量级，共用一个桶会互相挤占 */
    private final FixedWindowRateLimiter rateLimiter;
    private final NoteGateway noteGateway;
    private final ConversationStore conversationStore;
    private final KbRetrieverRegistry retrievers;

    public ChatService(LlmClient llmClient,
                       FixedWindowRateLimiter rateLimiter,
                       NoteGateway noteGateway,
                       ConversationStore conversationStore,
                       KbRetrieverRegistry retrievers) {
        this.llmClient = llmClient;
        this.rateLimiter = rateLimiter;
        this.noteGateway = noteGateway;
        this.conversationStore = conversationStore;
        this.retrievers = retrievers;
    }

    /** 一轮对话。留空 conversationId 即开新会话；带了 id 却查不到一律 40400。 */
    public Reply chat(Long userId, String message, String conversationId) {
        boolean existing = conversationId != null && !conversationId.isBlank();
        String id = existing ? conversationId : UUID.randomUUID().toString();
        List<LlmMessage> history = existing ? requireHistory(userId, id) : List.of();

        rateLimiter.acquire(userId, AiQuota.CHAT);

        String reply = ask(userId, history, message);
        conversationStore.appendTurn(userId, id, message, reply);
        return new Reply(reply, id);
    }

    /** 流式一轮对话。查历史、限流在返回 Flux 之前完成，异常仍能走 JSON；之后只能靠 error 事件。 */
    public Streamed stream(Long userId, String message, String conversationId) {
        boolean existing = conversationId != null && !conversationId.isBlank();
        String id = existing ? conversationId : UUID.randomUUID().toString();
        List<LlmMessage> history = existing ? requireHistory(userId, id) : List.of();

        rateLimiter.acquire(userId, AiQuota.CHAT);

        StringBuilder reply = new StringBuilder();
        Flux<ChatStreamEvent> body = Flux.defer(() ->
                        llmClient.streamChat(ChatPrompt.SYSTEM, contextWindow(history), message,
                                new KbSearchTool(userId, retrievers.active()),
                                new NoteSearchTool(userId, noteGateway),
                                new NoteReadTool(userId, noteGateway, llmClient)))
                .map(chunk -> {
                    reply.append(chunk);                    // 攒全文，用于落库
                    return ChatStreamEvent.delta(chunk);    // 发给前端的增量
                })
                // 先落库再发 done：前端收到 done 后立刻重连会话时历史已经在库里
                .concatWith(Mono.fromCallable(() -> {
                    conversationStore.appendTurn(userId, id, message, reply.toString().strip());
                    return ChatStreamEvent.done(id);
                }).subscribeOn(Schedulers.boundedElastic()))
                .onErrorResume(e -> {
                    log.error("流式对话失败，conversationId={}", id, e);
                    return Flux.just(ChatStreamEvent.error(ErrorCode.AI_UNAVAILABLE, "对话服务暂不可用，请稍后重试"));
                });

        return new Streamed(id, Flux.concat(Flux.just(ChatStreamEvent.start(id)), body));
    }

    /**
     * 评测用一轮问答：空历史、不限流、不落库。
     * 显式传入检索策略与模式，便于一次进程内做对比。
     */
    public EvalAnswer answerForEval(Long userId, String question, KbRetriever retriever, EvalMode mode) {
        return switch (mode) {
            case TOOL -> answerWithTool(userId, question, retriever);
            case FORCED -> answerWithForcedContext(question, retriever);
        };
    }

    /** 模型自主调用检索工具。 */
    private EvalAnswer answerWithTool(Long userId, String question, KbRetriever retriever) {
        KbSearchTool kbSearchTool = new KbSearchTool(userId, retriever);
        String answer = llmClient.chat(ChatPrompt.SYSTEM, List.of(), question,
                ChatOptions.builder().temperature(0.0).build(), kbSearchTool).strip();
        return new EvalAnswer(answer, kbSearchTool.retrievedHits());
    }

    /** 固定检索一次，把原始 topK 按顺序拼进用户消息。 */
    private EvalAnswer answerWithForcedContext(String question, KbRetriever retriever) {
        List<KbHit> contexts = retriever.retrieve(question).stream().map(KbHit::from).toList();
        Map<String, Object> variables = Map.of(
                "context", formatContexts(contexts),
                "query", question);
        String answer = llmClient.chat(ChatPrompt.SYSTEM, List.of(), AUGMENT_PROMPT.render(variables),
                ChatOptions.builder().temperature(0.0).build()).strip();
        return new EvalAnswer(answer, contexts);
    }

    /** 上下文带序号、标题与来源，便于模型引用；没有命中时明确告知。 */
    private static String formatContexts(List<KbHit> contexts) {
        if (contexts.isEmpty()) {
            return "（知识库没有检索到相关内容）";
        }
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < contexts.size(); i++) {
            KbHit hit = contexts.get(i);
            text.append('[').append(i + 1).append("] ");
            if (!hit.title().isEmpty()) {
                text.append('《').append(hit.title()).append('》');
            }
            if (!hit.source().isEmpty()) {
                text.append(" 来源：").append(hit.source());
            }
            text.append('\n').append(hit.text()).append("\n\n");
        }
        return text.toString().strip();
    }

    /** 该用户最近一次会话及其历史；刷新页面后前端靠它接回上一段对话。 */
    public History history(Long userId) {
        return conversationStore.findLatestConversationId(userId)
                .map(id -> new History(id, conversationStore.findMessages(userId, id).stream()
                        .map(row -> new History.Message(row.role().name(), row.content()))
                        .toList()))
                .orElseGet(History::empty);
    }



    private List<LlmMessage> requireHistory(Long userId, String conversationId) {
        List<LlmMessage> history = conversationStore.findMessages(userId, conversationId);
        if (history.isEmpty()) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        return history;
    }

    private String ask(Long userId, List<LlmMessage> history, String message) {
        try {
            return llmClient.chat(ChatPrompt.SYSTEM, contextWindow(history), message,
                    new KbSearchTool(userId, retrievers.active()),
                    new NoteSearchTool(userId, noteGateway),
                    new NoteReadTool(userId, noteGateway, llmClient)
            ).strip();
        } catch (RuntimeException e) {
            log.error("调用对话模型失败，异常类型={}", e.getClass().getName(), e);
            throw new BusinessException(ErrorCode.AI_UNAVAILABLE, "对话服务暂不可用，请稍后重试");
        }
    }

    /** 超出窗口的旧消息只留在库里和界面上，不再参与模型计算 */
    private static List<LlmMessage> contextWindow(List<LlmMessage> history) {
        if (history.size() <= CONTEXT_MESSAGES) {
            return history;
        }
        return List.copyOf(history.subList(history.size() - CONTEXT_MESSAGES, history.size()));
    }



    /** 一轮问答的输出。 */
    public record Reply(String reply, String conversationId) {
    }

    /** 评测一轮的输出。 */
    public record EvalAnswer(String answer, List<KbHit> contexts) {
    }

    /** 流式一轮对话：会话 id 与事件流。 */
    public record Streamed(String conversationId, Flux<ChatStreamEvent> events) {
    }

    /** 最近一次会话及其历史。 */
    public record History(String conversationId, List<Message> messages) {

        public record Message(String role, String content) {
        }

        static History empty() {
            return new History(null, List.of());
        }
    }
}
