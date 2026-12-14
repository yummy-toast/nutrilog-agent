package com.nutrilog.agent;

import com.nutrilog.food.FoodService;
import com.nutrilog.mcp.FoodMcpClient;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import java.util.List;
import java.util.function.Supplier;
import java.util.function.Consumer;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class FoodAgentTools {
    protected final FoodService service;
    private final Consumer<List<FoodService.Food>> onSearch;
    private final FoodMcpClient mcp;

    public FoodAgentTools(FoodService service) { this(service, foods -> {}, null); }

    @org.springframework.beans.factory.annotation.Autowired
    public FoodAgentTools(FoodService service, @Value("${nutrilog.food.mcp-jar:}") String mcpJar) {
        this(service, foods -> {}, mcpJar.isBlank() ? null : new FoodMcpClient(Path.of(mcpJar)));
    }

    private FoodAgentTools(FoodService service, Consumer<List<FoodService.Food>> onSearch, FoodMcpClient mcp) {
        this.service = service;
        this.onSearch = onSearch;
        this.mcp = mcp;
    }
    public FoodAgentTools observingSearch(Consumer<List<FoodService.Food>> observer) {
        return new FoodAgentTools(service, observer, mcp);
    }
    public record Result<T>(String status, T data, String message) {}
    @Tool(description = "按食品关键词搜索候选。保留生熟、加盐等限定；多个候选时向用户澄清，不得擅自选择。无候选不得编造食品。")
    public Result<List<FoodService.Food>> searchFoods(String keyword) {
        var result = execute(() -> mcp == null || keyword == null ? service.search(keyword) :
            List.of(mcp.call("search_foods", Map.of("keyword", keyword), FoodService.Food[].class)));
        if (result.data() != null) onSearch.accept(result.data());
        return result;
    }
    @Tool(description = "按已选定的食品编号和可食部克重计算营养。仅使用用户选定或搜索确认的编号；缺重量先追问。MISSING表示未知，不得说成0。返回来源，不得自行改写数值。")
    public Result<FoodService.Calculation> calculateFoodNutrition(Long foodId, BigDecimal weightGrams) {
        return execute(() -> mcp == null || foodId == null || weightGrams == null
            ? service.calculate(foodId, weightGrams)
            : mcp.call("calculate_nutrition", Map.of("foodId", foodId, "weightGrams", weightGrams),
                FoodService.Calculation.class));
    }
    private <T> Result<T> execute(Supplier<T> work) {
        try { return new Result<>("OK", work.get(), null); }
        catch (ResponseStatusException error) {
            return new Result<>(switch (error.getStatusCode().value()) {
                case 404 -> "NOT_FOUND";
                case 503 -> "UNAVAILABLE";
                default -> "INVALID_ARGUMENT";
            },
                null, error.getReason());
        }
    }
}
