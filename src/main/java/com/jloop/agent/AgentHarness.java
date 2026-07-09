package com.jloop.agent;

import com.jloop.tool.FileTools;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.memory.InMemoryChatMemoryRepository;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Autonomous agent loop harness.
 *
 * Submits a goal to the model with a system prompt that instructs it to:
 *   1. PLAN — break the goal into steps
 *   2. EXECUTE — call available tools
 *   3. OBSERVE — review tool results
 *   4. DECIDE — continue, call more tools, or report DONE
 *
 * The loop keeps running until the model returns a final answer (no tool calls)
 * or maxIterations is hit. Conversation history is preserved via MessageChatMemoryAdvisor
 * so the agent remembers prior tool calls and observations across iterations.
 */
@Component
public class AgentHarness {

    private static final Logger log = LoggerFactory.getLogger(AgentHarness.class);

    private final ChatClient.Builder chatClientBuilder;
    private final FileTools fileTools;
    private final int maxIterations;

    /**
     * System prompt that turns the chat model into an autonomous agent.
     * The model is instructed to think step-by-step, call tools, observe,
     * and explicitly mark when the goal is accomplished.
     */
    static final String SYSTEM_PROMPT = """
            You are an autonomous AI agent with access to tools for file operations and shell commands.

            Available tools:
            - readFile(path): Read a file's contents
            - writeFile(path, content): Create or overwrite a file
            - updateFile(path, oldText, newText): Surgically edit a file by replacing text
            - searchFiles(glob, query): Search for files by glob pattern or content
            - runCommand(command): Run a shell command (bash)

            Your operating loop:
            1. PLAN: Break the goal into concrete steps. Think about what tools you need.
            2. EXECUTE: Call the necessary tools. You can call multiple tools in parallel.
            3. OBSERVE: Review the tool results carefully.
            4. DECIDE: If the goal is not yet complete, continue to the next step (call more tools).
               If the goal IS complete, respond with your final answer prefixed by "DONE: ".

            Rules:
            - Always use tools to gather information before answering. Do not guess file contents.
            - Be methodical: one logical step at a time.
            - If a tool fails, try to understand why and adjust your approach.
            - When you have accomplished the goal, prefix your final response with "DONE: ".
            - Never say "DONE:" unless you have actually completed the goal.
            """;

    public AgentHarness(ChatClient.Builder chatClientBuilder,
                        FileTools fileTools,
                        @Value("${jloop.agent.max-iterations:10}") int maxIterations) {
        this.chatClientBuilder = chatClientBuilder;
        this.fileTools = fileTools;
        this.maxIterations = maxIterations;
        log.info("AgentHarness initialized | maxIterations={}", maxIterations);
    }

    /**
     * Run the autonomous agent loop for a given goal.
     *
     * @param goal the task for the agent to accomplish
     * @return AgentResult with iterations, tool-call log, and final answer
     */
    public AgentResult run(String goal) {
        String conversationId = UUID.randomUUID().toString();
        log.info("🤖 AGENT START | conversationId={} | goal=\"{}\"", conversationId, goal);
        log.info("════════════════════════════════════════════════════════");

        // Each agent run gets its own memory + ChatClient instance so
        // conversations don't bleed between runs
        ChatMemoryRepository memoryRepo = new InMemoryChatMemoryRepository();
        ChatMemory chatMemory = MessageWindowChatMemory.builder()
                .chatMemoryRepository(memoryRepo)
                .maxMessages(50)
                .build();
        MessageChatMemoryAdvisor memoryAdvisor = MessageChatMemoryAdvisor.builder(chatMemory)
                .conversationId(conversationId)
                .build();

        ChatClient agentClient = chatClientBuilder
                .defaultSystem(SYSTEM_PROMPT)
                .defaultTools(fileTools)
                .defaultAdvisors(memoryAdvisor)
                .build();

        List<IterationLog> iterations = new ArrayList<>();
        String finalAnswer = null;
        long totalStart = System.currentTimeMillis();

        for (int i = 1; i <= maxIterations; i++) {
            log.info("────── ITERATION {}/{} ──────", i, maxIterations);

            // Build the prompt: on first iteration, send the goal.
            // On subsequent iterations, send a nudge to continue.
            String userMsg = (i == 1) ? goal : "Continue working on the goal. If done, respond with DONE: <answer>.";

            long iterStart = System.currentTimeMillis();
            ChatResponse response = agentClient.prompt()
                    .user(userMsg)
                    .call()
                    .chatResponse();
            long iterMs = System.currentTimeMillis() - iterStart;

            Generation gen = response.getResult();
            var output = gen.getOutput();
            var toolCalls = output.getToolCalls();
            String content = output.getText();
            String finishReason = gen.getMetadata() != null ? gen.getMetadata().getFinishReason() : "n/a";
            var usage = response.getMetadata() != null ? response.getMetadata().getUsage() : null;

            // Log tool calls in this iteration
            List<String> toolsCalled = new ArrayList<>();
            if (toolCalls != null && !toolCalls.isEmpty()) {
                log.info("🔧 ITERATION {} | {} tool call(s):", i, toolCalls.size());
                for (var tc : toolCalls) {
                    String entry = tc.name() + "(" + truncate(tc.arguments(), 200) + ")";
                    toolsCalled.add(entry);
                    log.info("    └─ {}", entry);
                }
            }

            log.info("📊 ITERATION {} | finishReason={} | tokens={} | {}ms",
                    i, finishReason, usage != null ? usage : "n/a", iterMs);

            // Check if the agent is done (no tool calls = model returned text only)
            boolean hasToolCalls = toolCalls != null && !toolCalls.isEmpty();
            if (!hasToolCalls) {
                // No tool calls means the model returned a final answer
                finalAnswer = content;
                // Strip the "DONE: " prefix if present
                if (finalAnswer != null && finalAnswer.startsWith("DONE: ")) {
                    finalAnswer = finalAnswer.substring(6);
                }
                log.info("✅ ITERATION {} | Agent finished (no tool calls)", i);
                iterations.add(new IterationLog(i, toolsCalled, content, finishReason, iterMs, true));
                break;
            }

            // Log the model's reasoning/content for this iteration
            if (content != null && !content.isBlank()) {
                log.info("💭 ITERATION {} | Agent reasoning:\n{}", i, truncate(content, 1000));
            }

            iterations.add(new IterationLog(i, toolsCalled, content, finishReason, iterMs, false));
        }

        long totalMs = System.currentTimeMillis() - totalStart;

        if (finalAnswer == null) {
            // Hit max iterations without a DONE
            finalAnswer = "Agent did not complete the goal within " + maxIterations + " iterations. " +
                    "Last observation: " + (iterations.isEmpty() ? "none" :
                    truncate(iterations.get(iterations.size() - 1).content(), 500));
            log.warn("⚠️ Agent hit max iterations ({}) without completing", maxIterations);
        }

        int totalToolCalls = iterations.stream().mapToInt(it -> it.toolCalls().size()).sum();

        log.info("════════════════════════════════════════════════════════");
        log.info("🤖 AGENT COMPLETE | {} iterations | {} tool calls | {}ms total",
                iterations.size(), totalToolCalls, totalMs);
        log.info("📋 Final answer:\n{}", finalAnswer);
        log.info("════════════════════════════════════════════════════════");

        return new AgentResult(goal, conversationId, iterations, finalAnswer, totalMs, iterations.size() <= maxIterations);
    }

    // ------------------------------------------------------------------
    // Result records
    // ------------------------------------------------------------------

    public record AgentResult(
            String goal,
            String conversationId,
            List<IterationLog> iterations,
            String finalAnswer,
            long totalMs,
            boolean completed
    ) {}

    public record IterationLog(
            int iteration,
            List<String> toolCalls,
            String content,
            String finishReason,
            long durationMs,
            boolean isFinal
    ) {}

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private static String truncate(String s, int max) {
        if (s == null) return "<null>";
        return s.length() <= max ? s : s.substring(0, max) + "... [truncated, " + s.length() + " total chars]";
    }
}