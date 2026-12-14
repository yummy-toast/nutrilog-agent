package com.nutrilog.chat;

import com.nutrilog.meal.MealRecords.MealType;
import java.math.BigDecimal;
import java.time.LocalDate;

record MealAction(Kind action, String food, BigDecimal weightGrams, LocalDate date,
                  MealType mealType, Integer option) {
    enum Kind { START, UPDATE, SELECT, CANCEL, QUERY, UNKNOWN }
}
