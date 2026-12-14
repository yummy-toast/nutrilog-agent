package com.nutrilog.chat;

import com.nutrilog.session.SessionDirectory;
import com.nutrilog.session.SessionDirectory.Turn;
import com.nutrilog.session.SessionDirectory.State;
import com.nutrilog.food.FoodService;
import com.nutrilog.meal.MealRecords;
import org.springframework.beans.factory.ObjectProvider;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import jakarta.servlet.http.HttpServletRequest;
import java.security.Principal;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/sessions/{id}/messages")
public class SessionChatController {
    private static final ZoneId MEAL_ZONE = ZoneId.of("Asia/Shanghai");
    private final SessionDirectory directory;
    private final ChatService chat;
    private final FoodService foods;
    private final ObjectProvider<MealRecords> mealRecords;
    public record Request(String message, Long selectedFoodId, BigDecimal weightGrams) {}

    public SessionChatController(SessionDirectory directory, ChatService chat, FoodService foods,
                                 ObjectProvider<MealRecords> mealRecords) {
        this.directory = directory;
        this.chat = chat;
        this.foods = foods;
        this.mealRecords = mealRecords;
    }

    @PostMapping
    public ChatController.Response send(@PathVariable UUID id, @RequestBody Request request,
                                        Principal principal, HttpServletRequest http) {
        if (principal == null) throw new ChatFailure("UNAUTHORIZED", 401);
        String message = request == null ? null : request.message();
        if (message == null || message.isBlank() || message.length() > 2000)
            throw new ChatFailure("INVALID_MESSAGE", 400);

        var trace = RequestTrace.from(http);
        try {
            var completed = directory.executeTurn(principal.getName(), id, message.strip(), snapshot -> {
                State state = updateSelection(snapshot.state(), request);
                if (request.selectedFoodId() == null && request.weightGrams() == null) {
                    boolean startsDraft = MealIntent.wantsToLog(message);
                    MealDraft draft = startsDraft ? null : state.mealDraft();
                    if (draft != null && draft.operationId() != null && "查看预览".equals(message.strip())) {
                        return draftTurn(state, draft);
                    }
                    if (draft != null && draft.selectedFoodId() == null && draft.candidateFoodIds().size() > 1) {
                        String choice = message.strip();
                        int option = choice.matches("[1-9][0-9]{0,8}") ? Integer.parseInt(choice) : 0;
                        MealDraft selected = draft.selectCandidate(option);
                        if (selected.selectedFoodId() == null) {
                            return draftTurn(state, draft, "选项无效。请从以下食品中选择：\n" + candidateOptions(draft));
                        }
                        return draftTurn(state, selected);
                    }
                    if (draft != null && draft.selectedFoodId() != null && draft.weightGrams() == null) {
                        return draftTurn(state, readDraftWeight(draft, message, trace));
                    }
                    if (startsDraft) {
                        trace.mealStep("route", "NEW_MEAL_DRAFT");
                        String keyword = MealIntent.foodKeyword(message);
                        var candidates = keyword == null || keyword.length() > 100
                            ? List.<Long>of() : foods.search(keyword).stream().map(FoodService.Food::id).toList();
                        Long selected = candidates.size() == 1 ? candidates.getFirst() : null;
                        var newDraft = new MealDraft(keyword, MealIntent.mealDate(message, LocalDate.now(MEAL_ZONE)),
                            MealIntent.mealType(message), null, candidates, selected);
                        return draftTurn(state, readDraftWeight(newDraft, message, trace));
                    }
                }
                trace.mealStep("route", "CHAT");
                var result = chat.replySession(message, trace, recentHistory(snapshot.turns()), state);
                if (request.selectedFoodId() == null && result.searchCandidates().isPresent()) {
                    var candidates = result.searchCandidates().orElseThrow();
                    boolean stillSelected = state.selectedFoodId() != null
                        && candidates.equals(List.of(state.selectedFoodId()));
                    state = new State(candidates, stillSelected ? state.selectedFoodId() : null,
                        stillSelected ? state.weightGrams() : null, stillSelected ? state.weightBasis() : null, state.mealDraft());
                }
                return new SessionDirectory.CompletedTurn(result.answer(), state);
            });
            MealRecords.View preview = null;
            if (completed.openMealPreview()) {
                var draft = completed.state().mealDraft();
                var requestToPreview = new MealRecords.PreviewRequest(
                    draft.selectedFoodId(), draft.weightGrams(), draft.date(), draft.mealType());
                preview = mealRecords.getObject().preview(principal.getName(), requestToPreview, draft.operationId());
            }
            String answer = preview != null && "EXPIRED".equals(preview.status())
                ? "这份预览已过期，请重新发起记餐。" : completed.answer();
            return new ChatController.Response("OK", answer, trace.id(), preview);
        } catch (ResponseStatusException error) {
            int status = error.getStatusCode().value();
            if (status == 503) throw new ChatFailure("SESSION_STORAGE_UNAVAILABLE", 503);
            if (status == 409) throw new ChatFailure("SESSION_BUSY", 409);
            if (status == 403) throw new ChatFailure("SESSION_ACCESS_DENIED", 403);
            throw error;
        }
    }

    private MealDraft readDraftWeight(MealDraft draft, String message, RequestTrace trace) {
        MealDraft updated = draft.supplyWeight(message, input -> {
            trace.mealStep("weight_route", "MODEL_FALLBACK");
            return chat.extractWeight(input, trace);
        });
        trace.mealStep("weight_result", updated.weightGrams() == null ? "ASK_WEIGHT" : "WEIGHT_READY");
        return updated;
    }

    private SessionDirectory.CompletedTurn draftTurn(State state, MealDraft draft) {
        if (draft.candidateFoodIds().size() > 1 && draft.selectedFoodId() == null) {
            return draftTurn(state, draft, "找到多个食品，请回复选项编号：\n" + candidateOptions(draft));
        }
        if (draft.selectedFoodId() == null) {
            return draftTurn(state, draft, "未找到匹配的食品，请用更具体的食品名称重新发起记餐。");
        }
        if (draft.weightGrams() != null && draft.date() != null && draft.mealType() != null
            && !draft.date().isAfter(LocalDate.now(MEAL_ZONE)) && mealRecords.getIfAvailable() != null) {
            MealDraft reserved = draft.reservePreview();
            return new SessionDirectory.CompletedTurn("已生成待确认预览。", withDraft(state, reserved), true);
        }
        String answer = draft.weightGrams() == null
            ? "请补充这份食物的克重，例如 200 克。"
            : "已保存 " + draft.weightGrams().toPlainString() + " 克到记餐草稿，尚未入账。";
        return draftTurn(state, draft, answer);
    }

    private String candidateOptions(MealDraft draft) {
        var options = new java.util.ArrayList<String>();
        for (Long foodId : draft.candidateFoodIds()) {
            options.add((options.size() + 1) + ". " + foods.get(foodId).name());
        }
        return String.join("\n", options);
    }

    private SessionDirectory.CompletedTurn draftTurn(State state, MealDraft draft, String answer) {
        return new SessionDirectory.CompletedTurn(answer, withDraft(state, draft));
    }

    private State withDraft(State state, MealDraft draft) {
        return new State(state.candidateFoodIds(), state.selectedFoodId(), state.weightGrams(),
            state.weightBasis(), draft);
    }

    private State updateSelection(State previous, Request request) {
        Long requestedFood = request.selectedFoodId();
        BigDecimal requestedWeight = request.weightGrams();
        if (requestedFood == null && requestedWeight == null) return previous;

        Long selected = previous.selectedFoodId();
        BigDecimal weight = previous.weightGrams();
        String basis = previous.weightBasis();
        var candidates = previous.candidateFoodIds();
        if (requestedFood != null) {
            try {
                foods.get(requestedFood);
            } catch (ResponseStatusException error) {
                if (error.getStatusCode().value() == 404) throw new ChatFailure("FOOD_NOT_FOUND", 404);
                throw error;
            }
            if (!requestedFood.equals(selected)) {
                weight = null;
                basis = null;
            }
            selected = requestedFood;
            candidates = List.of();
        }
        if (requestedWeight != null) {
            if (selected == null) throw new ChatFailure("FOOD_SELECTION_REQUIRED", 400);
            if (!FoodService.isValidWeight(requestedWeight) || requestedWeight.stripTrailingZeros().scale() > 3)
                throw new ChatFailure("INVALID_WEIGHT", 400);
            weight = requestedWeight.stripTrailingZeros();
            basis = "USER_CONFIRMED";
        }
        return new State(candidates, selected, weight, basis, previous.mealDraft());
    }

    private List<Turn> recentHistory(List<Turn> turns) {
        int from = turns.size();
        long length = 0;
        while (from > 0 && turns.size() - from < 10) {
            Turn turn = turns.get(from - 1);
            length += (long) turn.message().length() + turn.answer().length();
            if (length > 16000) break;
            from--;
        }
        return turns.subList(from, turns.size());
    }
}
