package com.jloop.tool;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * File and shell tools exposed to the AI model.
 *
 * All file operations are constrained to a configurable workspace root and
 * reject any path that escapes it (path traversal). Shell execution can be
 * disabled via configuration.
 */
@Component
public class FileTools {

    private static final Logger log = LoggerFactory.getLogger(FileTools.class);

    private final Path workspace;
    private final boolean allowCommands;

    public FileTools(@Value("${jloop.workspace:${user.dir}}") String workspace,
                     @Value("${jloop.allow-commands:true}") boolean allowCommands) {
        this.workspace = Paths.get(workspace).toAbsolutePath().normalize();
        this.allowCommands = allowCommands;
        log.info("FileTools initialized | workspace={} | allowCommands={}", workspace, allowCommands);
    }

    // ------------------------------------------------------------------
    // read
    // ------------------------------------------------------------------

    @Tool(description = "Read the full contents of a text file at the given relative path inside the workspace. " +
            "Returns the file content as a string. Use this to inspect source files, configs, or logs.")
    public String readFile(@ToolParam(description = "Relative path of the file to read, e.g. 'src/Main.java'") String path) {
        log.info("🔧 TOOL CALL: readFile(path=\"{}\")", path);
        long start = System.currentTimeMillis();
        try {
            Path resolved = resolveSafe(path);
            if (!Files.isRegularFile(resolved)) {
                log.warn("❌ readFile FAIL: not a regular file: {}", path);
                return "Error: not a regular file: " + path;
            }
            String content = Files.readString(resolved, StandardCharsets.UTF_8);
            log.info("✅ readFile OK: {} | {} chars | {}ms", path, content.length(), System.currentTimeMillis() - start);
            log.debug("📄 readFile content preview:\n{}", truncate(content, 500));
            return content;
        } catch (NoSuchFileException e) {
            log.warn("❌ readFile FAIL: file not found: {}", path);
            return "Error: file not found: " + path;
        } catch (IOException e) {
            log.error("❌ readFile ERROR: {}", e.getMessage(), e);
            return "Error reading file: " + e.getMessage();
        }
    }

    // ------------------------------------------------------------------
    // write (create/overwrite)
    // ------------------------------------------------------------------

    @Tool(description = "Create or overwrite a file at the given relative path inside the workspace with the provided content. " +
            "Creates parent directories as needed. Use this to create new files or replace a file's entire content.")
    public String writeFile(@ToolParam(description = "Relative path of the file to write") String path,
                            @ToolParam(description = "Full text content to write to the file") String content) {
        log.info("🔧 TOOL CALL: writeFile(path=\"{}\", contentLen={})", path, content != null ? content.length() : 0);
        long start = System.currentTimeMillis();
        try {
            Path resolved = resolveSafe(path);
            Files.createDirectories(resolved.getParent());
            Files.writeString(resolved, content, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            log.info("✅ writeFile OK: {} | {} bytes | {}ms", path, content.length(), System.currentTimeMillis() - start);
            log.debug("📄 writeFile content preview:\n{}", truncate(content, 500));
            return "Wrote " + content.length() + " bytes to " + path;
        } catch (IOException e) {
            log.error("❌ writeFile ERROR: {}", e.getMessage(), e);
            return "Error writing file: " + e.getMessage();
        }
    }

    // ------------------------------------------------------------------
    // update (surgical edit of an existing file)
    // ------------------------------------------------------------------

    @Tool(description = "Update an existing file by replacing the first occurrence of an exact text snippet with new text. " +
            "Both oldText and newText must match verbatim (including indentation). Fails if oldText is not found. " +
            "Use readFile first to obtain the exact text to replace.")
    public String updateFile(@ToolParam(description = "Relative path of the file to update") String path,
                             @ToolParam(description = "Exact existing text to find in the file") String oldText,
                             @ToolParam(description = "Replacement text to substitute in place of oldText") String newText) {
        log.info("🔧 TOOL CALL: updateFile(path=\"{}\", oldTextLen={}, newTextLen={})", path, oldText.length(), newText.length());
        log.debug("  oldText=\"{}\"", truncate(oldText, 200));
        log.debug("  newText=\"{}\"", truncate(newText, 200));
        long start = System.currentTimeMillis();
        try {
            Path resolved = resolveSafe(path);
            if (!Files.isRegularFile(resolved)) {
                log.warn("❌ updateFile FAIL: file not found: {}", path);
                return "Error: file not found: " + path;
            }
            String content = Files.readString(resolved, StandardCharsets.UTF_8);
            int idx = content.indexOf(oldText);
            if (idx < 0) {
                log.warn("❌ updateFile FAIL: oldText not found in {}", path);
                return "Error: oldText not found in " + path;
            }
            String updated = content.substring(0, idx) + newText + content.substring(idx + oldText.length());
            Files.writeString(resolved, updated, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            log.info("✅ updateFile OK: {} | replaced at offset {} | {}ms", path, idx, System.currentTimeMillis() - start);
            return "Updated " + path;
        } catch (IOException e) {
            log.error("❌ updateFile ERROR: {}", e.getMessage(), e);
            return "Error updating file: " + e.getMessage();
        }
    }

    // ------------------------------------------------------------------
    // search (grep-like file content search + file globbing)
    // ------------------------------------------------------------------

    @Tool(description = "Search for files in the workspace. " +
            "If 'query' is provided, returns paths of files whose content contains that text (case-sensitive). " +
            "If 'query' is omitted or empty, returns all files matching the 'glob' pattern (e.g. '**/*.java'). " +
            "Results are limited to 200 paths.")
    public String searchFiles(@ToolParam(description = "Optional glob pattern to narrow the file set, e.g. '**/*.java' or '**/application.yml'. Defaults to '**/*'") String glob,
                              @ToolParam(description = "Optional text to search for inside the matched files. Empty means list files only.", required = false) String query) {
        log.info("🔧 TOOL CALL: searchFiles(glob=\"{}\", query=\"{}\")", glob, query);
        long start = System.currentTimeMillis();
        String globPattern = (glob == null || glob.isBlank()) ? "**/*" : glob;
        PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + globPattern);
        List<String> results = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(workspace)) {
            for (Path p : (Iterable<Path>) stream::iterator) {
                if (results.size() >= 200) break;
                if (!Files.isRegularFile(p)) continue;
                Path rel = workspace.relativize(p);
                if (!matcher.matches(rel) && !matcher.matches(p)) continue;
                if (query == null || query.isBlank()) {
                    results.add(rel.toString().replace('\\', '/'));
                } else {
                    try {
                        String content = Files.readString(p, StandardCharsets.UTF_8);
                        if (content.contains(query)) {
                            results.add(rel.toString().replace('\\', '/'));
                        }
                    } catch (IOException ignored) {
                        // skip unreadable files (binary etc.)
                    }
                }
            }
        } catch (IOException e) {
            log.error("❌ searchFiles ERROR: {}", e.getMessage(), e);
            return "Error searching: " + e.getMessage();
        }
        String result = results.isEmpty() ? "No matching files found." : String.join("\n", results);
        log.info("✅ searchFiles OK: {} match(es) | {}ms", results.size(), System.currentTimeMillis() - start);
        if (!results.isEmpty()) {
            log.debug("📄 searchFiles results:\n{}", result);
        }
        return result;
    }

    // ------------------------------------------------------------------
    // bash (run a shell command)
    // ------------------------------------------------------------------

    @Tool(description = "Run a shell command in the workspace directory and return its combined stdout/stderr output. " +
            "Use for builds, tests, git, or any CLI task. Commands run with a 5-minute timeout. " +
            "Can be disabled by the application operator.")
    public String runCommand(@ToolParam(description = "The shell command to execute, e.g. 'mvn clean compile' or 'git status'") String command) {
        log.info("🔧 TOOL CALL: runCommand(command=\"{}\")", command);
        long start = System.currentTimeMillis();
        if (!allowCommands) {
            log.warn("❌ runCommand BLOCKED: command execution is disabled");
            return "Error: command execution is disabled on this server.";
        }
        try {
            ProcessBuilder pb = new ProcessBuilder("sh", "-c", command)
                    .directory(workspace.toFile())
                    .redirectErrorStream(true);
            Process process = pb.start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            boolean finished = process.waitFor(5, TimeUnit.MINUTES);
            if (!finished) {
                process.destroyForcibly();
                log.warn("❌ runCommand TIMEOUT: 5 minutes exceeded");
                return "Error: command timed out after 5 minutes.\n" + output;
            }
            int code = process.exitValue();
            String result = (code == 0 ? "" : "[exit " + code + "] ") + output;
            log.info("✅ runCommand OK: exit={} | {}ms | {} output chars", code, System.currentTimeMillis() - start, output.length());
            log.debug("📄 runCommand output:\n{}", truncate(output, 1000));
            return result;
        } catch (IOException | InterruptedException e) {
            log.error("❌ runCommand ERROR: {}", e.getMessage(), e);
            return "Error running command: " + e.getMessage();
        }
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private Path resolveSafe(String relative) {
        Path resolved = workspace.resolve(relative).toAbsolutePath().normalize();
        if (!resolved.startsWith(workspace)) {
            log.error("🚫 SECURITY: path escapes workspace: input=\"{}\" resolved={}", relative, resolved);
            throw new IllegalArgumentException("Path escapes workspace: " + relative);
        }
        return resolved;
    }

    private static String truncate(String s, int max) {
        if (s == null) return "<null>";
        return s.length() <= max ? s : s.substring(0, max) + "... [truncated, " + s.length() + " total chars]";
    }
}