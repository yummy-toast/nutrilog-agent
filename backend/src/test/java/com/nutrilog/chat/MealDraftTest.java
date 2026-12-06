package com.nutrilog.chat;

import com.nutrilog.meal.MealRecords.MealType;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MealDraftTest {
    private final MealDraft originalDraft =
        new MealDraft("熟米饭", LocalDate.of(2026, 12, 4), MealType.LUNCH, null);

    @Test
    void continuesExistingDraftWhenWeightArrives() {
        MealDraft updatedDraft = originalDraft.supplyWeight("200 克");

        assertEquals(BigDecimal.valueOf(200), updatedDraft.weightGrams());
        assertEquals(originalDraft.foodKeyword(), updatedDraft.foodKeyword());
        assertEquals(originalDraft.date(), updatedDraft.date());
        assertEquals(originalDraft.mealType(), updatedDraft.mealType());
    }

    @Test
    void keepsWaitingWhenReplyHasNoWeight() {
        assertEquals(originalDraft, originalDraft.supplyWeight("不知道"));
    }

    @Test
    void choosesCandidateByDisplayedPositionAndKeepsDraftOnInvalidChoice() {
        var draft = new MealDraft("米饭", originalDraft.date(), MealType.LUNCH,
            BigDecimal.valueOf(200), List.of(169756L, 168935L), null);

        assertEquals(draft, draft.selectCandidate(3));
        var selected = draft.selectCandidate(2);
        assertEquals(168935L, selected.selectedFoodId());
        assertEquals(BigDecimal.valueOf(200), selected.weightGrams());
    }
}
