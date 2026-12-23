package com.dining.saas.module.merchant.service;
import com.dining.saas.common.BizException;
import org.springframework.context.ConfigurableApplicationContext;
public final class AuditIntegrationAuthorityProbe {
 public static void closeAndCheck(ConfigurableApplicationContext app){
  var gate=app.getBean(OpeningCoverageEntryGate.class);var saved=gate.requireDeployment(OpeningCreationAccess.SHOP);var permit=gate.requireNewIntent(OpeningCreationAccess.SHOP);
  app.getBean(OpeningProductionLoader.class).close();
  org.junit.jupiter.api.Assertions.assertThrows(BizException.class,()->saved.check(OpeningCreationAccess.SHOP));
  org.junit.jupiter.api.Assertions.assertThrows(BizException.class,()->permit.check(OpeningCreationAccess.SHOP));
 }
}
