package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.common.PageResult;
import com.dining.saas.module.account.service.AdminOperationLogQueryService;
import com.dining.saas.module.member.entity.PointRuleConfig;
import com.dining.saas.module.member.service.AdminMemberQueryService;
import com.dining.saas.module.member.service.MemberLevelConfigService;
import com.dining.saas.module.member.service.PointService;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.report.mapper.AdminReportMapper;
import com.dining.saas.module.report.service.AdminReportService;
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

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 会员营销与报表（MB01 / MB07 / P10 / P11 / R01–R04 / R07）—— 非 MB05 的本域关键路径。
 *
 * <p>几个口径是断言重点（doc/07 分册推导）：
 * <ul>
 *   <li><b>净营业额</b>（CR23-007，与 T13 日结同式）：窗口内支付合计 − 窗口内成功退款
 *       （按 refunded_at 归属）；全退单「+支付 −退款」自然归零；订单数只数有效单
 *       （status IN (1,2,3,5)），待支付/已取消无 paid_at 天然不入账；</li>
 *   <li>R02 缺省状态集 = 全部但不含 0/4（<b>含</b> 6 已退款）；CSV 必须带 UTF-8 BOM
 *       且保留实付四渠道列（审计基础）；</li>
 *   <li>R03 只取普通行 + 套餐父行（子行不计，防双计），net 口径 = qty − refund_qty；</li>
 *   <li>MB01 手机号 AES 加密 → 只能应用层解密精确匹配，出参永远掩码。</li>
 * </ul>
 */
@SpringBootTest
@DisplayName("会员列表 / 等级与积分规则 / 报表与操作日志")
class AdminMemberReportTest {

    private static final String MERCHANT_NO = "T00D8B";
    private static final long M1 = 92101L;      // 小刘：绑手机号，2 级，储值 30800
    private static final long M2 = 92102L;      // 老王：无手机号，1 级，无资产
    private static final long M3 = 92103L;      // 小刘备：昵称含「小刘」，储值 5000
    private static final long SHOP = 96001L;

    private static final long ORDER1 = 93101L;  // 已完成：M1，实付 12000（四渠道）
    private static final long ORDER2 = 93102L;  // 已支付：M1，实付 8000（全微信）
    private static final long ORDER3 = 93103L;  // 已退款：M2 → 净口径剔除，R02 全集保留
    private static final long ORDER4 = 93104L;  // 待支付 → 两边都剔除
    private static final long ORDER5 = 93105L;  // 已取消 → 两边都剔除
    private static final long ORDER6 = 93106L;  // 退款中：M3，昨天 → 趋势落在昨天
    private static final long ORDER7 = 93107L;  // 已完成：shop 96002 → 门店筛选用

    private static final long ITEM1 = 93201L;   // 红烧肉 qty 5 refund 2
    private static final long ITEM2 = 93202L;   // 酸汤肥牛 qty 1
    private static final long ITEM3 = 93203L;   // 双人套餐父行
    private static final long ITEM4 = 93204L;   // 套餐子行（不计排行）

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private SecretCipher secretCipher;
    @Autowired
    private AdminMemberQueryService memberQueryService;
    @Autowired
    private MemberLevelConfigService levelConfigService;
    @Autowired
    private PointService pointService;
    @Autowired
    private AdminReportService reportService;
    @Autowired
    private AdminOperationLogQueryService operationLogQueryService;

    private Long merchantId;
    private final LocalDate today = LocalDate.now();

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        UserContext.clear();

        jdbc.execute("DELETE FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'");
        jdbc.execute("INSERT INTO merchant (merchant_no, name, status) "
                + "VALUES ('" + MERCHANT_NO + "', '会员报表测试商户', 1)");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);
        TenantContext.setTenantId(merchantId);
        // 保存积分规则等操作会写操作日志（user_id NOT NULL）—— 以管理员身份执行
        FixtureActors.admin(jdbc,merchantId,91901L);
        jdbc.update("INSERT INTO shop(id,merchant_id,name,status) VALUES(?,?,'A',1),(?,?,'B',1)",SHOP,merchantId,96002L,merchantId);

        // 等级配置（三级）—— MB06 读它关联 levelName；MB07 的保存用例会再覆盖同结构
        insertLevel(92201L, 1, "普通会员", 0, 100, 100);
        insertLevel(92202L, 2, "银卡会员", 1000, 98, 120);
        insertLevel(92203L, 3, "金卡会员", 5000, 95, 150);

        // 会员：M1 绑手机号（AES 加密），M3 昵称含「小刘」
        jdbc.update("INSERT INTO member (id, merchant_id, openid, nickname, phone_enc, level, status)"
                        + " VALUES (?,?,?,?,?,?,1)",
                M1, merchantId, "o-r1", "小刘",
                secretCipher.encryptString("13800001111"), 2);
        jdbc.update("INSERT INTO member (id, merchant_id, openid, nickname, level, status)"
                + " VALUES (?,?,?,?,?,1)", M2, merchantId, "o-r2", "老王", 1);
        jdbc.update("INSERT INTO member (id, merchant_id, openid, nickname, level, status)"
                + " VALUES (?,?,?,?,?,1)", M3, merchantId, "o-r3", "小刘备", 1);

        // 四类资产账户（成长值 / 积分 / 储值）—— 列表筛选与排序的数据面
        jdbc.update("INSERT INTO member_growth (id, merchant_id, member_id, growth_total, level, version)"
                + " VALUES (?,?,?,?,?,0)", 92301L, merchantId, M1, 1380, 2);
        jdbc.update("INSERT INTO member_growth (id, merchant_id, member_id, growth_total, level, version)"
                + " VALUES (?,?,?,?,?,0)", 92302L, merchantId, M2, 100, 1);
        jdbc.update("INSERT INTO point_account (id, merchant_id, member_id, balance, total_earn,"
                + " total_used, version, status) VALUES (?,?,?,?,?,?,0,1)",
                92311L, merchantId, M1, 5200L, 9800L, 4600L);
        jdbc.update("INSERT INTO stored_account (id, merchant_id, member_id, balance, gift_balance,"
                        + " frozen_principal, frozen_gift, total_recharge, version, status)"
                        + " VALUES (?,?,?,?,?,0,0,?,0,1)",
                92321L, merchantId, M1, 30800L, 3000L, 30000L);
        jdbc.update("INSERT INTO stored_account (id, merchant_id, member_id, balance, gift_balance,"
                        + " frozen_principal, frozen_gift, total_recharge, version, status)"
                        + " VALUES (?,?,?,?,?,0,0,?,0,1)",
                92322L, merchantId, M3, 5000L, 0L, 5000L);

        /* 订单面：时间口径 paid_at（R01/R04）与 created_at（R02/R03）都显式写 */
        LocalDateTime noon = today.atTime(12, 0);
        LocalDateTime yesterday = today.minusDays(1).atTime(18, 0);

        insertOrder(ORDER1, SHOP, M1, 3, noon, noon, 12800, 800, 500, 3500, 0, 8000, "少辣,加急");
        insertOrder(ORDER2, SHOP, M1, 1, today.atTime(13, 0), today.atTime(13, 1),
                8000, 0, 0, 0, 0, 8000, null);
        insertOrder(ORDER3, SHOP, M2, 6, today.atTime(10, 0), today.atTime(10, 1),
                5000, 0, 0, 0, 0, 5000, "已退款单");
        insertOrder(ORDER4, SHOP, null, 0, today.atTime(9, 0), null,
                6000, 0, 0, 0, 0, 6000, "还没付");
        insertOrder(ORDER5, SHOP, null, 4, today.atTime(8, 0), null,
                7000, 0, 0, 0, 0, 7000, "已取消");
        insertOrder(ORDER6, SHOP, M3, 5, yesterday, yesterday,
                3000, 0, 0, 0, 0, 3000, "退款中");
        insertOrder(ORDER7, 96002L, null, 3, today.atTime(14, 0), today.atTime(14, 1),
                9900, 0, 0, 0, 0, 9900, "另一门店");

        // O3「已退款」的真实形态：全额退款必然落一张成功退款单（净营业额按它扣减，
        // 与 T13 日结同式 —— 只把订单置 6 而没有退款单，旧口径排除 6 才碰巧算得对）
        jdbc.update("INSERT INTO refund_order (id, merchant_id, order_no, refund_no, payment_no,"
                        + " refund_amount, wxpay_amount, stored_principal_amount,"
                        + " stored_gift_amount, point_amount, status, refunded_at)"
                        + " VALUES (?,?,?,?,?,5000,5000,0,0,0,1,?)",
                93401L, merchantId, "O" + ORDER3, "R-report-o3", "P-report-o3", noon);

        /* 明细：O1 挂三行 + 套餐子行；O3（已退款）挂一行验证状态过滤 */
        insertItem(ITEM1, ORDER1, null, 30001L, 0, "招牌红烧肉", 5, 2, 10000);
        insertItem(ITEM2, ORDER1, null, 30012L, 0, "酸汤肥牛", 1, 0, 2000);
        insertItem(ITEM3, ORDER1, null, 30050L, 1, "双人套餐", 1, 0, 5000);
        insertItem(ITEM4, ORDER1, ITEM3, 30001L, 0, "招牌红烧肉(套餐内)", 1, 0, 0);
        insertItem(93205L, ORDER3, null, 30099L, 0, "退款单里的菜", 5, 0, 5000);

        // R07 的操作日志数据（两条不同模块/目标）
        insertOpLog(92401L, 100L, "member", "adjust_stored", "member", M1,
                "{\"balance\":30000}", "{\"balance\":25000}");
        insertOpLog(92402L, 101L, "dish", "change_price", "dish", 30001L,
                "{\"price\":18000}", "{\"price\":1800}");
    }

    @AfterEach
    void tearDown() {
        FixtureActors.cleanup(jdbc,merchantId);
        UserContext.clear();
        TenantContext.clear();
        jdbc.update("DELETE FROM shop WHERE merchant_id=?",merchantId);
        jdbc.update("DELETE FROM idempotent_record WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM admin_operation_log WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM refund_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM `order` WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM stored_account WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM point_account WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member_growth WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM point_rule_config WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member_level_config WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
    }

    /* ==================== MB01 会员列表 ==================== */

    @Test
    @DisplayName("会员列表：四类资产分列展示、手机号掩码、等级名关联、昵称模糊 / 手机号精确")
    void memberListBasics() {
        PageResult<AdminMemberQueryService.MemberListItem> page =
                memberQueryService.list(null, null, null, null, null, null, null,
                        "createdAt", 1, 20);

        assertEquals(3, page.getTotal());
        AdminMemberQueryService.MemberListItem m1 = page.getRecords().stream()
                .filter(x -> x.id().equals(M1)).findFirst().orElseThrow();
        assertEquals("小刘", m1.nickname());
        assertEquals("138****1111", m1.phoneMasked(), "手机号必须掩码，明文永不出库");
        assertEquals(2, m1.level(), "等级取 member_growth 权威值");
        assertEquals("银卡会员", m1.levelName());
        assertEquals(1380L, m1.growthTotal());
        assertEquals(5200L, m1.pointBalance());
        assertEquals(30800L, m1.storedBalance());
        assertEquals(3000L, m1.giftBalance(), "储值本金与赠送金分列，不得合并");
    }

    @Test
    @DisplayName("筛选与排序：level / storedMin / 手机号精确 / 昵称模糊 / 按储值余额排序")
    void memberListFilters() {
        assertEquals(1, memberQueryService.list(null, 2, null, null, null, null, null,
                "createdAt", 1, 20).getTotal(), "level=2 只有小刘");

        PageResult<AdminMemberQueryService.MemberListItem> byStored =
                memberQueryService.list(null, null, null, null, null, 10000L, null,
                        "storedBalance", 1, 20);
        assertEquals(1, byStored.getTotal(), "储值 ≥ 100 分的只有小刘（30800 分）");
        assertEquals(M1, byStored.getRecords().get(0).id(), "按储值余额倒序，小刘第一");

        assertEquals(2, memberQueryService.list("小刘", null, null, null, null, null, null,
                "createdAt", 1, 20).getTotal(), "昵称模糊：小刘 + 小刘备");

        assertEquals(2003,assertThrows(BizException.class,()->memberQueryService.list("13800001111",null,null,null,null,null,null,"createdAt",1,20)).getCode(),"IF015 phone search requires a separately designed authorization path");

        assertEquals(1000, assertThrows(BizException.class, () -> memberQueryService.list(
                null, null, null, null, null, null, null, "createdAt", 1, 101)).getCode());
    }

    /* ==================== MB07 保存等级配置 ==================== */

    @Test
    @DisplayName("保存等级配置：整表 upsert + 删除缺失级；非法门槛 / 全停用拒绝")
    void saveLevelConfig() {
        // 幂等键按参数摘要生成，两次入参不同即可真执行
        var three = new MemberLevelConfigService.SaveRequest(List.of(
                level(1, "普通会员", 0, 100, 100, 1),
                level(2, "银卡会员", 1000, 98, 120, 1),
                level(3, "金卡会员", 5000, 95, 150, 1)));
        assertEquals(3, levelConfigService.save(three).savedCount());
        assertEquals(3, countLevels());

        // 整表保存只留两级 → 第 3 级被删除
        var two = new MemberLevelConfigService.SaveRequest(List.of(
                level(1, "普通会员", 0, 100, 100, 1),
                level(2, "白银会员", 800, 98, 120, 1)));
        assertEquals(2, levelConfigService.save(two).savedCount());
        assertEquals(2, countLevels());
        assertEquals("白银会员", jdbc.queryForObject(
                "SELECT name FROM member_level_config WHERE level = 2 AND merchant_id=?", String.class, merchantId),
                "同级再次保存必须覆盖（uk_merchant_level upsert）");

        // 校验：门槛不递增 / 1 级非 0 / 折扣越界 / 全停用
        assertEquals(1000, assertThrows(BizException.class, () -> levelConfigService.save(
                new MemberLevelConfigService.SaveRequest(List.of(
                        level(1, "A", 100, 100, 100, 1),
                        level(2, "B", 50, 98, 120, 1))))).getCode(),
                "1 级门槛必须为 0 且严格递增");
        assertEquals(1000, assertThrows(BizException.class, () -> levelConfigService.save(
                new MemberLevelConfigService.SaveRequest(List.of(
                        level(1, "A", 0, 0, 100, 1))))).getCode(),
                "折扣必须在 1–100");
        assertEquals(1000, assertThrows(BizException.class, () -> levelConfigService.save(
                new MemberLevelConfigService.SaveRequest(List.of(
                        level(1, "A", 0, 100, 100, 0))))).getCode(),
                "至少保留一个启用中的等级");
    }

    /* ==================== P10 / P11 积分规则 ==================== */

    @Test
    @DisplayName("积分规则：未配置返回默认值；保存后可读回；抵现比例 >20 拒绝")
    void pointRuleSaveAndQuery() {
        PointRuleConfig def = pointService.rule();
        assertEquals(1, def.getBaseType(), "未配置时默认策略 A（按现金部分）");
        assertEquals(1, def.getPointPerYuan());
        assertEquals(20, def.getMaxDeductPercent());
        assertEquals(1, def.getPointValue());

        PointRuleConfig up = new PointRuleConfig();
        up.setBaseType(2);
        up.setPointPerYuan(2);
        up.setMaxDeductPercent(10);
        up.setPointValue(1);
        assertTrue(pointService.saveRule(up));

        PointRuleConfig now = pointService.rule();
        assertEquals(2, now.getBaseType());
        assertEquals(2, now.getPointPerYuan());
        assertEquals(10, now.getMaxDeductPercent());

        // 二次保存（不同参数 → 幂等键不同，真执行 update 分支）
        up.setMaxDeductPercent(15);
        assertTrue(pointService.saveRule(up));
        assertEquals(15, pointService.rule().getMaxDeductPercent());
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM point_rule_config WHERE merchant_id=?", Integer.class, merchantId), "每商户只有一条配置");

        PointRuleConfig bad = new PointRuleConfig();
        bad.setBaseType(1);
        bad.setPointPerYuan(1);
        bad.setMaxDeductPercent(21);
        bad.setPointValue(1);
        assertEquals(1000, assertThrows(BizException.class,
                () -> pointService.saveRule(bad)).getCode(), "抵现比例最高 20%");
    }

    /* ==================== R01 经营概览 ==================== */

    @Test
    @DisplayName("经营概览：净营业额扣成功退款（T13 同式）、趋势补零、TOP5 净销量")
    void overviewCardsTrendTop5() {
        AdminReportService.OverviewResult r =
                reportService.overview(today.toString(), null, 7);

        System.out.println("QA-R1-REPORT-CROSS-TENANT " + jdbc.queryForList("SELECT merchant_id,SUM(refund_amount) AS refunds FROM refund_order WHERE status=1 AND refunded_at>=? AND refunded_at<? GROUP BY merchant_id", today.atStartOfDay(),today.plusDays(1).atStartOfDay()));
        System.out.println("QA-R1-REPORT-OWN " + jdbc.queryForList("SELECT merchant_id,SUM(pay_amount) AS paid FROM `order` WHERE merchant_id=? AND paid_at>=? AND paid_at<? GROUP BY merchant_id", merchantId,today.atStartOfDay(),today.plusDays(1).atStartOfDay()) + " actual=" + r.cards().payAmount());

        // 今日净营业额：O1 12000 + O2 8000 + O7 9900，O3 全退「+5000 −5000」自然归零
        // （O4/5 未付/取消无 paid_at；退款单按 refunded_at 落今日扣减）
        assertEquals(12000 + 8000 + 9900, r.cards().payAmount());
        assertEquals(3, r.cards().orderCount());
        assertEquals((12000 + 8000 + 9900) / 3, r.cards().avgOrderAmount());
        assertEquals(3, r.cards().newMemberCount(), "三个会员都是今天建的");

        // 趋势 7 天：昨天 O6（退款中计入净口径）3000/1，今天同卡片
        assertEquals(7, r.trend().size());
        assertEquals(today.minusDays(6).toString(), r.trend().get(0).date());
        AdminReportService.TrendPoint yesterday = r.trend().get(5);
        assertEquals(today.minusDays(1).toString(), yesterday.date());
        assertEquals(3000L, yesterday.payAmount());
        assertEquals(1, yesterday.orderCount());
        assertEquals(0L, r.trend().get(0).payAmount(), "无单日期补 0");

        // TOP5（今日、净销量）：红烧肉 5−2=3 第一；套餐子行不入榜；退款单的菜不入榜
        assertEquals("招牌红烧肉", r.top5Dishes().get(0).dishName());
        assertEquals(3, r.top5Dishes().get(0).qty());
        assertTrue(r.top5Dishes().stream().noneMatch(
                d -> d.dishName().contains("套餐内")), "套餐子行不得双计");
        assertTrue(r.top5Dishes().stream().noneMatch(
                d -> d.dishName().contains("退款单")), "已退款订单不入菜品榜");

        // 门店筛选：只看 96001 → O7 剔除
        AdminReportService.OverviewResult byShop =
                reportService.overview(today.toString(), SHOP, 7);
        assertEquals(12000 + 8000, byShop.cards().payAmount());

        // date 缺省 = 今天（趋势与卡片都以今天为右端点，与显式传今天等价）
        AdminReportService.OverviewResult defaulted =
                reportService.overview(null, null, 7);
        assertEquals(r.cards().payAmount(), defaulted.cards().payAmount());
        assertEquals(r.cards().orderCount(), defaulted.cards().orderCount());
        assertEquals(today.toString(), defaulted.trend().get(6).date(),
                "缺省 date 时趋势右端点必须是今天");
    }

    /* ==================== R02 订单报表（分页 + CSV） ==================== */

    @Test
    @DisplayName("订单报表分页：缺省不含待支付/已取消（含已退款），渠道四列守恒")
    void orderReportPaged() {
        PageResult<AdminReportMapper.OrderReportRow> page = reportService.orderReport(
                today.toString(), today.toString(), null, null, null, 1, 20);

        assertEquals(4, page.getTotal(), "O1/O2/O3/O7（已退款计入、待支付与已取消剔除）");
        AdminReportMapper.OrderReportRow o1 = page.getRecords().stream()
                .filter(x -> ORDER1_VALUE.equals(x.getOrderNo())).findFirst().orElseThrow();
        assertEquals(500L, o1.getPointAmount());
        assertEquals(3500L, o1.getStoredPrincipalAmount());
        assertEquals(0L, o1.getStoredGiftAmount());
        assertEquals(8000L, o1.getWxpayAmount());
        assertEquals(12000L, o1.getPayAmount(),
                "payAmount = 积分 + 本金 + 赠送金 + 微信（守恒式）");

        // 状态筛选 / 订单号精确
        assertEquals(1, reportService.orderReport(today.toString(), today.toString(),
                null, 6, null, 1, 20).getTotal(), "status=6 只剩已退款单");
        assertEquals(1, reportService.orderReport(today.toString(), today.toString(),
                null, null, ORDER1_VALUE, 1, 20).getTotal());

        // 区间超限（92 天）
        assertEquals(1000, assertThrows(BizException.class, () -> reportService.orderReport(
                today.minusDays(100).toString(), today.toString(), null, null, null, 1, 20))
                .getCode());
    }

    @Test
    @DisplayName("订单报表 CSV：UTF-8 BOM、列头、状态中文、含逗号字段转义")
    void orderReportCsvFormat() {
        String csv = reportService.orderReportCsv(today.toString(), today.toString(),
                null, null, null).content();

        assertTrue(csv.startsWith("\uFEFF"), "必须带 UTF-8 BOM，防 Excel 乱码");
        assertTrue(csv.contains("订单号,下单时间,门店ID,状态,原价合计(分),优惠合计(分),积分抵现(分),"
                + "储值本金(分),储值赠送金(分),微信支付(分),现金实付(分),实付合计(分),会员ID,备注"));
        assertTrue(csv.contains("O" + ORDER1 + ","));
        assertTrue(csv.contains(",已完成,12800,800,500,3500,0,8000,0,12000," + M1 + ",\"少辣,加急\""),
                "含逗号的备注必须整体加引号：" + csv);
        assertTrue(csv.contains("已退款"), "状态列输出中文");
    }

    /* ==================== R03 菜品排行 ==================== */

    @Test
    @DisplayName("菜品排行：净口径默认、gross 口径可切、limit 生效")
    void dishRankNetAndGross() {
        List<AdminReportService.DishRankItem> net = reportService.dishRank(
                today.toString(), today.toString(), null, null, null);
        AdminReportService.DishRankItem first = net.get(0);
        assertEquals(1, first.rank());
        assertEquals("招牌红烧肉", first.dishName());
        assertEquals(3, first.qty(), "净销量 = qty − refund_qty");
        assertEquals(10000L, first.payableAmount());

        List<AdminReportService.DishRankItem> gross = reportService.dishRank(
                today.toString(), today.toString(), null, null, false);
        assertEquals(5, gross.get(0).qty(), "gross 口径不扣退款");
        assertEquals(3, gross.size(), "红烧肉 / 肥牛 / 套餐父行三行（子行与退款单不入榜）");

        List<AdminReportService.DishRankItem> top1 = reportService.dishRank(
                today.toString(), today.toString(), null, 1, null);
        assertEquals(1, top1.size());
    }

    /* ==================== R04 会员消费报表 ==================== */

    @Test
    @DisplayName("会员消费报表：只统计会员已支付订单（净口径），按实付倒序")
    void memberConsumeReport() {
        PageResult<AdminReportService.MemberConsumeItem> page = reportService.memberReport(
                today.minusDays(1).toString(), today.toString(), null, 1, 20);

        assertEquals(2, page.getTotal(), "M1 与 M3（M2 的单已退款，不计）");
        AdminReportService.MemberConsumeItem m1 = page.getRecords().get(0);
        assertEquals(M1, m1.memberId(), "按实付倒序，小刘第一");
        assertEquals(2, m1.orderCount());
        assertEquals(20000L, m1.totalPayAmount());
        assertEquals(16000L, m1.totalWxpayAmount(), "微信支付部分单独成列");
        assertEquals("小刘", m1.nickname());
        assertEquals("138****1111", m1.phoneMasked());
        assertEquals("银卡会员", m1.levelName());

        AdminReportService.MemberConsumeItem m3 = page.getRecords().get(1);
        assertEquals(1, m3.orderCount());
        assertEquals(3000L, m3.totalPayAmount());
    }

    /* ==================== R07 操作日志查询 ==================== */

    @Test
    @DisplayName("操作日志查询：按目标定位「谁动过这个会员」，时间范围非法拒绝")
    void operationLogQuery() {
        PageResult<?> byTarget = operationLogQueryService.query(null, null, null,
                "member", M1, null, null, 1, 20);
        assertEquals(1, byTarget.getTotal());
        assertEquals("adjust_stored", ((com.dining.saas.module.account.service.AdminOperationLogQueryService.Metadata)
                byTarget.getRecords().get(0)).action());

        assertEquals(1, operationLogQueryService.query("dish", null, null,
                null, null, null, null, 1, 20).getTotal());
        assertEquals(2, operationLogQueryService.query(null, null, null,
                null, null, null, null, 1, 20).getTotal());

        assertEquals(1000, assertThrows(BizException.class, () ->
                operationLogQueryService.query(null, null, null, null, null,
                        System.currentTimeMillis(), 1L, 1, 20)).getCode(),
                "开始时间晚于结束必须拒绝");
    }

    /* ==================== helpers ==================== */

    private static final String ORDER1_VALUE = "O" + ORDER1;

    private void insertLevel(long id, int level, String name, int threshold,
                             int discount, int rate) {
        jdbc.update("INSERT INTO member_level_config (id, merchant_id, level, name,"
                        + " growth_threshold, discount_percent, point_rate, status)"
                        + " VALUES (?,?,?,?,?,?,?,1)",
                id, merchantId, level, name, threshold, discount, rate);
    }

    private com.dining.saas.module.member.entity.MemberLevelConfig level(
            int level, String name, int threshold, int discount, int rate, int status) {
        com.dining.saas.module.member.entity.MemberLevelConfig c =
                new com.dining.saas.module.member.entity.MemberLevelConfig();
        c.setLevel(level);
        c.setName(name);
        c.setGrowthThreshold(threshold);
        c.setDiscountPercent(discount);
        c.setPointRate(rate);
        c.setStatus(status);
        return c;
    }

    private void insertOrder(long id, long shopId, Long memberId, int status,
                             LocalDateTime createdAt, LocalDateTime paidAt,
                             long origin, long discount, long point,
                             long storedP, long storedG, long wxpay, String remark) {
        jdbc.update("INSERT INTO `order` (id, merchant_id, shop_id, member_id, order_no, status,"
                        + " origin_amount, discount_amount, point_amount, stored_principal_amount,"
                        + " stored_gift_amount, wxpay_amount, pay_amount, remark, created_at, paid_at)"
                        + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                id, merchantId, shopId, memberId, "O" + id, status,
                origin, discount, point, storedP, storedG, wxpay,
                point + storedP + storedG + wxpay, remark, createdAt, paidAt);
    }

    private void insertItem(long id, long orderId, Long parentItemId, long dishId,
                            int isCombo, String name, int qty, int refundQty, long payable) {
        jdbc.update("INSERT INTO order_item (id, merchant_id, order_id, parent_item_id, dish_id,"
                        + " is_combo, dish_name_snapshot, qty, refund_qty, payable_amount, status)"
                        + " VALUES (?,?,?,?,?,?,?,?,?,?,1)",
                id, merchantId, orderId, parentItemId, dishId, isCombo, name, qty, refundQty, payable);
    }

    private void insertOpLog(long id, long userId, String module, String action,
                             String targetType, Long targetId, String before, String after) {
        jdbc.update("INSERT INTO admin_operation_log (id, merchant_id, user_id, module, action,"
                        + " target_type, target_id, before_json, after_json)"
                        + " VALUES (?,?,?,?,?,?,?,?,?)",
                id, merchantId, userId, module, action, targetType, targetId, before, after);
    }

    private int countLevels() {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM member_level_config WHERE merchant_id=?", Integer.class, merchantId);
    }
}
