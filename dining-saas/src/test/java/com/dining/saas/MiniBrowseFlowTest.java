package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.store.service.HomeBlockService;
import com.dining.saas.module.store.service.ShopViewService;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * C 端浏览链路（M07 区块 / M08 内容项 / M09 门店 / M10 菜单 / M11 详情）——
 * 重点钉死口径类问题：
 *
 * <ol>
 *   <li><b>区块定时上下线</b>：未上线/已过期/停用的区块不下发；</li>
 *   <li><b>内容项跳过规则</b>：下架菜品跳过、售罄仍下发、过期券跳过、不限量券 remain 为 null；</li>
 *   <li><b>菜单口径</b>：下架不进菜单、售罄进（置灰）、停用分类不进、停用规格不进、套餐会员价恒空；</li>
 *   <li><b>套餐详情</b>：comboItems 联表带出子菜名（KDS 展开的唯一依据）。</li>
 * </ol>
 */
@SpringBootTest
@DisplayName("C 端浏览（区块时间窗 / 内容项跳过 / 菜单口径 / 套餐详情）")
class MiniBrowseFlowTest {

    /** 号段避开其他测试（MiniMemberProfileTest 占了 T0062） */
    private static final String MERCHANT_NO = "T0D22";
    private static final long SHOP = 87001L;

    private static final long BLOCK_ACTIVE = 87011L;
    private static final long BLOCK_FUTURE = 87012L;
    private static final long BLOCK_EXPIRED = 87013L;
    private static final long BLOCK_DISABLED = 87014L;

    private static final long ITEM_DISH_ON = 87051L;
    private static final long ITEM_DISH_OFF = 87052L;
    private static final long ITEM_DISH_SOLDOUT = 87053L;
    private static final long ITEM_COUPON_OK = 87054L;
    private static final long ITEM_COUPON_UNLIMITED = 87055L;
    private static final long ITEM_COUPON_EXPIRED = 87056L;

    private static final long DISH_ON = 87021L;
    private static final long DISH_OFF = 87022L;
    private static final long DISH_SOLDOUT = 87023L;
    private static final long DISH_COMBO = 87024L;

    private static final long COUPON_OK = 87031L;
    private static final long COUPON_UNLIMITED = 87032L;
    private static final long COUPON_EXPIRED = 87033L;

    private static final long CAT_1 = 87041L;
    private static final long CAT_DISABLED = 87042L;

    private static final String PHONE = "0571-88661234";

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private HomeBlockService homeBlockService;
    @Autowired
    private ShopViewService shopViewService;
    @Autowired
    private SecretCipher secretCipher;

    private Long merchantId;

    @BeforeEach
    void setUp() {
        TenantContext.clear();

        jdbc.execute("DELETE FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'");
        jdbc.update("INSERT INTO merchant (merchant_no, name, status) VALUES (?, '浏览测试商户', 1)", MERCHANT_NO);
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);

        jdbc.update("INSERT INTO shop (id, merchant_id, name, type, contact_phone_enc, province, city,"
                        + " address, business_status, status) VALUES (?,?,?,1,?,?,?,'滨江区江南大道 100 号 1F',1,1)",
                SHOP, merchantId, "云味轩·滨江店", secretCipher.encryptString(PHONE), "浙江省", "杭州市");

        jdbc.update("INSERT INTO business_hour (id, merchant_id, shop_id, day_type, open_time, close_time, status)"
                + " VALUES (?,?,?,?,?,?,1)", 87081L, merchantId, SHOP, 8, "10:30", "14:00");
        jdbc.update("INSERT INTO business_hour (id, merchant_id, shop_id, day_type, open_time, close_time, status)"
                + " VALUES (?,?,?,?,?,?,1)", 87082L, merchantId, SHOP, 8, "17:00", "21:30");
        jdbc.update("INSERT INTO business_hour (id, merchant_id, shop_id, day_type, open_time, close_time, status)"
                + " VALUES (?,?,?,?,?,?,1)", 87083L, merchantId, SHOP, 9, "10:30", "21:30");

        insertBlock(BLOCK_ACTIVE, 3, "今日推荐", null, null, 1, "{\"interval\":5}");
        insertBlock(BLOCK_FUTURE, 2, "未上线", LocalDateTime.now().plusHours(1), null, 1, null);
        insertBlock(BLOCK_EXPIRED, 4, "已过期", null, LocalDateTime.now().minusHours(1), 1, null);
        insertBlock(BLOCK_DISABLED, 5, "已停用", null, null, 0, null);

        jdbc.update("INSERT INTO dish_category (id, merchant_id, shop_id, name, sort, status)"
                + " VALUES (?,?,?,?,1,1)", CAT_1, merchantId, SHOP, "招牌菜");
        jdbc.update("INSERT INTO dish_category (id, merchant_id, shop_id, name, sort, status)"
                + " VALUES (?,?,?,?,2,0)", CAT_DISABLED, merchantId, SHOP, "停用分类");

        insertDish(DISH_ON, CAT_1, "招牌红烧肉", 1, 4800L, 4500L, 5600L, 1, 0, 326, 1);
        insertDish(DISH_OFF, CAT_1, "下架的菜", 1, 1200L, null, null, 0, 0, 10, 2);
        insertDish(DISH_SOLDOUT, CAT_1, "酸辣土豆丝", 1, 1600L, null, null, 1, 1, 198, 3);
        // 套餐 vip_price 故意写 1000：响应必须置空（套餐不叠加会员价）
        insertDish(DISH_COMBO, CAT_1, "双人套餐", 2, 8800L, 1000L, 9900L, 1, 0, 87, 4);

        jdbc.update("INSERT INTO dish_spec (id, merchant_id, dish_id, spec_group, spec_value, price_delta, sort, status)"
                + " VALUES (?,?,?,?,?,?,0,1)", 87061L, merchantId, DISH_ON, "辣度", "微辣", 0L);
        jdbc.update("INSERT INTO dish_spec (id, merchant_id, dish_id, spec_group, spec_value, price_delta, sort, status)"
                + " VALUES (?,?,?,?,?,?,1,1)", 9007199254740993L, merchantId, DISH_ON, "份量", "大份", 800L);
        jdbc.update("INSERT INTO dish_spec (id, merchant_id, dish_id, spec_group, spec_value, price_delta, sort, status)"
                + " VALUES (?,?,?,?,?,?,2,0)", 87063L, merchantId, DISH_ON, "加料", "停用的规格", 100L);

        jdbc.update("INSERT INTO combo_item (id, merchant_id, combo_id, dish_id, qty, replaceable, sort)"
                + " VALUES (?,?,?,?,?,0,1)", 87071L, merchantId, DISH_COMBO, DISH_ON, 1);
        jdbc.update("INSERT INTO combo_item (id, merchant_id, combo_id, dish_id, qty, replaceable, sort)"
                + " VALUES (?,?,?,?,?,1,2)", 87072L, merchantId, DISH_COMBO, DISH_SOLDOUT, 2);

        jdbc.update("INSERT INTO home_block_item (id, merchant_id, block_id, ref_type, ref_id, sort, status)"
                + " VALUES (?,?,?,?,?,1,1)", ITEM_DISH_ON, merchantId, BLOCK_ACTIVE, 1, DISH_ON);
        jdbc.update("INSERT INTO home_block_item (id, merchant_id, block_id, ref_type, ref_id, sort, status)"
                + " VALUES (?,?,?,?,?,2,1)", ITEM_DISH_OFF, merchantId, BLOCK_ACTIVE, 1, DISH_OFF);
        jdbc.update("INSERT INTO home_block_item (id, merchant_id, block_id, ref_type, ref_id, sort, status)"
                + " VALUES (?,?,?,?,?,3,1)", ITEM_DISH_SOLDOUT, merchantId, BLOCK_ACTIVE, 1, DISH_SOLDOUT);
        jdbc.update("INSERT INTO home_block_item (id, merchant_id, block_id, ref_type, ref_id, sort, status)"
                + " VALUES (?,?,?,?,?,4,1)", ITEM_COUPON_OK, merchantId, BLOCK_ACTIVE, 3, COUPON_OK);
        jdbc.update("INSERT INTO home_block_item (id, merchant_id, block_id, ref_type, ref_id, sort, status)"
                + " VALUES (?,?,?,?,?,5,1)", ITEM_COUPON_UNLIMITED, merchantId, BLOCK_ACTIVE, 3, COUPON_UNLIMITED);
        jdbc.update("INSERT INTO home_block_item (id, merchant_id, block_id, ref_type, ref_id, sort, status)"
                + " VALUES (?,?,?,?,?,6,1)", ITEM_COUPON_EXPIRED, merchantId, BLOCK_ACTIVE, 3, COUPON_EXPIRED);

        insertCoupon(COUPON_OK, "满 50 减 8 券", 2, 800L, 5000L, null, 100L, 30L, null, 1);
        insertCoupon(COUPON_UNLIMITED, "不限量新客券", 2, 500L, 0L, null, 0L, 0L, null, 1);
        insertCoupon(COUPON_EXPIRED, "过期券", 2, 300L, 0L, null, 10L, 5L, LocalDateTime.now().minusDays(1), 1);

        TenantContext.setTenantId(merchantId);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        jdbc.update("DELETE FROM home_block_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM home_block WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM coupon_template WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM combo_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dish_spec WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dish WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dish_category WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM business_hour WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM shop WHERE merchant_id = ?", merchantId);
        jdbc.execute("DELETE FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'");
        TenantContext.clear();
    }

    /* ==================== M07 区块列表 ==================== */

    @Test
    @DisplayName("只下发启用且在时间窗内的区块；config_json 透出为对象")
    void blocksFilteredByTimeWindow() {
        List<HomeBlockService.BlockVO> blocks = homeBlockService.blocks(SHOP);

        assertEquals(1, blocks.size(), "未上线/已过期/已停用的区块都不下发");
        HomeBlockService.BlockVO vo = blocks.get(0);
        assertEquals(String.valueOf(BLOCK_ACTIVE), vo.blockId());
        assertEquals(3, vo.type());
        assertEquals("今日推荐", vo.title());

        Map<?, ?> config = (Map<?, ?>) vo.config();
        assertEquals(5, ((Number) config.get("interval")).intValue(),
                "config_json 应解析成对象，而不是转义字符串");
    }

    @Test
    @DisplayName("缺 shopId 返回 1001；门店不存在/停用返回 3000")
    void blocksParamAndShopChecks() {
        BizException missing = assertThrows(BizException.class, () -> homeBlockService.blocks(null));
        assertEquals(1001, missing.getCode());

        BizException notFound = assertThrows(BizException.class,
                () -> homeBlockService.blocks(999999L));
        assertEquals(3000, notFound.getCode());
    }

    /* ==================== M08 区块内容项 ==================== */

    @Test
    @DisplayName("下架菜品跳过、售罄仍下发置灰、过期券跳过、不限量券 remain 为 null")
    void blockItemSkipRules() {
        List<HomeBlockService.ItemVO> items = homeBlockService.items(BLOCK_ACTIVE);

        assertEquals(4, items.size(), "6 项配置 - 下架菜 - 过期券 = 4");

        HomeBlockService.ItemVO first = items.get(0);
        assertEquals(String.valueOf(DISH_ON), first.refId());
        assertEquals(4800L, first.dish().price());
        assertEquals(4500L, first.dish().vipPrice());
        assertFalse(first.dish().soldOut());
        assertNull(first.coupon());

        HomeBlockService.ItemVO soldOut = items.get(1);
        assertEquals(String.valueOf(DISH_SOLDOUT), soldOut.refId());
        assertTrue(soldOut.dish().soldOut(), "售罄菜品仍下发，前端置灰");
        assertNull(soldOut.dish().vipPrice());

        HomeBlockService.ItemVO coupon = items.get(2);
        assertEquals("满 50 减 8 券", coupon.coupon().name());
        assertEquals(800L, coupon.coupon().faceValue());
        assertEquals(5000L, coupon.coupon().thresholdAmount());
        assertEquals(70L, coupon.coupon().remainQuantity(), "100 总量 - 30 已发");
        assertNull(coupon.dish());

        HomeBlockService.ItemVO unlimited = items.get(3);
        assertEquals("不限量新客券", unlimited.coupon().name());
        assertNull(unlimited.coupon().remainQuantity(), "total_quantity=0 不限量 → null");
    }

    @Test
    @DisplayName("区块不存在 / 已停用 / 不在投放时段 → 3000 内容已下架")
    void offlineBlockRejected() {
        assertEquals(3000, itemsReject(999999L).getCode());
        assertEquals(3000, itemsReject(BLOCK_DISABLED).getCode());
        assertEquals(3000, itemsReject(BLOCK_FUTURE).getCode());
        assertEquals(3000, itemsReject(BLOCK_EXPIRED).getCode());
    }

    /* ==================== M09 门店信息 ==================== */

    @Test
    @DisplayName("联系电话密文解密后展示；营业时段原样透出")
    void shopInfoWithDecryptedPhone() {
        ShopViewService.ShopVO vo = shopViewService.shop(SHOP);

        assertEquals("云味轩·滨江店", vo.name());
        assertEquals(PHONE, vo.contactPhone(), "contact_phone_enc 解密后明文展示（密文绝不下发）");
        assertEquals(1, vo.businessStatus());
        assertEquals(3, vo.businessHours().size());
        assertEquals(8, vo.businessHours().get(0).dayType());
        assertEquals("10:30", vo.businessHours().get(0).openTime());
        assertEquals("14:00", vo.businessHours().get(0).closeTime());
    }

    /* ==================== M10 全菜单 ==================== */

    @Test
    @DisplayName("菜单口径：下架不进、售罄进（置灰）、停用分类不进、停用规格不进、套餐会员价恒空")
    void menuRules() {
        ShopViewService.MenuVO vo = shopViewService.menu(SHOP);

        assertEquals(String.valueOf(SHOP), vo.shopId());
        assertEquals(1, vo.categories().size(), "停用分类不进菜单");
        assertEquals(String.valueOf(CAT_1), vo.categories().get(0).categoryId());

        assertEquals(3, vo.dishes().size(), "下架的菜不进菜单，售罄与套餐仍进");

        ShopViewService.MenuDishVO hongshaorou = vo.dishes().get(0);
        assertEquals("招牌红烧肉", hongshaorou.name());
        assertEquals(4500L, hongshaorou.vipPrice());
        assertEquals(5600L, hongshaorou.originPrice());
        assertEquals(2, hongshaorou.specs().size(), "停用的规格不进");
        assertEquals("87061", hongshaorou.specs().get(0).specId());
        assertEquals("9007199254740993", hongshaorou.specs().get(1).specId());
        assertEquals("大份", hongshaorou.specs().get(1).specValue());
        assertEquals(800L, hongshaorou.specs().get(1).priceDelta());

        ShopViewService.MenuDishVO tudousi = vo.dishes().get(1);
        assertTrue(tudousi.soldOut());

        ShopViewService.MenuDishVO combo = vo.dishes().get(2);
        assertEquals(2, combo.type());
        assertNull(combo.vipPrice(), "套餐不叠加会员价，脏数据也必须置空");
        assertTrue(combo.specs().isEmpty());
    }

    /* ==================== M11 菜品详情 ==================== */

    @Test
    @DisplayName("套餐详情返回 comboItems（联表子菜名），单品 comboItems 为 null")
    void dishDetailWithComboItems() {
        ShopViewService.DishVO combo = shopViewService.dish(DISH_COMBO);

        assertEquals(2, combo.type());
        assertNull(combo.vipPrice());
        assertEquals(2, combo.comboItems().size());
        assertEquals("招牌红烧肉", combo.comboItems().get(0).name());
        assertEquals(1, combo.comboItems().get(0).qty());
        assertFalse(combo.comboItems().get(0).replaceable());
        assertEquals("酸辣土豆丝", combo.comboItems().get(1).name());
        assertEquals(2, combo.comboItems().get(1).qty());
        assertTrue(combo.comboItems().get(1).replaceable());

        ShopViewService.DishVO single = shopViewService.dish(DISH_ON);
        assertEquals(2, single.specs().size());
        assertEquals("9007199254740993", single.specs().get(1).specId());
        assertNull(single.comboItems(), "单品 comboItems 恒为 null");
    }

    @Test
    @DisplayName("下架菜品 3003；不存在的菜品 3000")
    void dishStatusChecks() {
        BizException off = assertThrows(BizException.class, () -> shopViewService.dish(DISH_OFF));
        assertEquals(3003, off.getCode());

        BizException none = assertThrows(BizException.class, () -> shopViewService.dish(999999L));
        assertEquals(3000, none.getCode());
    }

    /* ==================== helpers ==================== */

    private void insertBlock(Long id, int type, String title, LocalDateTime startAt,
                             LocalDateTime endAt, int status, String configJson) {
        jdbc.update("INSERT INTO home_block (id, merchant_id, shop_id, type, title, sort, status,"
                        + " start_at, end_at, config_json) VALUES (?,?,?,?,?,0,?,?,?,?)",
                id, merchantId, SHOP, type, title, status, startAt, endAt, configJson);
    }

    private void insertDish(Long id, Long categoryId, String name, int type, long price,
                            Long vipPrice, Long originPrice, int status, int soldOut, int sales, int sort) {
        jdbc.update("INSERT INTO dish (id, merchant_id, shop_id, category_id, name, type, price,"
                        + " vip_price, origin_price, monthly_sales, status, sold_out, sort)"
                        + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                id, merchantId, SHOP, categoryId, name, type, price, vipPrice, originPrice,
                sales, status, soldOut, sort);
    }

    private void insertCoupon(Long id, String name, int type, long faceValue, long threshold,
                              Long maxDiscount, long total, long issued, LocalDateTime endAt, int status) {
        jdbc.update("INSERT INTO coupon_template (id, merchant_id, name, type, face_value,"
                        + " threshold_amount, max_discount, total_quantity, issued_quantity, end_at, status)"
                        + " VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                id, merchantId, name, type, faceValue, threshold, maxDiscount, total, issued, endAt, status);
    }

    private BizException itemsReject(Long blockId) {
        return assertThrows(BizException.class, () -> homeBlockService.items(blockId));
    }
}
