package com.dining.saas;

import com.dining.saas.module.marketing.service.CouponService;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.TokenType;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * T-FIX-BE-02 定向验证（E2E-BUG-MINI-03）：M32 CouponView 补 excludeCombo。
 *
 * <p>契约口径：excludeCombo 取模板 exclude_combo 真实值（DDL 默认 1=套餐不可叠加）；
 * 模板已删的实例该字段为 null；后端 evaluate「非 0 即排除」口径不变（本卡不改）。
 */
@SpringBootTest
@DisplayName("T-FIX-BE-02：M32 券视图 excludeCombo 真实值")
class CouponViewExcludeComboTest {

    private static final String MERCHANT_NO = "TFIXBE02";
    private static final long MEMBER = 73001L;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private CouponService couponService;

    private Long merchantId;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        UserContext.clear();
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
        jdbc.update("INSERT INTO merchant (merchant_no, name, status) VALUES (?, '券视图excludeCombo测试商户', 1)", MERCHANT_NO);
        merchantId = jdbc.queryForObject("SELECT id FROM merchant WHERE merchant_no = ?", Long.class, MERCHANT_NO);
        jdbc.update("INSERT INTO member (id, merchant_id, openid, status) VALUES (?,?,?,1)", MEMBER, merchantId, "o-excl-" + MEMBER);
        TenantContext.setTenantId(merchantId);
        CurrentUser cu = new CurrentUser();
        cu.setUserId(MEMBER);
        cu.setMerchantId(merchantId);
        cu.setTokenType(TokenType.MEMBER);
        UserContext.set(cu);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        UserContext.clear();
        jdbc.update("DELETE FROM coupon_use_record WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM coupon_instance WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM coupon_template WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
    }

    private long template(String name, int excludeCombo) {
        // exclude_combo DDL 默认 1；直接落两枚显式 0/1 的模板，验证视图透传真实值
        jdbc.update("INSERT INTO coupon_template (id, merchant_id, name, type, face_value, threshold_amount,"
                        + " exclude_combo, valid_type, valid_days, receive_limit, status) VALUES (?,?,?,?,?,?,?,2,30,1,1)",
                73010L + excludeCombo, merchantId, name, 2, 500L, 3000L, excludeCombo);
        return 73010L + excludeCombo;
    }

    private void instance(long id, long templateId, String couponNo) {
        jdbc.update("INSERT INTO coupon_instance (id, merchant_id, template_id, coupon_no, member_id,"
                        + " status, obtained_at, expire_at) VALUES (?,?,?,?,?,0, NOW(3), NOW(3) + INTERVAL 30 DAY)",
                id, merchantId, templateId, couponNo, MEMBER);
    }

    private Map<Long, CouponService.CouponView> views() {
        return couponService.myCoupons(MEMBER, null, 1, 10).getRecords().stream()
                .collect(Collectors.toMap(CouponService.CouponView::templateId, Function.identity()));
    }

    @Test
    @DisplayName("M32 列表返回 excludeCombo 且与模板 exclude_combo 一致（0 与 1 两态）")
    void couponViewCarriesRealExcludeComboFromTemplate() {
        long comboAllowed = template("套餐可叠加券", 0);
        long comboBlocked = template("套餐不可叠加券", 1);
        instance(73021L, comboAllowed, "CPEXA0001");
        instance(73022L, comboBlocked, "CPEXA0002");

        var byTemplate = views();
        assertEquals(2, byTemplate.size(), "两张实例都在列表里");
        assertEquals(0, byTemplate.get(comboAllowed).excludeCombo(), "exclude_combo=0 的券视图必须透传 0");
        assertEquals(1, byTemplate.get(comboBlocked).excludeCombo(), "exclude_combo=1 的券视图必须透传 1（DDL 默认态）");
    }

    @Test
    @DisplayName("模板已删的实例 excludeCombo 为 null，接口不报错")
    void missingTemplateYieldsNullExcludeCombo() {
        instance(73023L, 73999L, "CPEXA0003");

        var list = couponService.myCoupons(MEMBER, null, 1, 10).getRecords();
        assertEquals(1, list.size());
        assertNull(list.get(0).excludeCombo(), "模板缺失行为 null（前端按缺失=1 兜底）");
        assertNull(list.get(0).name());
    }
}
