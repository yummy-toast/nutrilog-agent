package com.nutrilog.chat;

import com.nutrilog.food.FoodService;
import com.nutrilog.meal.MealRecords;
import com.nutrilog.session.SessionDirectory;
import com.nutrilog.session.SessionDirectory.State;
import org.springframework.beans.factory.ObjectProvider;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

final class MealDialogue {
    private static final ZoneId MEAL_ZONE = ZoneId.of("Asia/Shanghai");
    private final ChatService chat;
    private final FoodService foods;
    private final ObjectProvider<MealRecords> mealRecords;
    private final boolean semanticRouting;

    MealDialogue(ChatService chat, FoodService foods, ObjectProvider<MealRecords> mealRecords,
                 boolean semanticRouting) {
        this.chat = chat;
        this.foods = foods;
        this.mealRecords = mealRecords;
        this.semanticRouting = semanticRouting;
    }

    SessionDirectory.CompletedTurn route(String owner, State state, String message, RequestTrace trace) {
        if (semanticRouting) return semanticTurn(owner, state, message, trace);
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
        return null;
    }

    private SessionDirectory.CompletedTurn semanticTurn(String owner, State state, String message,
                                                          RequestTrace trace) {
        MealDraft draft = state.mealDraft();
        LocalDate today = LocalDate.now(MEAL_ZONE);
        if (draft != null && draft.operationId() != null && "查看预览".equals(message)) {
            return draftTurn(state, draft);
        }
        MealAction action;
        if (draft != null && draft.selectedFoodId() == null && !draft.candidateFoodIds().isEmpty()
            && message.matches("[0-9]{1,9}")) {
            action = new MealAction(MealAction.Kind.SELECT, null, null, null, null, Integer.parseInt(message));
        } else if (draft != null && draft.selectedFoodId() != null && draft.weightGrams() == null
            && message.matches("[0-9]+(?:\\.[0-9]+)?\\s*(?:千克|克)")) {
            action = new MealAction(MealAction.Kind.UPDATE, null, MealIntent.weightGrams(message), null, null, null);
        } else {
            String context = "今天：" + today + "。";
            if (draft != null) {
                context += "当前已有草稿，食品：" + draft.foodKeyword() + "，日期：" + draft.date()
                    + "，餐次：" + draft.mealType() + "，克重：" + draft.weightGrams()
                    + "，已选食品：" + (draft.selectedFoodId() != null)
                    + "，已有预览：" + (draft.operationId() != null) + "。候选：\n" + candidateOptions(draft);
            }
            action = chat.interpretMeal(message, context, trace);
        }
        if (action == null || action.action() == MealAction.Kind.UNKNOWN) {
            return draftTurn(state, draft, "暂时无法判断你的意思，请明确是记餐、补充信息、修改还是查询营养。");
        }
        if (action.action() == MealAction.Kind.QUERY) return null;
        if (draft == null && action.action() != MealAction.Kind.START) {
            return draftTurn(state, null, "当前没有记餐草稿，请先说要记哪一餐。");
        }
        if (action.action() == MealAction.Kind.CANCEL) {
            String answer = revokeDraft(owner, draft) ? "已取消记餐。" : "这餐已确认，请在日报中修改。";
            return new SessionDirectory.CompletedTurn(answer, withDraft(state, null), false, draft.operationId() != null);
        }

        boolean start = action.action() == MealAction.Kind.START;
        if (action.date() != null && action.date().isAfter(today)) {
            return draftTurn(state, draft, "请提供今天或更早的用餐日期。");
        }
        if (action.weightGrams() != null && MealIntent.validatedWeight(action.weightGrams()) == null) {
            return draftTurn(state, draft, "请提供有效克重，例如 150 克。");
        }
        String food = action.food() == null ? null : action.food().strip();
        if (food != null && (food.isEmpty() || food.length() > 100)) {
            return draftTurn(state, draft, "请提供具体食品名称。");
        }

        MealDraft base = start ? new MealDraft(null, null, null, null) : draft;
        boolean changedFood = food != null && !food.equals(base.foodKeyword());
        var candidates = changedFood
            ? foods.search(food).stream().map(FoodService.Food::id).toList()
            : base.candidateFoodIds();
        Long selected = changedFood ? null : base.selectedFoodId();
        if (changedFood && candidates.size() == 1) selected = candidates.getFirst();
        if (action.action() == MealAction.Kind.SELECT) {
            Integer option = action.option();
            if (option == null || option < 1 || option > candidates.size() || changedFood) {
                return draftTurn(state, draft, "选项无效，请从当前候选中选择。\n" + candidateOptions(draft));
            }
            selected = candidates.get(option - 1);
        }
        var next = new MealDraft(food == null ? base.foodKeyword() : food,
            action.date() == null ? base.date() : action.date(),
            action.mealType() == null ? base.mealType() : action.mealType(),
            action.weightGrams() == null ? base.weightGrams() : action.weightGrams(),
            candidates, selected);
        if (!start && next.equals(new MealDraft(base.foodKeyword(), base.date(), base.mealType(),
                base.weightGrams(), base.candidateFoodIds(), base.selectedFoodId()))) {
            return draftTurn(state, base);
        }
        if (draft != null && !revokeDraft(owner, draft) && !start) {
            return draftTurn(state, null, "这餐已确认，请在日报中修改。");
        }
        var turn = draftTurn(state, next);
        if (draft != null && draft.operationId() != null && !turn.openMealPreview()) {
            return new SessionDirectory.CompletedTurn(turn.answer(), turn.state(), false, true);
        }
        return turn;
    }

    private boolean revokeDraft(String owner, MealDraft draft) {
        return draft.operationId() == null || mealRecords.getObject().revoke(owner, draft.operationId());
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
        if (draft.foodKeyword() == null) return draftTurn(state, draft, "请补充食品名称。");
        if (draft.selectedFoodId() == null) {
            return draftTurn(state, draft, "未找到匹配的食品，请用更具体的食品名称重新发起记餐。");
        }
        if (draft.weightGrams() != null && draft.date() != null && draft.mealType() != null
            && !draft.date().isAfter(LocalDate.now(MEAL_ZONE)) && mealRecords.getIfAvailable() != null) {
            MealDraft reserved = draft.reservePreview();
            return new SessionDirectory.CompletedTurn("已生成待确认预览。", withDraft(state, reserved), true);
        }
        if (semanticRouting && draft.weightGrams() != null) {
            if (draft.date() == null) return draftTurn(state, draft, "请补充用餐日期。");
            if (draft.mealType() == null) return draftTurn(state, draft, "请补充餐次。");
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

}
