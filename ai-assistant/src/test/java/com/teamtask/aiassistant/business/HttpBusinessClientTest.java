package com.teamtask.aiassistant.business;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.teamtask.aiassistant.business.BusinessPorts.CommitResult;
import com.teamtask.aiassistant.config.AiProperties;
import com.teamtask.aiassistant.error.AiErrorCode;
import com.teamtask.aiassistant.error.AiException;
import com.teamtask.aiassistant.security.DelegationToken;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class HttpBusinessClientTest {

    private WireMockServer wireMock;
    private HttpBusinessClient client;
    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    void start() {
        wireMock = new WireMockServer(0);
        wireMock.start();
        AiProperties properties = new AiProperties();
        properties.getBusiness().setMode("http");
        properties.getBusiness().setBaseUrl(wireMock.baseUrl());
        client = new HttpBusinessClient(properties, mapper);
    }

    @AfterEach
    void stop() {
        wireMock.stop();
    }

    @Test
    void readsTaskSearchAndDayActivityWithDelegationToken() {
        wireMock.stubFor(get(urlEqualTo("/api/v1/tasks/1001")).willReturn(json(200,
                "{\"id\":\"1001\",\"title\":\"实现日报导出 Excel\",\"description\":\"支持按部门和日期范围导出日报\"}")));
        wireMock.stubFor(get(urlPathEqualTo("/api/v1/tasks")).willReturn(json(200,
                "{\"items\":[{\"id\":\"1001\",\"status\":\"IN_PROGRESS\"}],\"total\":1}")));
        wireMock.stubFor(get(urlEqualTo("/api/v1/me/day-activity?date=2026-12-18")).willReturn(json(200,
                "{\"date\":\"2026-12-18\",\"activities\":[{\"ref\":\"A1\"}]}")));

        assertEquals("实现日报导出 Excel", client.getTask(token(), 1001L, null).path("title").asText());
        assertEquals(1, client.searchTasks(token(), mapper.createObjectNode().put("status", "IN_PROGRESS"), null)
                .path("items").size());
        assertEquals("A1", client.dayActivity(token(), LocalDate.parse("2026-12-18"), null)
                .path("activities").get(0).path("ref").asText());

        wireMock.verify(getRequestedFor(urlEqualTo("/api/v1/tasks/1001"))
                .withHeader("Authorization", equalTo("Bearer delegated-token"))
                .withHeader("X-Trace-Id", equalTo("trace-1")));
        wireMock.verify(getRequestedFor(urlPathEqualTo("/api/v1/tasks"))
                .withQueryParam("status", equalTo("IN_PROGRESS")));
    }

    @Test
    void missingOrInvisibleTaskIsNullAndForbiddenKeepsContractCodes() {
        wireMock.stubFor(get(urlEqualTo("/api/v1/tasks/9")).willReturn(json(404, "{\"code\":\"NOT_FOUND\"}")));
        wireMock.stubFor(get(urlEqualTo("/api/v1/tasks/8")).willReturn(json(403,
                "{\"code\":\"FORBIDDEN_SCOPE\",\"message\":\"你没有查看该范围数据的权限\"}")));
        wireMock.stubFor(get(urlEqualTo("/api/v1/me/day-activity?date=2026-12-18")).willReturn(json(403,
                "{\"code\":\"PERSONAL_ACCESS_REQUIRED\",\"message\":\"需要个人查看授权\"}")));

        assertNull(client.getTask(token(), 9L, null));
        AiException forbidden = assertThrows(AiException.class, () -> client.getTask(token(), 8L, null));
        assertEquals(AiErrorCode.FORBIDDEN_SCOPE, forbidden.code());
        AiException personal = assertThrows(AiException.class,
                () -> client.dayActivity(token(), LocalDate.parse("2026-12-18"), null));
        assertEquals(AiErrorCode.PERSONAL_ACCESS_REQUIRED, personal.code());
    }

    @Test
    void missingDayActivityIsReportedClearly() {
        wireMock.stubFor(get(urlEqualTo("/api/v1/me/day-activity?date=2026-12-18"))
                .willReturn(json(404, "{\"code\":\"NOT_FOUND\",\"message\":\"接口不存在\"}")));
        AiException error = assertThrows(AiException.class,
                () -> client.dayActivity(token(), LocalDate.parse("2026-12-18"), null));
        assertEquals(AiErrorCode.UPSTREAM_UNAVAILABLE, error.code());
        assertTrue(error.getMessage().contains("当日活动"));
    }

    @Test
    void writesFollowContractPathsAndIdempotencyKeys() {
        wireMock.stubFor(post(urlEqualTo("/api/v1/tasks/1001/subtasks:batch")).willReturn(json(200, "{\"ids\":[11,12]}")));
        wireMock.stubFor(put(urlEqualTo("/api/v1/reports/2026-12-18/draft")).willReturn(json(200, "{\"id\":\"88\"}")));
        wireMock.stubFor(post(urlEqualTo("/api/v1/tasks:batch-close")).willReturn(json(200, "{\"ids\":[11,12]}")));

        ArrayNode subtasks = mapper.createArrayNode();
        subtasks.addObject().put("title", "接口设计");
        CommitResult created = client.createSubtasks(token(), 1001L, subtasks, "draft:7:v1", "trace-1", 7L);
        CommitResult saved = client.saveDailyDraft(token(), LocalDate.parse("2026-12-18"),
                mapper.createObjectNode().put("summary", "完成导出"), "draft:8:v1", "trace-1", 8L);
        CommitResult closed = client.closeTasks(token(), List.of(11L, 12L), "draft:7:undo", "trace-1");

        assertTrue(created.ok());
        assertEquals(List.of(11L, 12L), created.ids());
        assertTrue(saved.ok());
        assertEquals(List.of(88L), saved.ids());
        assertTrue(closed.ok());

        wireMock.verify(postRequestedFor(urlEqualTo("/api/v1/tasks/1001/subtasks:batch"))
                .withHeader("Idempotency-Key", equalTo("draft:7:v1"))
                .withRequestBody(com.github.tomakehurst.wiremock.client.WireMock.containing("\"source\":\"AI_SPLIT\"")));
        wireMock.verify(putRequestedFor(urlEqualTo("/api/v1/reports/2026-12-18/draft"))
                .withHeader("Idempotency-Key", equalTo("draft:8:v1"))
                .withRequestBody(com.github.tomakehurst.wiremock.client.WireMock.containing("\"source\":\"AI_DRAFT\"")));
        wireMock.verify(postRequestedFor(urlEqualTo("/api/v1/tasks:batch-close"))
                .withHeader("Idempotency-Key", equalTo("draft:7:undo"))
                .withRequestBody(com.github.tomakehurst.wiremock.client.WireMock.containing("\"close_reason\":\"CANCELLED\"")));
    }

    @Test
    void writeFailuresStayOnTheContractAndDoNotInventSuccess() {
        wireMock.stubFor(post(urlEqualTo("/api/v1/tasks/1001/subtasks:batch"))
                .willReturn(json(404, "{\"code\":\"NOT_FOUND\",\"message\":\"批量建子任务接口尚未就绪\"}")));
        wireMock.stubFor(put(urlEqualTo("/api/v1/reports/2026-12-18/draft"))
                .willReturn(json(409, "{\"code\":\"CONFLICT\",\"message\":\"当天日报已提交\"}")));
        wireMock.stubFor(post(urlEqualTo("/api/v1/tasks:batch-close"))
                .willReturn(json(422, "{\"code\":\"CONFLICT\",\"message\":\"已完成的任务不能关闭\"}")));

        CommitResult missing = client.createSubtasks(token(), 1001L, mapper.createArrayNode(), "draft:7:v1", "t", 7L);
        CommitResult conflict = client.saveDailyDraft(token(), LocalDate.parse("2026-12-18"),
                mapper.createObjectNode(), "draft:8:v1", "t", 8L);
        CommitResult closed = client.closeTasks(token(), List.of(11L), "draft:7:undo", "t");

        assertFalse(missing.ok());
        assertTrue(missing.message().contains("批量建子任务"));
        assertFalse(conflict.ok());
        assertTrue(conflict.message().contains("当天日报已提交"));
        assertFalse(closed.ok());
        assertTrue(closed.message().contains("已完成的任务不能关闭"));
    }

    private static com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder json(int status, String body) {
        return aResponse().withStatus(status).withHeader("Content-Type", "application/json").withBody(body);
    }

    private static DelegationToken token() {
        return new DelegationToken(1, 42, "trace-1", Set.of("task:read"), Instant.now().plusSeconds(60), "delegated-token");
    }
}
