package com.jloop.web;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api")
public class ChatController {

    private static final Logger log = LoggerFactory.getLogger(ChatController.class);

    private final ChatClient chatClient;

    public ChatController(ChatClient chatClient) {
        this.chatClient = chatClient;
    }

    /**
     * POST /api/chat  { "message": "..." }
     * The model can autonomously call the registered file/shell tools to satisfy the request.
     */
    @PostMapping("/chat")
    public String chat(@RequestBody ChatRequest request) {
        log.info("════════════════════════════════════════════════════════");
        log.info("▶ USER REQUEST: {}", request.message());
        log.info("──────────────────────────────────────────────────────────");

        ChatResponse response = chatClient.prompt()
                .user(request.message())
                .call()
                .chatResponse();

        // Log the full response metadata (includes tool calls if any)
        List<Generation> generations = response.getResults();
        for (int i = 0; i < generations.size(); i++) {
            Generation gen = generations.get(i);
            var output = gen.getOutput();
            var genMetadata = gen.getMetadata();

            // Tool calls are visible in the assistant message
            var toolCalls = output.getToolCalls();
            if (toolCalls != null && !toolCalls.isEmpty()) {
                log.info("🔧 TOOL CALLS in response[{}] (model requested {} tool(s)):", i, toolCalls.size());
                for (var tc : toolCalls) {
                    log.info("    └─ tool='{}' id='{}' args={}", tc.name(), tc.id(), tc.arguments());
                }
            }

            // Log finish reason and usage
            String finishReason = genMetadata != null ? genMetadata.getFinishReason() : "n/a";
            var usage = response.getMetadata() != null ? response.getMetadata().getUsage() : null;
            log.info("📊 RESPONSE[{}] | finishReason={} | usage={}", i, finishReason, usage != null ? usage : "n/a");
        }

        String content = response.getResult().getOutput().getText();

        log.info("──────────────────────────────────────────────────────────");
        log.info("◀ AGENT RESPONSE ({} chars):\n{}", content != null ? content.length() : 0, content);
        log.info("════════════════════════════════════════════════════════");

        return content;
    }

    public record ChatRequest(String message) {}
}