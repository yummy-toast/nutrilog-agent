package com.nutrilog.chat;

import com.nutrilog.meal.MealRecords.MealType;
import com.nutrilog.NutriLogApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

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
        "帮我记今天的午饭，米饭150克, 米饭",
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
        "熟米饭二百克, 0, , 1",
        "熟米饭二百克, , , 1",
        "熟米饭二百克, 200, 200, 1"
    })
    void validatesExtractedWeightAndSkipsUnnecessaryCalls(
        String message, BigDecimal modelWeight, BigDecimal expected, int expectedCalls) {
        var calls = new AtomicInteger();
        BigDecimal actual = MealIntent.resolveWeight(message, input -> {
            assertEquals(message, input);
            calls.incrementAndGet();
            return modelWeight;
        });
        assertEquals(expected, actual);
        assertEquals(expectedCalls, calls.get());
    }

    @Test
    void comparesRuleFirstWithModelOnlyOnTheSameInputs() {
        var samples = weightSamples();
        int ruleFirstCalls = 0;
        int modelOnlyCalls = 0;
        for (var sample : samples) {
            var calls = new AtomicInteger();
            Function<String, BigDecimal> simulatedModel = message -> {
                assertEquals(sample.message(), message);
                calls.incrementAndGet();
                return sample.simulatedModelGrams() == null ? null : new BigDecimal(sample.simulatedModelGrams());
            };
            BigDecimal expected = sample.expectedGrams() == null ? null : new BigDecimal(sample.expectedGrams());
            BigDecimal ruleFirst = MealIntent.resolveWeight(sample.message(), simulatedModel);
            assertEquals(normalized(expected), normalized(ruleFirst), "规则优先：" + sample.message());
            int callsAfterRuleFirst = calls.get();
            ruleFirstCalls += callsAfterRuleFirst;

            BigDecimal modelOnly = MealIntent.validatedWeight(simulatedModel.apply(sample.message()));
            assertEquals(normalized(expected), normalized(modelOnly), "仅模型：" + sample.message());
            modelOnlyCalls += calls.get() - callsAfterRuleFirst;
        }
        assertEquals(2, ruleFirstCalls);
        assertEquals(samples.size(), modelOnlyCalls);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "NUTRILOG_LIVE_WEIGHT_BENCHMARK", matches = "1")
    void comparesLiveWeightStrategies() {
        try (var context = new SpringApplicationBuilder(NutriLogApplication.class)
                .profiles("live").web(WebApplicationType.NONE).run()) {
            var gateway = context.getBean(SpringAiChatGateway.class);
            var calls = new AtomicInteger();
            Function<String, BigDecimal> extract = message -> {
                calls.incrementAndGet();
                return gateway.extractWeight(message, new RequestTrace());
            };
            var samples = weightSamples();
            int ruleFirstCorrect = 0;
            int modelOnlyCorrect = 0;
            int ruleFirstCalls = 0;
            int modelOnlyCalls = 0;
            for (Sample sample : samples) {
                BigDecimal expected = sample.expectedGrams() == null ? null : new BigDecimal(sample.expectedGrams());
                int before = calls.get();
                BigDecimal ruleFirst = MealIntent.resolveWeight(sample.message(), extract);
                ruleFirstCalls += calls.get() - before;
                before = calls.get();
                BigDecimal modelOnly = MealIntent.validatedWeight(extract.apply(sample.message()));
                modelOnlyCalls += calls.get() - before;
                boolean ruleFirstMatches = java.util.Objects.equals(normalized(expected), normalized(ruleFirst));
                boolean modelOnlyMatches = java.util.Objects.equals(normalized(expected), normalized(modelOnly));
                if (ruleFirstMatches) ruleFirstCorrect++;
                if (modelOnlyMatches) modelOnlyCorrect++;
                System.out.printf("WEIGHT_CASE %s expected=%s ruleFirst=%s modelOnly=%s%n",
                    sample.message(), expected, ruleFirst, modelOnly);
            }
            System.out.printf("WEIGHT_BENCHMARK samples=%d ruleFirstCorrect=%d ruleFirstCalls=%d modelOnlyCorrect=%d modelOnlyCalls=%d%n",
                samples.size(), ruleFirstCorrect, ruleFirstCalls, modelOnlyCorrect, modelOnlyCalls);
        }
    }

    private record Sample(String message, String expectedGrams, String simulatedModelGrams) {}

    private List<Sample> weightSamples() {
        return List.of(
            new Sample("熟米饭 200 克", "200", "200"),
            new Sample("熟米饭 0.2 千克", "200", "200"),
            new Sample("鸡蛋 50 克", "50", "50"),
            new Sample("米饭 12.5 克", "12.5", "12.5"),
            new Sample("熟米饭二百克", "200", "200"),
            new Sample("米饭零点二千克", "200", "200"),
            new Sample("熟米饭", null, null),
            new Sample("巧克力", null, null)
        );
    }

    private BigDecimal normalized(BigDecimal amount) {
        return amount == null ? null : amount.stripTrailingZeros();
    }
}
