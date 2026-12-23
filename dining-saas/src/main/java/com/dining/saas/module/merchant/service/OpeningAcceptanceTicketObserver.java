package com.dining.saas.module.merchant.service;

import com.dining.saas.module.platform.wxcomponent.gateway.StubWxComponentGateway;
import com.dining.saas.module.platform.wxcomponent.gateway.WxComponentGateway;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.regex.Pattern;

/** Read-only diagnostic for the launcher-owned private log of an active ACC-FULL process. */
@Component
@Profile("!prod")
@RequiredArgsConstructor
@Slf4j
public class OpeningAcceptanceTicketObserver {
    public static final String EVENT = "q22_acceptance_ticket_observe";
    private static final Pattern PROBE_ID = Pattern.compile("[0-9a-f]{32}");
    private static final Pattern SYNTHETIC_TICKET = Pattern.compile("q22-local-ticket-[0-9a-f]{64}");

    private final OpeningLocalProfileLoader loader;

    /** Called only after the existing callback has verified and decrypted the synthetic probe. */
    public void observe(WxComponentGateway gateway, String probeId, String expected) {
        if (!(gateway instanceof StubWxComponentGateway)
                || probeId == null || !PROBE_ID.matcher(probeId).matches()
                || expected == null || !SYNTHETIC_TICKET.matcher(expected).matches()
                || !(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
            return;
        }
        var request = attributes.getRequest();
        if (!"POST".equals(request.getMethod()) || !"/wx/component/notify".equals(request.getRequestURI())
                || !"127.0.0.1".equals(request.getLocalAddr()) || request.getLocalPort() != 19608
                || !"127.0.0.1".equals(request.getRemoteAddr())) {
            return;
        }
        loader.activeAcceptanceFullLaunchId().ifPresent(launch -> {
            String current = gateway.currentTicket();
            String state = "EMPTY";
            if (current != null) {
                state = MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                        current.getBytes(StandardCharsets.UTF_8)) ? "MATCH" : "MISMATCH";
            }
            log.info("Q22_TICKET_STATE_V1 launch={} probe={} state={}", launch, probeId, state);
        });
    }
}
