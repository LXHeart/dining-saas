package com.dining.saas.module.platform.wxcomponent.controller;

import com.dining.saas.common.GlobalExceptionHandler;
import com.dining.saas.module.platform.wxcomponent.service.WxComponentNotifyService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Exercise MVC binding with the real global advice: callback failures must remain plain HTTP errors. */
class WxComponentNotifyControllerTest {
    private static final String XML = "<xml><Encrypt>encrypted</Encrypt></xml>";
    private RecordingService service;
    private MockMvc mvc;

    /** Binding-only double; the real crypto and persistence are covered by WxComponentNotifyTest. */
    private static final class RecordingService extends WxComponentNotifyService {
        EventResult response;
        List<String> encrypted, authorization;
        RecordingService() { super(null, null, null); }
        @Override public EventResult handleEncryptedEvent(String signature, String timestamp, String nonce, String body) {
            encrypted = Arrays.asList(signature, timestamp, nonce, body); return response;
        }
        @Override public EventResult handleAuthCallback(String code, String expiresIn) {
            authorization = Arrays.asList(code, expiresIn); return response;
        }
    }

    @BeforeEach void setup() {
        service = new RecordingService();
        mvc = MockMvcBuilders.standaloneSetup(new WxComponentNotifyController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    static Stream<org.junit.jupiter.params.provider.Arguments> missingParameters() {
        return Stream.of("/wx/component/notify", "/wx/auth/callback").flatMap(path ->
                Stream.of("msg_signature", "timestamp", "nonce").map(missing ->
                        org.junit.jupiter.params.provider.Arguments.of(path, missing)));
    }

    @ParameterizedTest @MethodSource("missingParameters")
    void missingSignatureElementReachesTheExisting401Handler(String path, String missing) throws Exception {
        service.response = new WxComponentNotifyService.EventResult(401, "fail: invalid signature");
        var request = post(path).contentType(MediaType.APPLICATION_XML).content(XML);
        for (String parameter : new String[]{"msg_signature", "timestamp", "nonce"})
            if (!parameter.equals(missing)) request.param(parameter, parameter + "-value");
        mvc.perform(request).andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN))
                .andExpect(content().string("fail: invalid signature"));
        assertEquals(Arrays.asList(missing.equals("msg_signature") ? null : "msg_signature-value",
                missing.equals("timestamp") ? null : "timestamp-value",
                missing.equals("nonce") ? null : "nonce-value", XML), service.encrypted);
    }

    @ParameterizedTest @ValueSource(strings={"/wx/component/notify", "/wx/auth/callback"})
    void absentBodyReachesTheExisting400Handler(String path) throws Exception {
        service.response = new WxComponentNotifyService.EventResult(400, "fail: missing Encrypt");
        mvc.perform(post(path).param("msg_signature", "signature").param("timestamp", "timestamp")
                        .param("nonce", "nonce").contentType(MediaType.APPLICATION_XML))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN))
                .andExpect(content().string("fail: missing Encrypt"));
        assertEquals(Arrays.asList("signature", "timestamp", "nonce", null), service.encrypted);
    }

    @ParameterizedTest @ValueSource(strings={"/wx/component/notify", "/wx/auth/callback"})
    void completeEventKeepsTheSuccessContract(String path) throws Exception {
        service.response = new WxComponentNotifyService.EventResult(200, "success");
        mvc.perform(post(path).param("msg_signature", "signature").param("timestamp", "timestamp")
                        .param("nonce", "nonce").contentType(MediaType.APPLICATION_XML).content(XML))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN))
                .andExpect(content().string("success"));
        assertEquals(Arrays.asList("signature", "timestamp", "nonce", XML), service.encrypted);
    }

    @Test void missingAuthorizationCodeKeepsTheExisting400Text() throws Exception {
        service.response = new WxComponentNotifyService.EventResult(400, "missing auth_code");
        mvc.perform(get("/wx/auth/callback")).andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN))
                .andExpect(content().string("missing auth_code"));
        assertEquals(Arrays.asList(null, null), service.authorization);
    }
}
