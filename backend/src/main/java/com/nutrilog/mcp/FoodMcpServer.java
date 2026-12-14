package com.nutrilog.mcp;

import com.nutrilog.food.FoodService;
import com.nutrilog.food.JsonFoodCatalog;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

public final class FoodMcpServer {
    private static final String VERSION = "2025-06-18";
    private final JsonMapper json = JsonMapper.builder().build();
    private final FoodService foods = new FoodService(new JsonFoodCatalog());

    public static void run() throws IOException {
        new FoodMcpServer().serve();
    }

    private void serve() throws IOException {
        var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        var output = new java.io.PrintWriter(System.out, true, StandardCharsets.UTF_8);
        for (String line; (line = input.readLine()) != null; ) {
            JsonNode request;
            try {
                request = json.readTree(line);
            } catch (RuntimeException invalid) {
                output.println(json.writeValueAsString(error(null, -32700, "Parse error")));
                continue;
            }
            if (!request.isObject() || !"2.0".equals(request.path("jsonrpc").asString())
                || !request.path("method").isTextual()) {
                output.println(json.writeValueAsString(error(null, -32600, "Invalid Request")));
                continue;
            }
            if (!request.has("id")) continue;
            JsonNode id = request.get("id");
            JsonNode params = request.path("params");
            var response = switch (request.path("method").asString()) {
                case "initialize" -> result(id, Map.of("protocolVersion", VERSION,
                    "serverInfo", Map.of("name", "nutrilog-food", "version", "1.0.0"),
                    "capabilities", Map.of("tools", Map.of())));
                case "ping" -> result(id, Map.of());
                case "tools/list" -> result(id, Map.of("tools", descriptors()));
                case "tools/call" -> call(id, params);
                default -> error(id, -32601, "Method not found");
            };
            output.println(json.writeValueAsString(response));
        }
    }

    private Map<String, Object> call(JsonNode id, JsonNode params) {
        var args = params.path("arguments");
        if (!args.isObject()) return error(id, -32602, "Missing tool arguments");
        try {
            Object data;
            switch (params.path("name").asString()) {
                case "search_foods" -> {
                    var keyword = args.path("keyword");
                    if (args.size() != 1 || !keyword.isTextual()) return error(id, -32602, "Expected keyword");
                    data = foods.search(keyword.asString());
                }
                case "calculate_nutrition" -> {
                    var foodId = args.path("foodId");
                    var grams = args.path("weightGrams");
                    if (args.size() != 2 || !foodId.isIntegralNumber() || !foodId.canConvertToLong()
                        || !grams.isNumber()) return error(id, -32602, "Expected foodId and weightGrams");
                    data = foods.calculate(foodId.asLong(), json.treeToValue(grams, BigDecimal.class));
                }
                default -> { return error(id, -32602, "Unknown tool"); }
            }
            return toolResult(id, Map.of("status", "OK", "data", data), false);
        } catch (ResponseStatusException rejected) {
            String status = rejected.getStatusCode().value() == 404 ? "NOT_FOUND" : "INVALID_ARGUMENT";
            return toolResult(id, Map.of("status", status, "message", rejected.getReason()), true);
        }
    }

    private Map<String, Object> toolResult(JsonNode id, Map<String, Object> data, boolean error) {
        return result(id, Map.of("structuredContent", data, "isError", error,
            "content", List.of(Map.of("type", "text", "text", json.writeValueAsString(data)))));
    }

    private List<Map<String, Object>> descriptors() {
        return List.of(
            tool("search_foods", "查询本地食品目录", Map.of("keyword", Map.of("type", "string")),
                List.of("keyword")),
            tool("calculate_nutrition", "使用食品编号和克重计算营养", Map.of(
                "foodId", Map.of("type", "integer"), "weightGrams", Map.of("type", "number")),
                List.of("foodId", "weightGrams")));
    }

    private Map<String, Object> tool(String name, String description, Map<String, Object> properties,
                                     List<String> required) {
        return Map.of("name", name, "description", description, "annotations", Map.of("readOnlyHint", true),
            "inputSchema", Map.of("type", "object", "properties", properties, "required", required,
                "additionalProperties", false));
    }

    private Map<String, Object> result(JsonNode id, Map<String, ?> data) {
        return Map.of("jsonrpc", "2.0", "id", id, "result", data);
    }

    private Map<String, Object> error(JsonNode id, int code, String message) {
        return Map.of("jsonrpc", "2.0", "id", id == null ? json.nullNode() : id,
            "error", Map.of("code", code, "message", message));
    }
}
