package com.dining.saas.module.merchant.service;

import com.dining.saas.module.platform.wxcomponent.gateway.StubWxComponentGateway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpeningAcceptanceTicketObserverTest {
    private static final String SYNTHETIC_TICKET = String.join("-", "q22", "local", "ticket", "a".repeat(64));
    private static final String PROBE_ID = "b".repeat(32);

    @AfterEach void clearRequest() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test void prodProfileExcludesObserverEvenWithAnAvailableLoader() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().setActiveProfiles("prod");
            context.registerBean(OpeningLocalProfileLoader.class, () -> ordinaryLoader());
            context.register(OpeningAcceptanceTicketObserver.class);
            context.refresh();
            assertFalse(context.getBeansOfType(OpeningLocalProfileLoader.class).isEmpty());
            assertTrue(context.getBeansOfType(OpeningAcceptanceTicketObserver.class).isEmpty());
        }
    }

    @Test void ordinaryLaunchWithTheLocalRequestAndFixtureShapeDoesNotReadTheTicket() {
        var request = new MockHttpServletRequest("POST", "/wx/component/notify");
        request.setLocalAddr("127.0.0.1");
        request.setLocalPort(19608);
        request.setRemoteAddr("127.0.0.1");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

        class CountingLocalStub extends StubWxComponentGateway {
            private int reads;

            CountingLocalStub() {
                super("wx-q22-local-component", "", "");
            }

            @Override public String currentTicket() {
                reads++;
                return super.currentTicket();
            }
        }

        var stub = new CountingLocalStub();
        stub.saveTicket(SYNTHETIC_TICKET);
        var loader = ordinaryLoader();
        loader.afterSingletonsInstantiated();
        new OpeningAcceptanceTicketObserver(loader).observe(stub, PROBE_ID, SYNTHETIC_TICKET);
        assertEquals(0, stub.reads, "synthetic endpoint/fixture configuration does not activate diagnostics");
    }

    private static OpeningLocalProfileLoader ordinaryLoader() {
        var environment = new MockEnvironment()
                .withProperty("server.address", "127.0.0.1")
                .withProperty("server.port", "19608")
                .withProperty("dining.opening.check-material-enabled", "true")
                .withProperty("dining.wx.component-gateway", "stub");
        return new OpeningLocalProfileLoader(null, environment, new OpeningCoverageEntryGate());
    }
}
