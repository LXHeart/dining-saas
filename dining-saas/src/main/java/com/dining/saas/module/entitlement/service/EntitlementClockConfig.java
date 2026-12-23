package com.dining.saas.module.entitlement.service;

import org.springframework.context.annotation.*;
import java.time.*;

@Configuration
public class EntitlementClockConfig {
    @Bean public Clock entitlementClock() {return Clock.system(ZoneId.of("Asia/Shanghai"));}
}
