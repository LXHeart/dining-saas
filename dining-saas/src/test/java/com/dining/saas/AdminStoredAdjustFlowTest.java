package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.stored.service.StoredAdjustService;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.*;
import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import java.time.LocalDate;
import com.dining.saas.module.report.service.AdminReportService;
import com.dining.saas.module.job.entity.DailyCheckLog;

/** IF015 supersedes legacy approverId-only adjustment; original tests preserved in c2-originals. */
@SpringBootTest
class AdminStoredAdjustFlowTest {
    static final long M=9996300,A=9996301;
    @Autowired JdbcTemplate jdbc;
    @Autowired StoredAdjustService service;
    @Autowired AdminReportService reportService;
    @BeforeEach void setup(){clear();jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'C2_MANUAL','C2 manual',1)",M);FixtureActors.admin(jdbc,M,A);}
    @AfterEach void clear(){RequestContextHolder.resetRequestAttributes();UserContext.clear();TenantContext.clear();for(String t:new String[]{"admin_operation_log","daily_check_log","stored_flow","stored_account","member","idempotent_commit","idempotent_record","admin_user"})jdbc.update("DELETE FROM "+t+" WHERE merchant_id=?",M);jdbc.update("DELETE FROM merchant WHERE id=?",M);}
    @ParameterizedTest @ValueSource(strings={"none","result","commit","both","expired"})
    void oldSuccessNeverBypassesClosedManualEntry(String mode){
        String key="stored:adjust:"+M+":original",result="{\"memberId\":1,\"accountType\":1,\"beforeBalance\":777,\"afterBalance\":999,\"flowNo\":\"old-flow\"}";
        if(mode.equals("result")||mode.equals("both")||mode.equals("expired"))jdbc.update("INSERT INTO idempotent_record(id,idempotent_key,merchant_id,biz_type,result_json,expire_at) VALUES(?,?,?,'stored:adjust',?,DATE_ADD(NOW(),INTERVAL ? SECOND))",M+10,key,M,result,mode.equals("expired")?-3600:3600);
        if(mode.equals("commit")||mode.equals("both"))jdbc.update("INSERT INTO idempotent_commit(id,idempotent_key,merchant_id,biz_type,result_json,expire_at) VALUES(?,?,?,'stored:adjust',?,DATE_ADD(NOW(),INTERVAL 1 DAY))",M+11,key,M,result);
        MockHttpServletRequest request=new MockHttpServletRequest();request.addHeader("Idempotency-Key","original");RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        long before=jdbc.queryForObject("SELECT COUNT(*) FROM idempotent_record WHERE merchant_id=?",Long.class,M);
        var error=assertThrows(BizException.class,()->service.adjust(1L,new StoredAdjustService.AdjustRequest(1,222L,"reason",true,A+1,null)));
        assertEquals(2003,error.getCode());assertTrue(error.getMessage().contains("MANUAL_ASSET_REVIEW_REQUIRED"));assertFalse(error.getMessage().contains("777"));
        assertEquals(before,jdbc.queryForObject("SELECT COUNT(*) FROM idempotent_record WHERE merchant_id=?",Long.class,M),"rejection before placeholder/cache access");
    }
    @Test void missingKeyAndZeroAmountStillCannotExecute(){assertEquals(2003,assertThrows(BizException.class,()->service.adjust(1L,new StoredAdjustService.AdjustRequest(1,0L,"reason",true,A,null))).getCode());}
    @Test
    @DisplayName("R06 重跑：confirm/日期/类型防线 → 差异必被揪出并定位会员 → 限流 4001 → 重跑写操作日志")
    void rerunDetectsImbalanceAndGuards() {
        FixtureActors.admin(jdbc,M,8_900_000_000_000L+M);
        jdbc.update("INSERT INTO member(id,merchant_id,openid,nickname,status) VALUES(?,?,'c2-reconcile','reconcile',1)",M+2,M);
        jdbc.update("INSERT INTO stored_account(id,merchant_id,member_id,balance,gift_balance,status) VALUES(?,?,?,30000,5000,1)",M+3,M,M+2);
        jdbc.update("INSERT INTO stored_flow(id,merchant_id,member_id,biz_no,biz_type,account_type,amount,before_balance,after_balance,idempotent_key) VALUES(?,?,?,'historical-principal',1,1,30000,0,30000,'c2-historical-p'),(?,?,?,'historical-gift',1,2,5000,0,5000,'c2-historical-g')",M+4,M,M+2,M+5,M,M+2);
        /* 防线（这些校验都发生在限流之前，不消耗额度） */
        assertEquals(1001, assertThrows(BizException.class, () -> reportService.rerun(
                new AdminReportService.RerunRequest(null, null, null))).getCode(),
                "缺 confirm 必须 1001");
        assertEquals(1000, assertThrows(BizException.class, () -> reportService.rerun(
                new AdminReportService.RerunRequest(
                        LocalDate.now().plusDays(1).toString(), null, true))).getCode(),
                "日期晚于今天必须 1000");
        assertEquals(1000, assertThrows(BizException.class, () -> reportService.rerun(
                new AdminReportService.RerunRequest(null, List.of(2), true))).getCode(),
                "type=2（积分总分）为字典预留项，未接入必须 1000");

        /* 制造 100 分差异：只动账户余额，不动流水 */
        jdbc.update("UPDATE stored_account SET balance = balance + 100 WHERE member_id = ?", (M+2));

        AdminReportService.RerunResult r = reportService.rerun(new AdminReportService.RerunRequest(
                LocalDate.now().toString(), List.of(1, 3), true));

        assertEquals(LocalDate.now().toString(), r.date());
        assertTrue(r.costMs() >= 0);
        assertNotNull(r.results());

        DailyCheckLog stored = r.results().stream()
                .filter(x -> x.getCheckType() == 1).findFirst().orElse(null);
        assertNotNull(stored, "储值总分（type=1）必须重算");
        assertEquals(0, stored.getStatus(), "差 100 分必须判不平");
        assertEquals(-100L, stored.getDiffAmount(), "diff = actual − expected：流水 35000 − 账户 35100");
        assertNotNull(stored.getDetailJson());
        assertTrue(stored.getDetailJson().contains(String.valueOf((M+2))),
                "差异明细必须能定位到会员：实际 " + stored.getDetailJson());

        DailyCheckLog frozen = r.results().stream()
                .filter(x -> x.getCheckType() == 3).findFirst().orElse(null);
        assertNotNull(frozen, "冻结悬挂（type=3）必须重算");
        assertEquals(1, frozen.getStatus());

        /* ★ 重跑必须写操作日志（覆盖当日结论的操作，谁跑的必须可查） */
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM admin_operation_log WHERE merchant_id = 9996300 AND action = 'rerun_daily_check'",
                Integer.class));

        /* R05 查询能读到刚写入的结果 */
        List<DailyCheckLog> logs = reportService.checkLogs(LocalDate.now().toString(),
                null, null, 1, null);
        assertEquals(1, logs.size());
        assertEquals(0, logs.get(0).getStatus());

        /* 10 分钟内第二次重跑 → 4001（防刷；限流在商户维度，前一次已消耗额度） */
        assertEquals(4001, assertThrows(BizException.class, () -> reportService.rerun(
                new AdminReportService.RerunRequest(null, null, true))).getCode());
    }

}
