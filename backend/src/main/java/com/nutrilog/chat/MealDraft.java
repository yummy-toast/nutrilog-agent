package com.nutrilog.chat;

import com.nutrilog.meal.MealRecords.MealType;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

public record MealDraft(String foodKeyword, LocalDate date, MealType mealType, BigDecimal weightGrams,
                        List<Long> candidateFoodIds, Long selectedFoodId, UUID operationId) {
    public MealDraft {
        candidateFoodIds = candidateFoodIds == null ? List.of() : List.copyOf(candidateFoodIds);
    }

    public MealDraft(String foodKeyword, LocalDate date, MealType mealType, BigDecimal weightGrams,
                     List<Long> candidateFoodIds, Long selectedFoodId) {
        this(foodKeyword, date, mealType, weightGrams, candidateFoodIds, selectedFoodId, null);
    }

    MealDraft reservePreview() {
        if (operationId != null) return this;
        return new MealDraft(foodKeyword, date, mealType, weightGrams, candidateFoodIds, selectedFoodId,
            UUID.randomUUID());
    }

    public MealDraft(String foodKeyword, LocalDate date, MealType mealType, BigDecimal weightGrams) {
        this(foodKeyword, date, mealType, weightGrams, List.of(), null);
    }

    MealDraft selectCandidate(int option) {
        if (selectedFoodId != null || option < 1 || option > candidateFoodIds.size()) {
            return this;
        }
        return new MealDraft(foodKeyword, date, mealType, weightGrams, candidateFoodIds,
            candidateFoodIds.get(option - 1));
    }

    MealDraft supplyWeight(String message) {
        return supplyWeight(message, ignored -> null);
    }

    MealDraft supplyWeight(String message, Function<String, BigDecimal> extractor) {
        if (weightGrams != null) {
            return this;
        }
        BigDecimal grams = MealIntent.resolveWeight(message, extractor);
        if (grams == null) {
            return this;
        }
        return new MealDraft(foodKeyword, date, mealType, grams, candidateFoodIds, selectedFoodId);
    }
}
