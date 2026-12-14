package com.nutrilog.chat;

import com.nutrilog.food.FoodService;
import com.nutrilog.meal.MealRecords.MealType;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.function.Function;
import java.util.regex.Pattern;

final class MealIntent {
    private static final String EXPLICIT_DATE = "[0-9]{4}-[0-9]{2}-[0-9]{2}";
    private static final Pattern DATE = Pattern.compile("(?<![0-9])" + EXPLICIT_DATE + "(?![0-9])");
    private static final Pattern WEIGHT = Pattern.compile(
        "(?<![.0-9+-])([0-9]+(?:\\.[0-9]+)?)\\s*(千克|克)");

    private static final Pattern CHINESE_WEIGHT = Pattern.compile("[零〇一二两三四五六七八九十百千万点半]+\\s*(千克|克)");

    static boolean needsWeightExtraction(String message) {
        return weightGrams(message) == null && CHINESE_WEIGHT.matcher(message).find();
    }

    private MealIntent() {}

    static boolean wantsToLog(String message) {
        return message.contains("帮我记");
    }

    static BigDecimal weightGrams(String message) {
        var matcher = WEIGHT.matcher(message);
        if (!matcher.find()) {
            return null;
        }

        BigDecimal amount = new BigDecimal(matcher.group(1));
        String unit = matcher.group(2);
        if ("千克".equals(unit)) {
            return amount.multiply(BigDecimal.valueOf(1000));
        }
        return amount;
    }

    static BigDecimal resolveWeight(String message, Function<String, BigDecimal> extractor) {
        BigDecimal grams = weightGrams(message);
        if (grams == null && needsWeightExtraction(message)) {
            grams = extractor.apply(message);
        }
        return validatedWeight(grams);
    }

    static BigDecimal validatedWeight(BigDecimal grams) {
        return FoodService.isValidWeight(grams) && grams.stripTrailingZeros().scale() <= 3
            ? grams : null;
    }

    static LocalDate mealDate(String message, LocalDate today) {
        var matcher = DATE.matcher(message);
        if (matcher.find()) {
            try {
                return LocalDate.parse(matcher.group());
            } catch (DateTimeParseException invalidDate) {
                return null;
            }
        }
        if (message.contains("昨天")) {
            return today.minusDays(1);
        }
        if (message.contains("今天")) {
            return today;
        }
        return null;
    }

    static MealType mealType(String message) {
        if (message.contains("午饭") || message.contains("午餐")) {
            return MealType.LUNCH;
        }
        if (message.contains("晚饭") || message.contains("晚餐")) {
            return MealType.DINNER;
        }
        if (message.contains("早饭") || message.contains("早餐")) {
            return MealType.BREAKFAST;
        }
        if (message.contains("加餐")) {
            return MealType.SNACK;
        }
        return null;
    }

    static String foodKeyword(String message) {
        String withoutWeight = WEIGHT.matcher(message.replaceFirst("^帮我记", "").stripLeading()).replaceFirst("");
        String keyword = CHINESE_WEIGHT.matcher(withoutWeight).replaceFirst("")
            .replaceFirst("^(?:今天|昨天|" + EXPLICIT_DATE + ")?(?:的(?=早饭|早餐|午饭|午餐|晚饭|晚餐|加餐))?\\s*(?:午饭|午餐|晚饭|晚餐|早饭|早餐|加餐)?[，,\\s]*", "")
            .strip();
        return keyword.isEmpty() ? null : keyword;
    }
}
