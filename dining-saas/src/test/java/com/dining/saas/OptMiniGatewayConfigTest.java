package com.dining.saas;

import com.dining.saas.config.ProdConfigGuard;
import com.dining.saas.module.mini.gateway.HttpWxLoginGateway;
import com.dining.saas.module.mini.gateway.MiniGatewayConfig;
import com.dining.saas.module.mini.gateway.StubWxLoginGateway;
import com.dining.saas.module.mini.gateway.WxLoginGateway;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.FileSystemResource;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** Actual conditional bean/YAML wiring only: no full Boot, JDBC, server, or outbound gateway calls. */
class OptMiniGatewayConfigTest {
    private ApplicationContextRunner runner() {
        return new ApplicationContextRunner()
                .withInitializer(context -> {
                    // Keep host environment overrides from making a missing-config test accidentally explicit.
                    context.getEnvironment().getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
                    context.getEnvironment().getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
                })
                .withUserConfiguration(MiniGatewayConfig.class, HttpWxLoginGateway.class)
                .withBean(ObjectMapper.class, ObjectMapper::new)
                .withBean(SecretCipher.class, () -> mock(SecretCipher.class));
    }

    @Test
    void absentConfigurationNeverSuppliesStubOrHttp() {
        runner().run(context -> {
            assertNull(context.getStartupFailure());
            assertTrue(context.getBeansOfType(WxLoginGateway.class).isEmpty());
        });
    }

    @Test
    void missingGatewayIsNotHiddenFromAnActualRequiredConsumer() {
        runner().withBean(GatewayConsumer.class).run(context ->
                assertNotNull(context.getStartupFailure(), "required login consumer must fail to assemble"));
    }

    @Test
    void blankAndUnknownValuesNeverFallBackToStub() {
        for (String mode : new String[]{"", "unknown"}) {
            runner().withPropertyValues("dining.mini.gateway=" + mode).run(context -> {
                assertNull(context.getStartupFailure());
                assertTrue(context.getBeansOfType(WxLoginGateway.class).isEmpty());
            });
        }
    }

    @Test
    void explicitDevelopmentStubAssemblesExactlyOneOfflineGateway() {
        runner().withPropertyValues("dining.mini.gateway=stub").withBean(GatewayConsumer.class).run(context -> {
            assertNull(context.getStartupFailure());
            assertEquals(1, context.getBeansOfType(WxLoginGateway.class).size());
            assertInstanceOf(StubWxLoginGateway.class, context.getBean(GatewayConsumer.class).gateway);
            assertTrue(context.getBeansOfType(HttpWxLoginGateway.class).isEmpty());
        });
    }

    @Test
    void explicitHttpAssemblesOnlyTheRealImplementationWithoutMakingARequest() {
        runner().withPropertyValues("dining.mini.gateway=http").withBean(GatewayConsumer.class).run(context -> {
            assertNull(context.getStartupFailure());
            assertEquals(1, context.getBeansOfType(WxLoginGateway.class).size());
            assertInstanceOf(HttpWxLoginGateway.class, context.getBean(GatewayConsumer.class).gateway);
            assertTrue(context.getBeansOfType(StubWxLoginGateway.class).isEmpty());
        });
    }

    @Test
    void mainYamlDoesNotProvideAnImplicitLoginGateway() {
        withYaml("src/main/resources/application.yml").run(context -> {
            assertNull(context.getStartupFailure());
            assertTrue(context.getBeansOfType(WxLoginGateway.class).isEmpty());
        });
    }

    @Test
    void mainYamlAllowsAnExplicitLocalEnvironmentChoice() {
        withYaml("src/main/resources/application.yml").withPropertyValues("DINING_MINI_GATEWAY=stub")
                .withBean(GatewayConsumer.class).run(context -> {
                    assertNull(context.getStartupFailure());
                    assertInstanceOf(StubWxLoginGateway.class, context.getBean(GatewayConsumer.class).gateway);
                });
    }

    @Test
    void testYamlExplicitlySelectsStubAndAssemblesTheConsumer() {
        withYaml("src/test/resources/application.yml").withBean(GatewayConsumer.class).run(context -> {
            assertNull(context.getStartupFailure());
            assertEquals("stub", context.getEnvironment().getProperty("dining.mini.gateway"));
            assertInstanceOf(StubWxLoginGateway.class, context.getBean(GatewayConsumer.class).gateway);
            assertTrue(context.getBeansOfType(HttpWxLoginGateway.class).isEmpty());
        });
    }

    @Test
    void prodGuardStillRejectsMissingBlankUnknownAndExplicitStub() {
        for (String mode : new String[]{null, "", "unknown", "stub"}) {
            ApplicationContextRunner candidate = runner().withInitializer(c -> c.getEnvironment().setActiveProfiles("prod"));
            if (mode != null) candidate = candidate.withPropertyValues("dining.mini.gateway=" + mode);
            candidate.run(context -> {
                var failure = assertThrows(IllegalStateException.class,
                        () -> new ProdConfigGuard(context.getEnvironment()).run(null));
                assertTrue(failure.getMessage().contains("dining.mini.gateway"));
            });
        }
    }

    private ApplicationContextRunner withYaml(String path) {
        return runner().withInitializer(context -> {
            try {
                for (var source : new YamlPropertySourceLoader().load(path, new FileSystemResource(path))) {
                    context.getEnvironment().getPropertySources().addLast(source);
                }
            } catch (IOException e) {
                throw new IllegalStateException("Could not load actual configuration: " + path, e);
            }
        });
    }

    static class GatewayConsumer {
        final WxLoginGateway gateway;
        GatewayConsumer(WxLoginGateway gateway) { this.gateway = gateway; }
    }
}
