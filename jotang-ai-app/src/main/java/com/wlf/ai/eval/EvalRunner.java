package com.wlf.ai.eval;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.wlf.ai.chat.ChatService;
import com.wlf.ai.chat.EvalMode;
import com.wlf.ai.infrastructure.vectorstore.KbRetriever;
import com.wlf.ai.infrastructure.vectorstore.KbRetrieverRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReferenceArray;

/** 评测数据导出：按检索策略逐题作答，产出 RAGAS 输入 JSONL。 */
@Slf4j
@Component
@Profile("eval")
public class EvalRunner implements ApplicationRunner {

    /** 评测不涉及用户数据，给一个固定 id 即可 */
    private static final Long EVAL_USER_ID = 0L;

    private final ChatService chatService;
    private final KbRetrieverRegistry retrievers;
    private final ObjectMapper objectMapper;
    private final ConfigurableApplicationContext context;
    private final Path questionsPath;
    private final Path outputDir;
    /** 留空表示跑全部已注册策略 */
    private final List<String> strategyNames;
    private final List<EvalMode> modes;
    /** 单个（模式, 策略）组合内同时进行的题数 */
    private final int concurrency;

    public EvalRunner(ChatService chatService,
                      KbRetrieverRegistry retrievers,
                      ObjectMapper objectMapper,
                      ConfigurableApplicationContext context,
                      @Value("${jotang.ai.eval.questions:../eval/questions.jsonl}") String questionsPath,
                      @Value("${jotang.ai.eval.output-dir:../eval/out}") String outputDir,
                      @Value("${jotang.ai.eval.strategies}") String strategies,
                      @Value("${jotang.ai.eval.modes}") String modes,
                      @Value("${jotang.ai.eval.concurrency}") int concurrency) {
        this.chatService = chatService;
        this.retrievers = retrievers;
        this.objectMapper = objectMapper;
        this.context = context;
        Path questions = Path.of(questionsPath);
        Path base = baseDirOf(questions);
        this.questionsPath = base.resolve(questions).normalize();
        this.outputDir = base.resolve(Path.of(outputDir)).normalize();
        this.strategyNames = strategies.isBlank()
                ? List.of()
                : Arrays.stream(strategies.split(","))
                        .map(String::strip)
                        .filter(name -> !name.isEmpty())
                        .distinct()
                        .toList();
        this.modes = parseModes(modes);
        this.concurrency = Math.max(1, concurrency);
    }

    @Override
    public void run(ApplicationArguments args) throws IOException {
        List<EvalQuestion> questions = readQuestions();
        List<KbRetriever> selected = strategyNames.isEmpty()
                ? retrievers.all()
                : strategyNames.stream().map(retrievers::byName).toList();
        log.info("评测输入 {}，模式 {}，策略 {}，并发 {}，输出目录 {}",
                questionsPath,
                modes,
                selected.stream().map(KbRetriever::name).toList(),
                concurrency,
                outputDir.toAbsolutePath());

        int failed = 0;
        for (EvalMode mode : modes) {
            for (KbRetriever retriever : selected) {
                failed += runCase(mode, retriever, questions);
            }
        }

        int exitCode = failed == 0 ? 0 : 1;
        System.exit(SpringApplication.exit(context, () -> exitCode));
    }

    /**
     * 单个（模式, 策略）组合并发逐题作答；结果按题目原顺序写到
     * {@code <输出目录>/<模式>-<策略>/run.jsonl}。
     */
    private int runCase(EvalMode mode, KbRetriever retriever, List<EvalQuestion> questions) throws IOException {
        String label = labelOf(mode, retriever);
        Path outputPath = outputDir.resolve(label).resolve("run.jsonl");
        Files.createDirectories(outputPath.getParent());

        int size = questions.size();
        AtomicReferenceArray<String> rows = new AtomicReferenceArray<>(size);
        AtomicInteger completed = new AtomicInteger();
        AtomicInteger failed = new AtomicInteger();
        Semaphore permits = new Semaphore(concurrency);

        // close() 会等所有题跑完
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < size; i++) {
                int index = i;
                EvalQuestion question = questions.get(i);
                acquire(permits, label);
                executor.submit(() -> {
                    try {
                        ChatService.EvalAnswer answer =
                                chatService.answerForEval(EVAL_USER_ID, question.question(), retriever, mode);
                        rows.set(index, objectMapper.writeValueAsString(new RagasRow(
                                question.question(),
                                answer.contexts().stream().map(hit -> hit.text()).toList(),
                                answer.answer(),
                                question.reference())));
                    } catch (RuntimeException e) {
                        failed.incrementAndGet();
                        log.error("{} 评测失败：id={}，question=[{}]", label, question.id(), question.question(), e);
                    } finally {
                        permits.release();
                        log.info("{} 进度 {}/{}：{}", label, completed.incrementAndGet(), size, question.id());
                    }
                });
            }
        }

        int succeeded = 0;
        try (BufferedWriter writer = Files.newBufferedWriter(outputPath, StandardCharsets.UTF_8)) {
            for (int i = 0; i < size; i++) {
                String row = rows.get(i);
                if (row == null) {
                    continue;
                }
                writer.write(row);
                writer.newLine();
                succeeded++;
            }
        }

        log.info("{} 完成：共 {} 题，成功 {}，失败 {}；输出 {}",
                label, size, succeeded, failed.get(), outputPath.toAbsolutePath());
        return failed.get();
    }

    private static void acquire(Semaphore permits, String label) throws IOException {
        try {
            permits.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(label + " 评测被中断", e);
        }
    }

    private static List<EvalMode> parseModes(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of(EvalMode.FORCED);
        }
        return Arrays.stream(raw.split(","))
                .map(String::strip)
                .filter(name -> !name.isEmpty())
                .map(EvalRunner::parseMode)
                .distinct()
                .toList();
    }

    private static EvalMode parseMode(String name) {
        try {
            return EvalMode.valueOf(name.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("未知评测模式 " + name + "，可选 FORCED、TOOL", e);
        }
    }

    private static String labelOf(EvalMode mode, KbRetriever retriever) {
        return mode.name().toLowerCase(Locale.ROOT) + "-" + retriever.name();
    }

    /** 相对路径在 IDEA 工作目录、模块目录、仓库根下都可能成立，用 questions.jsonl 实际存在与否来判定。 */
    private static Path baseDirOf(Path questions) {
        if (questions.isAbsolute()) {
            return Path.of("");
        }

        List<Path> bases = new ArrayList<>();
        Path cwd = Path.of("").toAbsolutePath();
        bases.add(cwd);
        if (cwd.getParent() != null) {
            bases.add(cwd.getParent());
        }
        try {
            Path location = Path.of(EvalRunner.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI());
            for (Path dir = location; dir != null; dir = dir.getParent()) {
                bases.add(dir);
            }
        } catch (Exception e) {
            log.debug("无法从 class 位置推断评测目录", e);
        }

        for (Path base : bases) {
            if (Files.exists(base.resolve(questions))) {
                return base;
            }
        }
        return cwd;
    }

    private List<EvalQuestion> readQuestions() throws IOException {
        List<EvalQuestion> questions = new ArrayList<>();
        try (BufferedReader reader = Files.newBufferedReader(questionsPath, StandardCharsets.UTF_8)) {
            String line;
            int lineNo = 0;
            while ((line = reader.readLine()) != null) {
                lineNo++;
                if (line.isBlank()) {
                    continue;
                }
                EvalQuestion question = objectMapper.readValue(line, EvalQuestion.class);
                if (question.question() == null || question.question().isBlank()) {
                    throw new IOException("第 " + lineNo + " 行缺少 question：" + questionsPath.toAbsolutePath());
                }
                questions.add(question);
            }
        }
        return questions;
    }

    /** 评测集一题；question 与 reference 由人工维护。 */
    private record EvalQuestion(String id, String question, String reference) {
    }

    /** RAGAS 单轮样本字段；不要加额外字段，ragas 按关键字构造样本。 */
    private record RagasRow(
            @JsonProperty("user_input") String userInput,
            @JsonProperty("retrieved_contexts") List<String> retrievedContexts,
            String response,
            String reference) {
    }
}
