package com.nutrilog;

import com.nutrilog.auth.*;
import com.nutrilog.chat.*;
import com.nutrilog.agent.FoodAgentTools;
import com.nutrilog.food.FoodService;
import com.nutrilog.food.JsonFoodCatalog;
import com.nutrilog.meal.MealController;
import com.nutrilog.meal.MealRecords;
import java.nio.file.Path;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.env.MapPropertySource;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.*;
import java.util.List;
import com.nutrilog.session.*;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.*;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.mock.web.*;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.junit.jupiter.api.Assertions.*;

class SessionSecurityTest {
    @TempDir Path data;
    @Configuration @EnableWebSecurity @EnableWebMvc
    @Import({SecurityConfiguration.class,AuthController.class,SessionDirectory.class,SessionController.class,SessionErrorHandler.class,SessionChatController.class,ChatService.class,SpringAiChatGateway.class,ChatErrorHandler.class,ChatTraceConfiguration.class,MealController.class,MealRecords.class})
    static class Config {
        @Bean FoodService foods() { return new FoodService(new JsonFoodCatalog()); }
        @Bean FoodAgentTools foodTools(FoodService foods) { return new FoodAgentTools(foods); }
        @Bean ChatModel model() {
            return prompt -> {
                var messages = prompt.getInstructions();
                if (messages.getLast() instanceof ToolResponseMessage) {
                    if (messages.get(messages.size() - 3).getText().equals("搜索后超时"))
                        throw new IllegalStateException(new java.net.SocketTimeoutException());
                    return new ChatResponse(List.of(new Generation(
                        AssistantMessage.builder().content("请确认食品").build())));
                }
                var input = messages.getLast().getText();
                if (messages.getFirst().getText().startsWith("你只解析当前消息")) {
                    String result = switch (input) {
                        case "中午那份米饭记一下，150克" ->
                            "{\"action\":\"START\",\"food\":\"米饭\",\"weightGrams\":150,\"date\":\"2026-11-06\",\"mealType\":\"LUNCH\"}";
                        case "熟的" -> "{\"action\":\"SELECT\",\"option\":2}";
                        case "改成200克" -> "{\"action\":\"UPDATE\",\"weightGrams\":200}";
                        case "这份熟米饭多少热量？" -> "{\"action\":\"QUERY\"}";
                        case "取消" -> "{\"action\":\"CANCEL\"}";
                        case "模拟语义超时" -> throw new IllegalStateException(new java.net.SocketTimeoutException());
                        default -> "无效 JSON";
                    };
                    return new ChatResponse(List.of(new Generation(AssistantMessage.builder().content(result).build())));
                }
                if (messages.getFirst().getText().contains("仅返回 JSON 对象")) {
                    String json = switch (input) {
                        case "帮我记今天午饭，熟米饭二百克" -> "{\"weightGrams\":200}";
                        case "一百克" -> "{\"weightGrams\":-100}";
                        case "三百克" -> "无效 JSON";
                        case "四百克" -> throw new IllegalStateException(new java.net.SocketTimeoutException());
                        default -> throw new AssertionError("意外调用重量提取");
                    };
                    return new ChatResponse(List.of(new Generation(
                        AssistantMessage.builder().content(json).build())));
                }
                assertFalse(input.startsWith("帮我记"), "记餐指令不能走问答模型");
                if (List.of("搜索米饭", "搜索后超时", "搜索不存在").contains(input)) {
                    String keyword = switch (input) {
                        case "搜索不存在" -> "不存在";
                        default -> "米饭";
                    };
                    String arguments = JsonMapper.builder().build().writeValueAsString(java.util.Map.of("keyword", keyword));
                    return new ChatResponse(List.of(new Generation(AssistantMessage.builder().content("")
                        .toolCalls(List.of(new AssistantMessage.ToolCall("search", "function", "searchFoods", arguments)))
                        .build())));
                }
                if (input.equals("模拟超时"))
                    throw new IllegalStateException(new java.net.SocketTimeoutException());
                String answer;
                if (input.equals("这份熟米饭多少热量？")) {
                    answer = "请提供重量";
                } else if (input.equals("确认熟米饭") || input.equals("更新重量") || input.equals("改成生米")) {
                    String system = messages.getFirst().getText();
                    if (input.equals("改成生米")) {
                        assertTrue(system.contains("食品编号：169756"));
                        assertTrue(system.contains("重量（克）：未确认"));
                    } else {
                        assertTrue(system.contains("食品编号：168935"));
                        assertTrue(system.contains(input.equals("更新重量") ? "重量（克）：250" : "重量（克）：200"));
                    }
                    answer = "已收到";
                } else if (input.equals("200克呢？")) {
                    assertEquals(4, messages.size());
                    assertEquals(MessageType.USER, messages.get(1).getMessageType());
                    assertEquals("查熟米饭", messages.get(1).getText());
                    assertEquals(MessageType.ASSISTANT, messages.get(2).getMessageType());
                    assertEquals("请提供重量", messages.get(2).getText());
                    answer = "熟米饭200克";
                } else {
                    assertEquals("查熟米饭", input);
                    assertEquals(2, messages.size());
                    answer = "请提供重量";
                }
                return new ChatResponse(List.of(new Generation(AssistantMessage.builder().content(answer).build())));
            };
        }
    }
    private MockHttpServletResponse send(MockMvc api, MockHttpSession session, String id, String input) throws Exception {
        return send(api, session, id, java.util.Map.of("message", input));
    }
    private MockHttpServletResponse send(MockMvc api, MockHttpSession session, String id, java.util.Map<String,?> body) throws Exception {
        return api.perform(post("/api/v1/sessions/"+id+"/messages").session(session)
            .header("X-CSRF-TOKEN",csrf(api,session)).contentType("application/json")
            .content(JsonMapper.builder().build().writeValueAsString(body)))
            .andReturn().getResponse();
    }
    private MockHttpSession login(MockMvc api, String user, String password) throws Exception {
        var csrf=api.perform(get("/api/v1/auth/csrf")).andReturn();
        var session=(MockHttpSession)csrf.getRequest().getSession(false);
        String token=JsonMapper.builder().build().readTree(csrf.getResponse().getContentAsString()).get("token").asString();
        String oldId=session.getId();
        var result=api.perform(post("/api/v1/auth/login").session(session)
            .header("X-CSRF-TOKEN",token).param("username",user).param("password",password)).andReturn();
        assertEquals(200,result.getResponse().getStatus());
        assertNotEquals(oldId,session.getId());
        return session;
    }
    private String csrf(MockMvc api, MockHttpSession session) throws Exception {
        var result=api.perform(get("/api/v1/auth/csrf").session(session)).andReturn();
        return JsonMapper.builder().build().readTree(result.getResponse().getContentAsString()).get("token").asString();
    }
    @Test void realFilterChainEnforcesLoginCsrfAndOwnership() throws Exception {
        try(var context=new AnnotationConfigWebApplicationContext()) {
            context.setServletContext(new MockServletContext());
            context.getEnvironment().setActiveProfiles("demo-auth");
            context.register(Config.class); context.refresh();
            var api=MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain",Filter.class)).build();
            assertEquals(401,api.perform(get("/api/v1/sessions")).andReturn().getResponse().getStatus());
            var alice=login(api,"alice","alice-demo-only"); var bob=login(api,"bob","bob-demo-only");
            assertEquals(403,api.perform(post("/api/v1/sessions").session(alice).contentType("application/json")
                .content("{\"title\":\"早餐\"}")).andReturn().getResponse().getStatus());
            var created=api.perform(post("/api/v1/sessions").session(alice).header("X-CSRF-TOKEN",csrf(api,alice))
                .contentType("application/json").content("{\"title\":\"早餐\",\"userId\":\"bob\"}")).andReturn().getResponse();
            assertEquals(200,created.getStatus());
            String id=JsonMapper.builder().build().readTree(created.getContentAsString()).get("sessionId").asString();
            assertEquals(200,api.perform(get("/api/v1/sessions/"+id).session(alice)).andReturn().getResponse().getStatus());
            assertEquals(403,api.perform(get("/api/v1/sessions/"+id).session(bob)).andReturn().getResponse().getStatus());
            var history = api.perform(get("/api/v1/sessions/"+id+"/history").session(alice))
                .andReturn().getResponse();
            assertEquals(200, history.getStatus());
            assertTrue(JsonMapper.builder().build().readTree(history.getContentAsString()).get("turns").isEmpty());
            assertEquals(403, api.perform(get("/api/v1/sessions/"+id+"/history").session(bob))
                .andReturn().getResponse().getStatus());
            assertEquals(403, send(api, bob, id, "越权请求").getStatus());
            assertEquals(200, send(api, alice, id, "查熟米饭").getStatus());
            var followup = send(api, alice, id, "200克呢？");
            assertEquals(200, followup.getStatus());
            var reply = JsonMapper.builder().build().readTree(followup.getContentAsByteArray());
            assertEquals("熟米饭200克", reply.get("answer").asString());
            assertEquals(followup.getHeader("X-Request-Id"), reply.get("requestId").asString());
            assertEquals(504, send(api, alice, id, "模拟超时").getStatus());
            var committed = api.perform(get("/api/v1/sessions/"+id+"/history").session(alice))
                .andReturn().getResponse();
            assertEquals(2, JsonMapper.builder().build().readTree(committed.getContentAsByteArray()).get("turns").size());
            assertEquals(400, send(api, alice, id, java.util.Map.of("message", "不应调用模型", "weightGrams", 200)).getStatus());
            assertEquals(404, send(api, alice, id, java.util.Map.of("message", "不应调用模型", "selectedFoodId", 99999)).getStatus());
            assertEquals(400, send(api, alice, id, java.util.Map.of("message", "不应调用模型", "selectedFoodId", 168935,
                "weightGrams", new java.math.BigDecimal("0.0001"))).getStatus());
            assertEquals(200, send(api, alice, id, java.util.Map.of("message", "确认熟米饭",
                "selectedFoodId", 168935, "weightGrams", 200)).getStatus());
            var directory = context.getBean(SessionDirectory.class);
            var sessionId = java.util.UUID.fromString(id);
            assertEquals("USER_CONFIRMED", directory.snapshot("alice", sessionId).state().weightBasis());
            assertEquals(200, send(api, alice, id, java.util.Map.of("message", "更新重量", "weightGrams", 250)).getStatus());
            var beforeTimeout = directory.snapshot("alice", sessionId);
            assertEquals(504, send(api, alice, id, java.util.Map.of("message", "模拟超时", "selectedFoodId", 169756)).getStatus());
            assertEquals(beforeTimeout, directory.snapshot("alice", sessionId));
            assertEquals(200, send(api, alice, id, java.util.Map.of("message", "改成生米", "selectedFoodId", 169756)).getStatus());
            var changed = directory.snapshot("alice", sessionId).state();
            assertEquals(169756L, changed.selectedFoodId());
            assertNull(changed.weightGrams());
            assertNull(changed.weightBasis());
            var beforeSearchFailure = directory.snapshot("alice", sessionId);
            assertEquals(504, send(api, alice, id, "搜索后超时").getStatus());
            assertEquals(beforeSearchFailure, directory.snapshot("alice", sessionId));
            assertEquals(200, send(api, alice, id, "搜索米饭").getStatus());
            var candidates = directory.snapshot("alice", sessionId).state();
            assertEquals(java.util.Set.of(169756L, 168935L), java.util.Set.copyOf(candidates.candidateFoodIds()));
            assertNull(candidates.selectedFoodId());
            assertNull(candidates.weightGrams());
            assertEquals(200, send(api, alice, id, "搜索不存在").getStatus());
            assertTrue(directory.snapshot("alice", sessionId).state().candidateFoodIds().isEmpty());
            assertEquals(200, send(api, alice, id, "搜索米饭").getStatus());
            assertEquals(200, send(api, alice, id, java.util.Map.of("message", "确认熟米饭",
                "selectedFoodId", 168935, "weightGrams", 200)).getStatus());
            var confirmed = directory.snapshot("alice", sessionId).state();
            assertEquals(168935L, confirmed.selectedFoodId());
            assertTrue(confirmed.candidateFoodIds().isEmpty());
            assertEquals(403,api.perform(delete("/api/v1/sessions/"+id).session(bob)
                .header("X-CSRF-TOKEN",csrf(api,bob))).andReturn().getResponse().getStatus());
            assertEquals(200,api.perform(post("/api/v1/auth/logout").session(alice)
                .header("X-CSRF-TOKEN",csrf(api,alice))).andReturn().getResponse().getStatus());
            assertTrue(alice.isInvalid());
            assertEquals(401,api.perform(get("/api/v1/auth/me")).andReturn().getResponse().getStatus());
        }
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void continuesNaturalLanguageDraftAcrossHttpRequests(CapturedOutput output) throws Exception {
        try (var context = new AnnotationConfigWebApplicationContext()) {
            context.setServletContext(new MockServletContext());
            context.getEnvironment().setActiveProfiles("demo-auth", "local-db");
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test",
                java.util.Map.of("nutrilog.session.jdbc-url", "jdbc:h2:file:" + data.resolve("draft-preview"))));
            context.register(Config.class);
            context.refresh();
            var api = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
            var alice = login(api, "alice", "alice-demo-only");
            var directory = context.getBean(SessionDirectory.class);
            var sessionId = directory.create("alice", "午餐").sessionId();
            String id = sessionId.toString();

            assertEquals(200, send(api, alice, id, "帮我记今天午饭，熟米饭").getStatus());
            var originalDraft = directory.snapshot("alice", sessionId).state().mealDraft();
            assertEquals("熟米饭", originalDraft.foodKeyword());
            assertNull(originalDraft.weightGrams());

            assertEquals(200, send(api, alice, id, "不知道").getStatus());
            assertEquals(originalDraft, directory.snapshot("alice", sessionId).state().mealDraft());
            var direct = send(api, alice, id, "200 克");
            assertEquals(200, direct.getStatus());
            assertWeightTrace(output, direct, 0, "WEIGHT_READY");
            var updatedDraft = directory.snapshot("alice", sessionId).state().mealDraft();
            assertEquals(new java.math.BigDecimal("200"), updatedDraft.weightGrams());
            assertEquals(originalDraft.foodKeyword(), updatedDraft.foodKeyword());
            assertEquals(originalDraft.date(), updatedDraft.date());
            assertEquals(originalDraft.mealType(), updatedDraft.mealType());

            assertEquals(200, send(api, alice, id, "帮我记今天午饭，米饭 200 克").getStatus());
            var ambiguous = directory.snapshot("alice", sessionId).state().mealDraft();
            assertEquals(java.util.List.of(169756L, 168935L), ambiguous.candidateFoodIds());
            var invalid = send(api, alice, id, "3");
            assertEquals(200, invalid.getStatus());
            assertTrue(JsonMapper.builder().build().readTree(invalid.getContentAsByteArray())
                .get("answer").asString().contains("选项无效"));
            assertEquals(ambiguous, directory.snapshot("alice", sessionId).state().mealDraft());
            var response = send(api, alice, id, "2");
            assertEquals(200, response.getStatus());
            var json = JsonMapper.builder().build();
            var preview = json.readTree(response.getContentAsByteArray()).get("preview");
            assertEquals("PENDING", preview.get("status").asString());
            assertTrue(preview.get("recordId").isNull());
            var selected = directory.snapshot("alice", sessionId).state().mealDraft();
            assertEquals(168935L, selected.selectedFoodId());
            assertEquals(ambiguous.weightGrams(), selected.weightGrams());
            assertEquals(selected.operationId().toString(), preview.get("operationId").asString());
            var retry = send(api, alice, id, "查看预览");
            assertEquals(200, retry.getStatus());
            assertEquals(preview, json.readTree(retry.getContentAsByteArray()).get("preview"));

            var extracted = send(api, alice, id, "帮我记今天午饭，熟米饭二百克");
            assertEquals(200, extracted.getStatus());
            assertWeightTrace(output, extracted, 1, "MODEL_FALLBACK", "PARSED", "WEIGHT_READY");
            assertEquals("PENDING", json.readTree(extracted.getContentAsByteArray())
                .get("preview").get("status").asString());
            assertEquals(new java.math.BigDecimal("200"), directory.snapshot("alice", sessionId)
                .state().mealDraft().weightGrams());

            assertEquals(200, send(api, alice, id, "帮我记今天午饭，熟米饭").getStatus());
            var waiting = directory.snapshot("alice", sessionId).state().mealDraft();
            for (String message : List.of("一百克", "三百克", "四百克")) {
                var invalidWeight = send(api, alice, id, message);
                assertEquals(200, invalidWeight.getStatus());
                assertTrue(json.readTree(invalidWeight.getContentAsByteArray())
                    .get("answer").asString().contains("请补充"));
                assertEquals(waiting, directory.snapshot("alice", sessionId).state().mealDraft());
                if (message.equals("四百克")) {
                    assertWeightTrace(output, invalidWeight, 1, "MODEL_FALLBACK", "MODEL_TIMEOUT", "ASK_WEIGHT");
                }
            }
        }
    }

    private void assertWeightTrace(CapturedOutput output, MockHttpServletResponse response,
                                   int modelCalls, String... expectedStatuses) {
        String requestId = response.getHeader("X-Request-Id");
        assertNotNull(requestId);
        var trace = output.getAll().lines().filter(line -> line.contains("requestId=" + requestId + " ")).toList();
        var statuses = trace.stream()
            .filter(line -> line.contains("event=meal_step") && line.contains("stage=weight_"))
            .map(line -> line.substring(line.lastIndexOf("status=") + "status=".length()))
            .toList();
        assertEquals(List.of(expectedStatuses), statuses, "重量处理轨迹 " + requestId);
        assertTrue(trace.stream().anyMatch(line -> line.contains("event=request_finished")
            && line.contains("httpStatus=200") && line.endsWith("modelCalls=" + modelCalls + " toolCalls=0")),
            "缺少预期调用次数 " + trace);
    }

    @Test void createsMealPreviewOnlyFromOwnedConfirmedSessionState() throws Exception {
        try (var context = new AnnotationConfigWebApplicationContext()) {
            context.setServletContext(new MockServletContext());
            context.getEnvironment().setActiveProfiles("demo-auth", "local-db");
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test",
                java.util.Map.of("nutrilog.session.jdbc-url", "jdbc:h2:file:" + data.resolve("meals"))));
            context.register(Config.class);
            context.refresh();
            var api = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
            var alice = login(api, "alice", "alice-demo-only");
            var bob = login(api, "bob", "bob-demo-only");
            var directory = context.getBean(SessionDirectory.class);
            String id = directory.create("alice", "午餐").sessionId().toString();
            String body = """
                    {"sessionId":"%s","date":"2026-11-06","mealType":"LUNCH","foodId":169756,"weightGrams":1}
                    """.formatted(id);
            assertEquals(403, api.perform(post("/api/v1/meals/previews/from-session").session(alice)
                .contentType("application/json").content(body)).andReturn().getResponse().getStatus());
            assertEquals(403, sessionMealPreview(api, bob, body).getStatus());

            assertEquals(200, send(api, alice, id, "查熟米饭").getStatus());
            assertEquals(200, send(api, alice, id, "200克呢？").getStatus());
            assertEquals(400, sessionMealPreview(api, alice, body).getStatus());

            assertEquals(200, send(api, alice, id, java.util.Map.of("message", "确认熟米饭",
                "selectedFoodId", 168935, "weightGrams", 200)).getStatus());
            var response = sessionMealPreview(api, alice, body);
            assertEquals(201, response.getStatus(), response.getContentAsString());
            var json = JsonMapper.builder().build();
            var preview = json.readTree(response.getContentAsByteArray());
            assertEquals("PENDING", preview.get("status").asString());
            assertTrue(preview.get("recordId").isNull());
            var nutrition = preview.get("details").get("nutrition");
            assertEquals(168935, nutrition.get("foodId").asInt());
            assertEquals(260, nutrition.get("energy").get("amount").asInt());

            var records = context.getBean(MealRecords.class);
            var day = java.time.LocalDate.parse("2026-11-06");
            assertTrue(records.daily("alice", day).records().isEmpty());
            assertEquals(200, send(api, alice, id, java.util.Map.of("message", "更新重量", "weightGrams", 250)).getStatus());
            String operation = preview.get("operationId").asString();
            String operationPath = "/api/v1/meals/previews/" + operation;
            var confirmed = api.perform(post(operationPath + "/confirm").session(alice)
                .header("X-CSRF-TOKEN", csrf(api, alice))).andReturn().getResponse();
            assertEquals(200, confirmed.getStatus());
            var lookedUp = api.perform(get(operationPath).session(alice)).andReturn().getResponse();
            assertEquals(200, lookedUp.getStatus());
            assertEquals(json.readTree(confirmed.getContentAsByteArray()),
                json.readTree(lookedUp.getContentAsByteArray()));
            String confirmRequestId = confirmed.getHeader("X-Request-Id");
            String lookupRequestId = lookedUp.getHeader("X-Request-Id");
            assertNotNull(confirmRequestId);
            assertNotNull(lookupRequestId);
            assertNotEquals(confirmRequestId, lookupRequestId);
            assertEquals(new java.math.BigDecimal("260.00"),
                records.daily("alice", day).records().getFirst().details().nutrition().energy().amount());
        }
    }

    @Test void semanticWorkflowKeepsDraftAndRevokesSupersededPreviews() throws Exception {
        String url = "jdbc:h2:file:" + data.resolve("semantic");
        String sessionId;
        try (var context = semanticContext(url)) {
            var api = securityMvc(context);
            var alice = login(api, "alice", "alice-demo-only");
            var directory = context.getBean(SessionDirectory.class);
            sessionId = directory.create("alice", "午餐").sessionId().toString();
            assertEquals(200, send(api, alice, sessionId, "中午那份米饭记一下，150克").getStatus());
        }
        try (var context = semanticContext(url)) {
            var api = securityMvc(context);
            var alice = login(api, "alice", "alice-demo-only");
            var directory = context.getBean(SessionDirectory.class);
            var id = java.util.UUID.fromString(sessionId);
            var waiting = directory.snapshot("alice", id).state().mealDraft();
            assertEquals(List.of(169756L, 168935L), waiting.candidateFoodIds());
            for (String message : List.of("这份熟米饭多少热量？", "模拟语义超时", "无法解析")) {
                assertEquals(200, send(api, alice, sessionId, message).getStatus());
                assertEquals(waiting, directory.snapshot("alice", id).state().mealDraft());
            }
            var json = JsonMapper.builder().build();
            var first = json.readTree(send(api, alice, sessionId, "熟的").getContentAsByteArray()).get("preview");
            var second = json.readTree(send(api, alice, sessionId, "改成200克").getContentAsByteArray()).get("preview");
            String oldId = first.get("operationId").asString();
            String newId = second.get("operationId").asString();
            assertNotEquals(oldId, newId);

            var records = context.getBean(MealRecords.class);
            var date = java.time.LocalDate.of(2026, 11, 6);
            assertEquals("REVOKED", records.get("alice", java.util.UUID.fromString(oldId)).status());
            assertTrue(records.daily("alice", date).records().isEmpty());
            assertEquals(410, api.perform(post("/api/v1/meals/previews/" + oldId + "/confirm").session(alice)
                .header("X-CSRF-TOKEN", csrf(api, alice))).andReturn().getResponse().getStatus());
            for (int attempt = 0; attempt < 2; attempt++) {
                assertEquals(200, api.perform(post("/api/v1/meals/previews/" + newId + "/confirm").session(alice)
                    .header("X-CSRF-TOKEN", csrf(api, alice))).andReturn().getResponse().getStatus());
            }
            var daily = records.daily("alice", date).records();
            assertEquals(1, daily.size());
            assertEquals(0, new java.math.BigDecimal("200").compareTo(
                daily.getFirst().details().nutrition().weightGrams()));

            var another = directory.create("alice", "取消测试").sessionId().toString();
            assertEquals(200, send(api, alice, another, "中午那份米饭记一下，150克").getStatus());
            var pending = json.readTree(send(api, alice, another, "熟的").getContentAsByteArray()).get("preview");
            assertEquals(200, send(api, alice, another, "取消").getStatus());
            assertEquals("REVOKED", records.get("alice",
                java.util.UUID.fromString(pending.get("operationId").asString())).status());
            assertNull(directory.snapshot("alice", java.util.UUID.fromString(another)).state().mealDraft());
        }
    }

    private AnnotationConfigWebApplicationContext semanticContext(String url) {
        var context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.getEnvironment().setActiveProfiles("demo-auth", "local-db");
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("semantic-test", java.util.Map.of(
            "nutrilog.session.jdbc-url", url, "nutrilog.meal.semantic-routing", "true")));
        context.register(Config.class);
        context.refresh();
        return context;
    }

    private MockMvc securityMvc(AnnotationConfigWebApplicationContext context) {
        return MockMvcBuilders.webAppContextSetup(context)
            .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
    }

    private MockHttpServletResponse sessionMealPreview(MockMvc api, MockHttpSession session, String body)
        throws Exception {
        return api.perform(post("/api/v1/meals/previews/from-session").session(session)
            .header("X-CSRF-TOKEN", csrf(api, session)).contentType("application/json").content(body))
            .andReturn().getResponse();
    }
}
