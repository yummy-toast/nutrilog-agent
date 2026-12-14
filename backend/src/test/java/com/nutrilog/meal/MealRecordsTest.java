package com.nutrilog.meal;

import com.nutrilog.food.FoodService;
import com.nutrilog.food.JsonFoodCatalog;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

class MealRecordsTest {
    @TempDir Path data;
    private final Instant now = Instant.parse("2026-11-06T02:00:00Z");
    private final ZoneId zone = ZoneId.of("Asia/Shanghai");

    private MealRecords records(Instant time) {
        return new MealRecords("jdbc:h2:file:" + data.resolve("meals"),
            new FoodService(new JsonFoodCatalog()), Clock.fixed(time, zone));
    }

    private MealRecords.PreviewRequest request() {
        return new MealRecords.PreviewRequest(168935L, new BigDecimal("200"),
            LocalDate.of(2026, 11, 6), MealRecords.MealType.LUNCH);
    }

    @Test void confirmationAndRevocationHaveOneWinner() throws Exception {
        var service = records(now);
        var preview = service.preview("alice", request());
        var start = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var confirm = executor.submit(() -> {
                start.await();
                try {
                    service.confirm("alice", preview.operationId());
                    return true;
                } catch (ResponseStatusException revoked) {
                    assertEquals(410, revoked.getStatusCode().value());
                    return false;
                }
            });
            var revoke = executor.submit(() -> {
                start.await();
                return service.revoke("alice", preview.operationId());
            });
            start.countDown();
            boolean confirmed = confirm.get(10, TimeUnit.SECONDS);
            assertNotEquals(confirmed, revoke.get(10, TimeUnit.SECONDS));
            assertEquals(confirmed ? "CONFIRMED" : "REVOKED", service.get("alice", preview.operationId()).status());
            assertEquals(confirmed ? 1 : 0, service.daily("alice", request().date()).records().size());
        }
    }

    @Test void revokedReservationCannotBeCreatedAfterRestart() {
        var id = java.util.UUID.randomUUID();
        assertTrue(records(now).revoke("alice", id));
        assertEquals(410, assertThrows(ResponseStatusException.class, () ->
            records(now.plusSeconds(1)).preview("alice", request(), id)).getStatusCode().value());
    }

    @Test void draftPreviewRetryPreservesIdAndExpirationAfterReopen() {
        var operationId = java.util.UUID.randomUUID();
        var first = records(now).preview("alice", request(), operationId);

        var retry = records(now.plusSeconds(180)).preview("alice", request(), operationId);
        assertEquals(operationId, retry.operationId());
        assertEquals(now.plusSeconds(600), retry.expiresAt());
        assertEquals(first, retry);

        var expired = records(now.plusSeconds(601)).preview("alice", request(), operationId);
        assertEquals("EXPIRED", expired.status());
        assertEquals(first.expiresAt(), expired.expiresAt());
    }

    @Test void confirmsOnceAcrossConcurrentRetriesAndDatabaseReopen() throws Exception {
        var records = records(now);
        var preview = records.preview("alice", request());
        assertEquals("PENDING", preview.status());
        assertNull(preview.recordId());
        assertEquals(new BigDecimal("260.00"), preview.details().nutrition().energy().amount());

        var start = new CountDownLatch(1);
        var firstCaller = records(now.plusSeconds(1));
        var secondCaller = records(now.plusSeconds(2));
        MealRecords.View confirmed;
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> { start.await(); return firstCaller.confirm("alice", preview.operationId()); });
            var second = executor.submit(() -> { start.await(); return secondCaller.confirm("alice", preview.operationId()); });
            start.countDown();
            confirmed = first.get(10, TimeUnit.SECONDS);
            assertEquals(confirmed, second.get(10, TimeUnit.SECONDS));
        }
        assertEquals("CONFIRMED", confirmed.status());
        assertEquals(preview.operationId(), confirmed.recordId());
        assertEquals(preview.details(), confirmed.details());
        var restarted = records(now.plusSeconds(601));
        assertEquals(confirmed, restarted.confirm("alice", preview.operationId()));
        assertEquals(1, restarted.daily("alice", request().date()).records().size());
        try (var connection = java.sql.DriverManager.getConnection("jdbc:h2:file:" + data.resolve("meals"), "sa", "");
             var statement = connection.prepareStatement("""
                 SELECT event_type FROM meal_audit WHERE operation_id = ?
                 """)) {
            statement.setString(1, preview.operationId().toString());
            try (var audit = statement.executeQuery()) {
                assertTrue(audit.next());
                assertEquals("MEAL_CREATED", audit.getString("event_type"));
                assertFalse(audit.next());
            }
        }
    }

    @Test void rejectsOtherUsersAndExpiredPreviews() {
        var records = records(now);
        var preview = records.preview("alice", request());
        assertEquals(404, assertThrows(ResponseStatusException.class,
            () -> records.get("bob", preview.operationId())).getStatusCode().value());
        assertEquals(404, assertThrows(ResponseStatusException.class,
            () -> records.confirm("bob", preview.operationId())).getStatusCode().value());
        var later = records(now.plusSeconds(600));
        assertEquals("EXPIRED", later.get("alice", preview.operationId()).status());
        assertEquals(410, assertThrows(ResponseStatusException.class,
            () -> later.confirm("alice", preview.operationId())).getStatusCode().value());
        assertNull(later.get("alice", preview.operationId()).recordId());
    }

    @Test void validatesPreviewInputsBeforeCreatingAnOperation() {
        var records = records(now);
        var request = request();
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> records.preview("alice",
            new MealRecords.PreviewRequest(request.foodId(), BigDecimal.ZERO, request.date(), request.mealType())))
            .getStatusCode().value());
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> records.preview("alice",
            new MealRecords.PreviewRequest(request.foodId(), request.weightGrams(), request.date().plusDays(1), request.mealType())))
            .getStatusCode().value());
        assertEquals(404, assertThrows(ResponseStatusException.class, () -> records.preview("alice",
            new MealRecords.PreviewRequest(999L, request.weightGrams(), request.date(), request.mealType())))
            .getStatusCode().value());
    }

    @Test void dailyUsesOnlyOwnersConfirmedSnapshotsForTheMealDate() {
        var catalog = new JsonFoodCatalog().all();
        var source = catalog.getFirst().source();
        var complete = new FoodService.Food(1L, "完整食品", "COOKED", java.util.List.of(),
            new FoodService.Nutrients(new BigDecimal("100"), new BigDecimal("10"), BigDecimal.ZERO,
                new BigDecimal("20")), source);
        var incomplete = new FoodService.Food(2L, "缺项食品", "COOKED", java.util.List.of(),
            new FoodService.Nutrients(new BigDecimal("50"), null, BigDecimal.ZERO, null), source);
        var foods = new FoodService(() -> java.util.List.of(complete, incomplete));
        String url = "jdbc:h2:file:" + data.resolve("daily");
        var writer = new MealRecords(url, foods, Clock.fixed(now, zone));
        LocalDate day = request().date().minusDays(1);
        var first = new MealRecords.PreviewRequest(1L, new BigDecimal("100"), day, MealRecords.MealType.LUNCH);
        var second = new MealRecords.PreviewRequest(2L, new BigDecimal("100"), day, MealRecords.MealType.DINNER);

        var a = writer.preview("alice", first);
        writer.confirm("alice", a.operationId());
        writer.confirm("alice", a.operationId());
        writer.confirm("alice", writer.preview("alice", second).operationId());
        writer.preview("alice", first);
        writer.confirm("bob", writer.preview("bob", first).operationId());
        writer.confirm("alice", writer.preview("alice", requestWithDate(first, day.minusDays(1))).operationId());

        var reader = new MealRecords(url, new FoodService(java.util.List::of), Clock.fixed(now, zone));
        var report = reader.daily("alice", day);
        assertEquals(2, report.records().size());
        assertTrue(report.records().stream().allMatch(row -> row.details().date().equals(day)));
        assertEquals(new MealRecords.Total("COMPLETE", new BigDecimal("150.00"), new BigDecimal("150.00"),
            "kcal", 2, 0), report.totals().energy());
        assertEquals(new MealRecords.Total("PARTIAL", null, new BigDecimal("10.00"), "g", 1, 1),
            report.totals().protein());
        assertEquals(new BigDecimal("0.00"), report.totals().fat().amount());
        assertEquals("PARTIAL", report.totals().carbohydrate().status());
        assertEquals(1, reader.daily("bob", day).records().size());
        assertEquals("NO_RECORDS", reader.daily("alice", day.plusDays(1)).totals().energy().status());

        writer.confirm("alice", writer.preview("alice", requestWithDate(second, day.minusDays(2))).operationId());
        assertEquals(new MealRecords.Total("MISSING", null, null, "g", 0, 1),
            reader.daily("alice", day.minusDays(2)).totals().protein());
    }

    private MealRecords.PreviewRequest requestWithDate(MealRecords.PreviewRequest request, LocalDate date) {
        return new MealRecords.PreviewRequest(request.foodId(), request.weightGrams(), date, request.mealType());
    }

    @Test void correctionPreservesSnapshotAndRejectsStaleConfirmations() throws Exception {
        var initial = records(now);
        var original = initial.confirm("alice", initial.preview("alice", request()).operationId());
        String url = "jdbc:h2:file:" + data.resolve("meals");
        var service = new MealRecords(url, new FoodService(java.util.List::of), Clock.fixed(now.plusSeconds(1), zone));
        var correction = new MealRecords.CorrectionRequest(1L, null, new BigDecimal("100"), null, null, null);
        assertEquals(404, assertThrows(ResponseStatusException.class,
            () -> service.correction("bob", original.recordId(), correction)).getStatusCode().value());
        var first = service.correction("alice", original.recordId(), correction);
        var stale = service.correction("alice", original.recordId(),
            new MealRecords.CorrectionRequest(1L, null, null, null, null, "旧预览"));
        assertEquals(new BigDecimal("260.00"), service.daily("alice", request().date()).totals().energy().amount());
        var applied = service.confirm("alice", first.operationId());
        assertEquals(2L, applied.version());
        assertEquals(original.recordId(), applied.recordId());
        assertEquals(new BigDecimal("130.00"), applied.details().nutrition().energy().amount());
        assertEquals(original.details().nutrition().source(), applied.details().nutrition().source());
        assertEquals(applied, service.confirm("alice", first.operationId()));
        assertEquals(original, service.confirm("alice", original.operationId()));
        assertEquals(409, assertThrows(ResponseStatusException.class,
            () -> service.confirm("alice", stale.operationId())).getStatusCode().value());
        assertEquals("PENDING", service.get("alice", stale.operationId()).status());
        assertEquals(409, assertThrows(ResponseStatusException.class,
            () -> service.correction("alice", original.recordId(), correction)).getStatusCode().value());

        var moved = service.correction("alice", original.recordId(), new MealRecords.CorrectionRequest(2L, null,
            null, request().date().minusDays(1), MealRecords.MealType.DINNER, "补充备注"));
        service.confirm("alice", moved.operationId());
        assertTrue(service.daily("alice", request().date()).records().isEmpty());
        var day = service.daily("alice", request().date().minusDays(1));
        assertEquals(1, day.records().size());
        assertEquals(3L, day.records().getFirst().version());
        assertEquals("补充备注", day.records().getFirst().details().note());
        assertEquals(applied.details().nutrition(), day.records().getFirst().details().nutrition());
        assertEquals(applied, service.confirm("alice", first.operationId()));
        try (var connection = java.sql.DriverManager.getConnection(url, "sa", "");
             var statement = connection.createStatement();
             var audit = statement.executeQuery("""
                 SELECT operation_id, owner_name, record_id, event_type, record_version
                 FROM meal_audit ORDER BY record_version
                 """)) {
            for (var event : java.util.List.of(original, applied, service.get("alice", moved.operationId()))) {
                assertTrue(audit.next());
                assertEquals(event.operationId().toString(), audit.getString("operation_id"));
                assertEquals("alice", audit.getString("owner_name"));
                assertEquals(original.recordId().toString(), audit.getString("record_id"));
                assertEquals(event.version() == 1L ? "MEAL_CREATED" : "MEAL_CORRECTED", audit.getString("event_type"));
                assertEquals(event.version(), audit.getLong("record_version"));
            }
            assertFalse(audit.next());
        }

    }

    @Test void legacyRowsCanBeEditedWithoutInventingPer100gValues() throws Exception {
        var foods = new FoodService(new JsonFoodCatalog());
        String url = "jdbc:h2:file:" + data.resolve("legacy");
        var id = java.util.UUID.randomUUID();
        var json = tools.jackson.databind.json.JsonMapper.builder().build();
        var payload = json.writeValueAsString(java.util.Map.of("date", request().date(),
            "mealType", request().mealType(), "nutrition", foods.calculate(168935L, new BigDecimal("200"))));
        try (var connection = java.sql.DriverManager.getConnection(url, "sa", "");
             var ddl = connection.createStatement()) {
            ddl.execute("""
                CREATE TABLE meal_operation (
                    operation_id VARCHAR(36) PRIMARY KEY, owner_name VARCHAR(255) NOT NULL,
                    expires_at BIGINT NOT NULL, confirmed_at BIGINT, details CLOB NOT NULL
                )
                """);
            try (var insert = connection.prepareStatement("INSERT INTO meal_operation VALUES (?, ?, ?, ?, ?)")) {
                insert.setString(1, id.toString());
                insert.setString(2, "alice");
                insert.setLong(3, now.plusSeconds(600).toEpochMilli());
                insert.setLong(4, now.toEpochMilli());
                insert.setString(5, payload);
                insert.executeUpdate();
            }
        }
        var service = new MealRecords(url, foods, Clock.fixed(now, zone));
        assertEquals(1L, service.daily("alice", request().date()).records().getFirst().version());
        assertEquals(422, assertThrows(ResponseStatusException.class, () -> service.correction("alice", id,
            new MealRecords.CorrectionRequest(1L, null, BigDecimal.TEN, null, null, null))).getStatusCode().value());
        var note = service.correction("alice", id,
            new MealRecords.CorrectionRequest(1L, null, null, null, null, "旧记录备注"));
        assertNull(note.details().per100g());
        assertEquals("旧记录备注", service.confirm("alice", note.operationId()).details().note());
        var replacement = service.correction("alice", id,
            new MealRecords.CorrectionRequest(2L, 171287L, new BigDecimal("100"), null, null, null));
        assertNotNull(replacement.details().per100g());
        assertEquals(171287L, service.confirm("alice", replacement.operationId()).details().nutrition().foodId());
    }
}
