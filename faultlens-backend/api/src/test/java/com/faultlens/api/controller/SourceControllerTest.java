package com.faultlens.api.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import tools.jackson.databind.ObjectMapper;
import com.faultlens.api.exception.GlobalExceptionHandler;
import com.faultlens.api.mapper.ApiDtoMapper;
import com.faultlens.api.security.RateLimitExceededException;
import com.faultlens.api.security.SourceTestRateLimiter;
import com.faultlens.collector.adapter.ConnectionTestResult;
import com.faultlens.collector.dto.LogSourceCreateRequest;
import com.faultlens.collector.dto.LogSourceUpdateRequest;
import com.faultlens.collector.model.LogSource;
import com.faultlens.collector.service.CollectorOrchestrator;
import com.faultlens.collector.service.LogSourceService;
import com.faultlens.common.enums.LogSourceType;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class SourceControllerTest {
    private MockMvc mockMvc;
    private LogSourceService service;
    private CollectorOrchestrator orchestrator;
    private SourceTestRateLimiter testRateLimiter;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        service = mock(LogSourceService.class);
        orchestrator = mock(CollectorOrchestrator.class);
        testRateLimiter = mock(SourceTestRateLimiter.class);
        ApiDtoMapper mapper = new ApiDtoMapper();
        mockMvc = MockMvcBuilders.standaloneSetup(
                        new SourceController(service, mapper, orchestrator, testRateLimiter))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void statusReflectsWhetherTheCollectorIsReallyStreaming() throws Exception {
        // Regression: the UI showed "Bağlı" for every source, even one the collector refused.
        when(service.findAll()).thenReturn(List.of(
                source(1L, true), source(2L, true), source(3L, false)));
        when(orchestrator.isCollectedAnywhere(1L)).thenReturn(true); // by any instance (P08 leases)
        when(orchestrator.isCollectedAnywhere(2L)).thenReturn(false);

        mockMvc.perform(get("/api/v1/sources"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].status").value("CONNECTED"))
                .andExpect(jsonPath("$.data[1].status").value("WARNING"))
                .andExpect(jsonPath("$.data[2].status").value("DISCONNECTED"));
    }

    @Test
    void pushedSourceStatusTreatsEnabledHttpAsConnectedUnlessInError() throws Exception {
        when(service.findAll()).thenReturn(List.of(
                source(1L, LogSourceType.HTTP, true, null),
                source(2L, LogSourceType.HTTP, false, null),
                source(3L, LogSourceType.HTTP, true, "ERROR"),
                source(4L, LogSourceType.LOCAL_FILE, true, null)));
        when(orchestrator.isCollectedAnywhere(any())).thenReturn(false);

        mockMvc.perform(get("/api/v1/sources"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].status").value("CONNECTED"))
                .andExpect(jsonPath("$.data[1].status").value("DISCONNECTED"))
                .andExpect(jsonPath("$.data[2].status").value("WARNING"))
                .andExpect(jsonPath("$.data[3].status").value("WARNING"));
    }

    private static LogSource source(Long id, boolean enabled) {
        return source(id, LogSourceType.LOCAL_FILE, enabled, null);
    }

    private static LogSource source(Long id, LogSourceType type, boolean enabled, String status) {
        LogSource source = new LogSource();
        source.setId(id);
        source.setName("source-" + id);
        source.setType(type);
        source.setEnabled(enabled);
        source.setStatus(status);
        return source;
    }

    @Test
    void listReturnsAllLogSources() throws Exception {
        LogSource source = new LogSource();
        source.setId(1L);
        source.setName("App Server");
        source.setType(LogSourceType.SSH);
        source.setEnabled(true);

        when(service.findAll()).thenReturn(List.of(source));

        mockMvc.perform(get("/api/v1/sources"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data[0].id").value(1L))
                .andExpect(jsonPath("$.data[0].name").value("App Server"))
                .andExpect(jsonPath("$.data[0].type").value("SSH"));

        verify(service).findAll();
    }

    @Test
    void createReturns201CreatedAndSourceDto() throws Exception {
        LogSourceCreateRequest request = new LogSourceCreateRequest();
        request.setName("New Source");
        request.setType(LogSourceType.SSH);
        request.setConfig("{\"host\": \"localhost\"}");

        LogSource saved = new LogSource();
        saved.setId(2L);
        saved.setName("New Source");
        saved.setType(LogSourceType.SSH);
        saved.setEnabled(true);

        when(service.create(any(LogSourceCreateRequest.class))).thenReturn(saved);

        mockMvc.perform(post("/api/v1/sources")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.id").value(2L))
                .andExpect(jsonPath("$.data.name").value("New Source"));

        verify(service).create(any(LogSourceCreateRequest.class));
    }

    @Test
    void updateReturnsUpdatedSource() throws Exception {
        LogSourceUpdateRequest request = new LogSourceUpdateRequest();
        request.setName("Updated Source");
        request.setType(LogSourceType.SSH);

        LogSource updated = new LogSource();
        updated.setId(1L);
        updated.setName("Updated Source");
        updated.setType(LogSourceType.SSH);

        when(service.update(eq(1L), any(LogSourceUpdateRequest.class))).thenReturn(updated);

        mockMvc.perform(put("/api/v1/sources/1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("Updated Source"));

        verify(service).update(eq(1L), any(LogSourceUpdateRequest.class));
    }

    @Test
    void deleteReturns204NoContent() throws Exception {
        doNothing().when(service).delete(1L);

        mockMvc.perform(delete("/api/v1/sources/1"))
                .andExpect(status().isNoContent());

        verify(service).delete(1L);
    }

    @Test
    void testConnectionReturnsConnectedState() throws Exception {
        when(service.testConnectionDetailed(1L)).thenReturn(ConnectionTestResult.of(true));

        mockMvc.perform(post("/api/v1/sources/1/test"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.connected").value(true))
                .andExpect(jsonPath("$.data.host_key_fingerprint").doesNotExist());

        verify(service).testConnectionDetailed(1L);
    }

    @Test
    void testConnectionReturnsHostKeyFingerprintWhenUnverified() throws Exception {
        when(service.testConnectionDetailed(1L)).thenReturn(ConnectionTestResult.failed(
                "HOST_KEY_UNVERIFIED",
                "Server host key is not yet confirmed",
                "SHA256:47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU",
                "ssh-ed25519"));

        mockMvc.perform(post("/api/v1/sources/1/test"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.connected").value(false))
                .andExpect(jsonPath("$.data.host_key_fingerprint")
                        .value("SHA256:47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU"))
                .andExpect(jsonPath("$.data.host_key_type").value("ssh-ed25519"))
                .andExpect(jsonPath("$.data.error_code").value("HOST_KEY_UNVERIFIED"));
    }

    @Test
    void testConnectionAcceptsOptionalOverrideBody() throws Exception {
        LogSourceUpdateRequest override = LogSourceUpdateRequest.builder()
                .name("prod-ssh")
                .type(LogSourceType.SSH)
                .config("{\"host\":\"10.0.0.5\",\"username\":\"deploy\",\"password\":\"••••••••\"}")
                .enabled(true)
                .build();
        when(service.testConnectionDetailed(eq(1L), any(LogSourceUpdateRequest.class)))
                .thenReturn(ConnectionTestResult.connected(
                        "SHA256:47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU", "ssh-ed25519"));

        mockMvc.perform(post("/api/v1/sources/1/test")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(override)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.connected").value(true))
                .andExpect(jsonPath("$.data.host_key_type").value("ssh-ed25519"));

        verify(service).testConnectionDetailed(eq(1L), any(LogSourceUpdateRequest.class));
    }

    @Test
    void testConfigReturnsHostKeyMismatchDetails() throws Exception {
        LogSourceCreateRequest request = LogSourceCreateRequest.builder()
                .name("prod-ssh")
                .type(LogSourceType.SSH)
                .config("{\"host\":\"10.0.0.5\",\"username\":\"deploy\",\"password\":\"pw\",\"logFilePath\":\"/var/log/app.log\"}")
                .build();
        when(service.testConnectionDetailed(any(LogSourceCreateRequest.class)))
                .thenReturn(ConnectionTestResult.failed(
                        "HOST_KEY_MISMATCH",
                        "HOST_KEY_MISMATCH: mismatch",
                        "SHA256:47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU",
                        "ssh-ed25519"));

        mockMvc.perform(post("/api/v1/sources/test-config")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.connected").value(false))
                .andExpect(jsonPath("$.data.error_code").value("HOST_KEY_MISMATCH"))
                .andExpect(jsonPath("$.data.host_key_fingerprint")
                        .value("SHA256:47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU"))
                .andExpect(jsonPath("$.data.host_key_type").value("ssh-ed25519"));
    }

    @Test
    void testEndpointsReturn429WithRetryAfterWhenRateLimited() throws Exception {
        doThrow(new RateLimitExceededException(37L, "Too many connection test requests"))
                .when(testRateLimiter).checkLimit(any());

        mockMvc.perform(post("/api/v1/sources/1/test"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "37"))
                .andExpect(jsonPath("$.error.code").value("RATE_LIMITED"));

        LogSourceCreateRequest request = LogSourceCreateRequest.builder()
                .name("prod-ssh")
                .type(LogSourceType.SSH)
                .config("{\"host\":\"93.184.216.34\",\"username\":\"deploy\",\"password\":\"pw\",\"logFilePath\":\"/var/log/app.log\"}")
                .build();
        mockMvc.perform(post("/api/v1/sources/test-config")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "37"))
                .andExpect(jsonPath("$.error.code").value("RATE_LIMITED"));

        verifyNoInteractions(service);
    }

    @Test
    void enableReturnsEnabledSource() throws Exception {
        LogSource source = new LogSource();
        source.setId(1L);
        source.setEnabled(true);

        when(service.enable(1L)).thenReturn(source);

        mockMvc.perform(post("/api/v1/sources/1/enable"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(true));

        verify(service).enable(1L);
    }

    @Test
    void disableReturnsDisabledSource() throws Exception {
        LogSource source = new LogSource();
        source.setId(1L);
        source.setEnabled(false);

        when(service.disable(1L)).thenReturn(source);

        mockMvc.perform(post("/api/v1/sources/1/disable"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(false));

        verify(service).disable(1L);
    }
}
