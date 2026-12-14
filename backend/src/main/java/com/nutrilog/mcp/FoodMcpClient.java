package com.nutrilog.mcp;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Local client for the bundled read-only stdio server. */
public final class FoodMcpClient {
    private final Path jar;
    private final JsonMapper json = JsonMapper.builder().build();

    public FoodMcpClient(Path jar) { this.jar = jar.toAbsolutePath(); }

    public <T> T call(String tool, Map<String, ?> arguments, Class<T> output) {
        Process process;
        try {
            process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar", jar.toString(), "--food-mcp-stdio")
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        } catch (IOException failure) {
            throw unavailable();
        }
        var task = new FutureTask<>(() -> exchange(process, tool, arguments));
        Thread.startVirtualThread(task);
        try {
            var result = task.get(10, TimeUnit.SECONDS);
            return switch (result.path("status").asString()) {
                case "OK" -> json.treeToValue(result.get("data"), output);
                case "NOT_FOUND" -> throw new ResponseStatusException(HttpStatus.NOT_FOUND, "食品不存在");
                case "INVALID_ARGUMENT" -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "食品查询参数无效");
                default -> throw unavailable();
            };
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (ExecutionException | TimeoutException failure) {
            throw unavailable();
        } finally {
            process.destroyForcibly();
            task.cancel(true);
        }
    }

    private JsonNode exchange(Process process, String tool, Map<String, ?> arguments) throws IOException {
        try (var reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
             var writer = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8))) {
            send(writer, Map.of("jsonrpc", "2.0", "id", 1, "method", "initialize", "params", Map.of(
                "protocolVersion", "2025-06-18", "capabilities", Map.of(),
                "clientInfo", Map.of("name", "nutrilog", "version", "1.0.0"))));
            var initialized = response(reader, 1);
            if (!"2025-06-18".equals(initialized.path("protocolVersion").asString())) throw unavailable();
            send(writer, Map.of("jsonrpc", "2.0", "method", "notifications/initialized"));
            send(writer, Map.of("jsonrpc", "2.0", "id", 2, "method", "tools/call",
                "params", Map.of("name", tool, "arguments", arguments)));
            return response(reader, 2).path("structuredContent");
        }
    }

    private JsonNode response(BufferedReader reader, int id) throws IOException {
        String line = reader.readLine();
        if (line == null) throw unavailable();
        var reply = json.readTree(line);
        if (reply.path("id").asInt() != id || !reply.path("result").isObject()) throw unavailable();
        return reply.path("result");
    }

    private void send(BufferedWriter writer, Map<String, ?> message) throws IOException {
        writer.write(json.writeValueAsString(message));
        writer.newLine();
        writer.flush();
    }

    private ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "食品 MCP 服务暂不可用");
    }
}
