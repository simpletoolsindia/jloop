package com.jloop.web;

import com.jloop.agent.AgentHarness;
import com.jloop.agent.AgentHarness.AgentResult;
import com.jloop.agent.AgentHarness.IterationLog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * REST API for the autonomous agent harness.
 *
 * POST /api/agent  { "goal": "..." }
 *   → Runs the autonomous agent loop, returns a structured result.
 *
 * GET /api/agent
 *   → Health/info endpoint showing harness capabilities.
 */
@RestController
@RequestMapping("/api/agent")
public class AgentController {

    private static final Logger log = LoggerFactory.getLogger(AgentController.class);

    private final AgentHarness harness;

    public AgentController(AgentHarness harness) {
        this.harness = harness;
    }

    /**
     * Submit a goal for the autonomous agent to accomplish.
     * The agent will plan, call tools, observe results, and iterate
     * until the goal is complete or max iterations is reached.
     */
    @PostMapping
    public AgentResponse agent(@RequestBody AgentRequest request) {
        log.info("🎯 AGENT REQUEST | goal=\"{}\"", request.goal());
        AgentResult result = harness.run(request.goal());

        List<IterationSummary> iterations = result.iterations().stream()
                .map(it -> new IterationSummary(
                        it.iteration(),
                        it.toolCalls(),
                        truncate(it.content(), 500),
                        it.finishReason(),
                        it.durationMs(),
                        it.isFinal()
                ))
                .toList();

        return new AgentResponse(
                result.goal(),
                result.conversationId(),
                iterations,
                result.finalAnswer(),
                result.totalMs(),
                result.iterations().size(),
                result.completed()
        );
    }

    /**
     * Health/info endpoint.
     */
    @GetMapping
    public String info() {
        return """
                JLoop Autonomous Agent Harness
                ================================
                POST /api/agent  { "goal": "your task" }
                  → Agent plans, calls tools, observes, and iterates until done.

                Available tools: readFile, writeFile, updateFile, searchFiles, runCommand

                Example:
                  curl -X POST localhost:8080/api/agent \\
                    -H 'Content-Type: application/json' \\
                    -d '{"goal":"List all Java files, read pom.xml, and report the artifactId"}'
                """;
    }

    // ------------------------------------------------------------------
    // Request/Response records
    // ------------------------------------------------------------------

    public record AgentRequest(String goal) {}

    public record AgentResponse(
            String goal,
            String conversationId,
            List<IterationSummary> iterations,
            String finalAnswer,
            long totalMs,
            int iterationCount,
            boolean completed
    ) {}

    public record IterationSummary(
            int iteration,
            List<String> toolCalls,
            String content,
            String finishReason,
            long durationMs,
            boolean isFinal
    ) {}

    private static String truncate(String s, int max) {
        if (s == null) return null;
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }
}