package com.nutrilog.chat;

import com.nutrilog.meal.MealRecords.MealType;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MealIntentTest {
    @ParameterizedTest
    @CsvSource({
        "帮我记今天午饭，熟米饭 200 克, true",
        "帮我记今天午饭，熟米饭, true",
        "200 克熟米饭有多少热量？, false"
    })
    void routesByIntentEvenWhenWeightIsMissing(String message, boolean expected) {
        assertEquals(expected, MealIntent.wantsToLog(message));
    }

    @ParameterizedTest
    @CsvSource({
        "熟米饭 200 克, 200",
        "熟米饭 0.2 千克, 200",
        "熟米饭,"
    })
    void extractsWeightInGrams(String message, BigDecimal expected) {
        BigDecimal actual = MealIntent.weightGrams(message);
        assertEquals(expected == null ? null : expected.stripTrailingZeros(), actual == null ? null : actual.stripTrailingZeros());
    }

    @ParameterizedTest
    @CsvSource({
        "帮我记今天午饭，熟米饭, 2026-12-02",
        "帮我记昨天午饭，熟米饭, 2026-12-01",
        "帮我记 2026-11-30 早餐，熟米饭, 2026-11-30",
        "帮我记 2026-02-30 早餐，熟米饭,",
        "帮我记午饭，熟米饭,"
    })
    void extractsMealDate(String message, LocalDate expected) {
        LocalDate today = LocalDate.of(2026, 12, 2);
        assertEquals(expected, MealIntent.mealDate(message, today));
    }

    @ParameterizedTest
    @CsvSource({
        "帮我记今天午饭，熟米饭, LUNCH",
        "帮我记今天午餐，熟米饭, LUNCH",
        "帮我记今天晚饭，熟米饭, DINNER",
        "帮我记今天晚餐，熟米饭, DINNER",
        "帮我记今天早饭，熟米饭, BREAKFAST",
        "帮我记今天早餐，熟米饭, BREAKFAST",
        "帮我记今天加餐，熟米饭, SNACK",
        "帮我记今天，熟米饭,"
    })
    void extractsMealTypeFromEitherWording(String message, MealType expected) {
        assertEquals(expected, MealIntent.mealType(message));
    }
    @ParameterizedTest
    @CsvSource({
        "帮我记今天午饭，熟米饭 200 克, 熟米饭",
        "帮我记昨天午餐，熟米饭, 熟米饭",
        "帮我记今天晚饭，熟米饭 200 克, 熟米饭",
        "帮我记今天晚餐，熟米饭, 熟米饭",
        "帮我记今天早饭，熟米饭, 熟米饭",
        "帮我记今天早餐，熟米饭 200 克, 熟米饭",
        "帮我记 2026-11-30 早餐，熟米饭 200 克, 熟米饭",
        "帮我记今天加餐，熟米饭, 熟米饭",
        "帮我记今天午饭，熟米饭二百克, 熟米饭",
        "帮我记今天午饭，200 克,"
    })
    void extractsFoodKeywordFromSimpleLogRequests(String message, String expected) {
        assertEquals(expected, MealIntent.foodKeyword(message));
    }

    @ParameterizedTest
    @CsvSource({
        "帮我记今天午饭，熟米饭, false",
        "帮我记今天午饭，熟米饭二百克, true",
        "帮我记今天午饭，熟米饭 200 克, false",
        "帮我记今天午饭，巧克力, false"
    })
    void requestsWeightExtractionOnlyWhenTheRuleMissesAWeightExpression(
        String message, boolean expected) {
        assertEquals(expected, MealIntent.needsWeightExtraction(message));
    }

    @ParameterizedTest
    @CsvSource({
        "熟米饭 200 克, -200, 200, 0",
        "熟米饭, -200, , 0",
        "熟米饭二百克, -200, , 1",
        "熟米饭二百克, , , 1",
        "熟米饭二百克, 200, 200, 1"
    })
    void validatesExtractedWeightAndSkipsUnnecessaryCalls(
        String message, BigDecimal modelWeight, BigDecimal expected, int expectedCalls) {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        BigDecimal actual = MealIntent.resolveWeight(message, input -> {
            assertEquals(message, input);
            calls.incrementAndGet();
            return modelWeight;
        });
        assertEquals(expected, actual);
        assertEquals(expectedCalls, calls.get());
    }
}
