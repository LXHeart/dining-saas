package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.dish.entity.ComboItem;
import com.dining.saas.module.dish.entity.Dish;
import com.dining.saas.module.dish.entity.DishCategory;
import com.dining.saas.module.dish.entity.DishSpec;
import com.dining.saas.module.dish.mapper.SkuStockMapper;
import com.dining.saas.module.dish.service.ComboService;
import com.dining.saas.module.dish.service.DishService;
import com.dining.saas.module.dish.service.SkuStockService;
import com.dining.saas.module.merchant.entity.Shop;
import com.dining.saas.module.merchant.service.ShopService;
import com.dining.saas.module.store.entity.BusinessHour;
import com.dining.saas.module.store.entity.HomeBlock;
import com.dining.saas.module.store.service.AdminHomeBlockService;
import com.dining.saas.module.store.service.BusinessHourService;
import com.dining.saas.module.store.service.HomeBlockService;
import com.dining.saas.module.table.entity.DiningTable;
import com.dining.saas.module.table.entity.TableArea;
import com.dining.saas.module.table.mapper.DiningTableMapper;
import com.dining.saas.module.table.service.TableConfigService;
import com.dining.saas.module.table.service.TableService;
import com.dining.saas.security.CurrentUser;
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
 * 菜品 / 区块 / 门店配置链路（D 组补全 + H01–H07 + S03–S09）—— 钉住最贵的几件事：
 *
 * <ol>
 *   <li><b>D15 日限量乐观锁</b>：两个店员同时改，后提交的必须被拒，
 *       否则限量数字与实际售卖对不上；扣减超卖由同一条 UPDATE 拦截；</li>
 *   <li><b>S09 删桌必须无进行中会话</b>：把还有客人的桌删了，这桌的账就再也找不到桌子头上；</li>
 *   <li><b>H02 定时上下线</b>：未到 start_at / 过了 end_at / 停用的区块，
 *       C 端（M07）一条都不能下发 —— 不是发给前端让它自己藏；</li>
 *   <li><b>套餐铁律</b>：vip_price 必须为空；构成 upsert（改数量不是撞唯一键报错）。</li>
 * </ol>
 */
@SpringBootTest
@DisplayName("菜品 / 首页区块 / 门店桌台配置（D 补全 + H01–H07 + S03–S09）")
class DishShopConfigFlowTest {

    private static final String MERCHANT_NO = "T0007";
    private static final long SHOP = 76001L;
    private static final long OPERATOR = 76901L;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private DishService dishService;
    @Autowired
    private ComboService comboService;
    @Autowired
    private SkuStockService skuStockService;
    @Autowired
    private SkuStockMapper skuStockMapper;
    @Autowired
    private AdminHomeBlockService adminBlockService;
    @Autowired
    private HomeBlockService homeBlockService;
    @Autowired
    private ShopService shopService;
    @Autowired private com.dining.saas.module.merchant.service.ShopResourceService resourceService;
    @Autowired private com.fasterxml.jackson.databind.ObjectMapper json;
    @Autowired
    private BusinessHourService businessHourService;
    @Autowired
    private TableConfigService tableConfigService;
    @Autowired private com.dining.saas.module.merchant.service.OpeningCoverageEntryGate tableEntryGate;
    @Autowired
    private TableService tableService;
    @Autowired
    private DiningTableMapper tableMapper;

    private Long merchantId;
    @Autowired private org.springframework.transaction.PlatformTransactionManager fixtureTransactions;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        UserContext.clear();

        jdbc.execute("DELETE FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'");
        jdbc.execute("INSERT INTO merchant (merchant_no, name, status) "
                + "VALUES ('" + MERCHANT_NO + "', '配置测试商户', 1)");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);
        jdbc.update("INSERT INTO shop (id, merchant_id, name, type, business_status, status)"
                + " VALUES (?,?,?,1,1,1)", SHOP, merchantId, "配置测试门店");

        FixtureEntitlements.active(jdbc,merchantId);
        login();
        TenantContext.setTenantId(merchantId);
    }

    @AfterEach
    void tearDown() {
        FixtureActors.cleanup(jdbc,merchantId);
        TenantContext.clear();
        UserContext.clear();
        jdbc.update("DELETE FROM home_block_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM home_block WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM sku_stock WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM sku WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM combo_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dish_spec WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dish WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dish_category WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM business_hour WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM refund_order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM refund_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM `order` WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_session WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_table WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM table_area WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM resource_request WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM admin_operation_log WHERE merchant_id = ?", merchantId);
        FixtureEntitlements.cleanup(jdbc,merchantId);
        FixtureShopCalendar.cleanup(jdbc,merchantId);
        jdbc.update("DELETE FROM shop_opening_evidence WHERE merchant_id=?",merchantId);
        jdbc.update("DELETE FROM shop WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
    }

    /* ==================== D03 / D06 / D13 菜品补全 ==================== */

    @Test
    @DisplayName("D06 详情一次拉全（菜品 + 规格 + SKU）；D03/D13 编辑只动传入字段")
    void dishDetailAndEdit() {
        try (var launch = com.dining.saas.module.merchant.service.OpeningMenuSyntheticLaunch.attach(tableEntryGate, jdbc)) {
        DishCategory cat = new DishCategory();
        cat.setShopId(SHOP);
        cat.setName("热菜");
        cat.setSort(1);
        Long catId = dishService.createCategory(cat);

        Dish dish = new Dish();
        dish.setShopId(SHOP);
        dish.setCategoryId(catId);
        dish.setName("辣子鸡");
        dish.setPrice(4800L);
        Long dishId = dishService.create(dish);

        DishSpec spec = new DishSpec();
        spec.setDishId(dishId);
        spec.setSpecGroup("辣度");
        spec.setSpecValue("微辣");
        spec.setPriceDelta(0L);
        Long specId = dishService.addSpec(spec);

        jdbc.update("INSERT INTO sku (id, merchant_id, dish_id, spec_signature, price_delta, status)"
                + " VALUES (?,?,?,?,0,1)", 76101L, merchantId, dishId, "");

        DishService.DishDetail detail = dishService.detail(dishId);
        assertEquals("辣子鸡", detail.dish().getName());
        assertEquals(1, detail.specs().size());
        assertEquals("微辣", detail.specs().get(0).getSpecValue());
        assertEquals(1, detail.skus().size());

        // D03：改名 + 排序
        DishCategory catEdit = new DishCategory();
        catEdit.setName("招牌热菜");
        catEdit.setSort(2);
        dishService.updateCategory(catId, catEdit);
        assertEquals("招牌热菜", jdbc.queryForObject(
                "SELECT name FROM dish_category WHERE id = ?", String.class, catId));

        // D13：改加价与排序
        DishSpec specEdit = new DishSpec();
        specEdit.setSpecGroup("辣度");
        specEdit.setSpecValue("特辣");
        specEdit.setPriceDelta(100L);
        specEdit.setSort(5);
        dishService.updateSpec(specId, specEdit);
        assertEquals(Long.valueOf(100L), jdbc.queryForObject(
                "SELECT price_delta FROM dish_spec WHERE id = ?", Long.class, specId));

        // 负加价拒绝
        DishSpec bad = new DishSpec();
        bad.setPriceDelta(-1L);
        BizException e = assertThrows(BizException.class,
                () -> dishService.updateSpec(specId, bad));
        assertEquals(1000, e.getCode());
        }
    }

    /* ==================== D15 日限量（乐观锁 + 超卖拦截） ==================== */

    @Test
    @DisplayName("D15 首次设量建记录；修改带旧 version 被拒；扣减超卖由条件 UPDATE 拦截")
    void skuStockOptimisticLock() {
        try (var launch = com.dining.saas.module.merchant.service.OpeningMenuSyntheticLaunch.attach(tableEntryGate, jdbc)) {
        // helper 建菜 + 一条 sku（固定 id 76110），返回的是 dishId —— setTotal 认 skuId
        final long skuId = 76110L;
        insertDishWithSku(skuId, "小龙虾");

        LocalDate today = LocalDate.now();
        // 首次设置（version 不传）
        SkuStockService.StockView v1 = skuStockService.setTotal(skuId, today, 50, null);
        assertEquals(50, v1.totalQty());
        assertEquals(0, v1.version());

        // 正常修改：带当前 version
        SkuStockService.StockView v2 = skuStockService.setTotal(skuId, today, 60, v1.version());
        assertEquals(60, v2.totalQty());
        assertEquals(1, v2.version());

        // 乐观锁：拿旧 version 提交必须拒绝（别人已改过）
        BizException stale = assertThrows(BizException.class,
                () -> skuStockService.setTotal(skuId, today, 999, v1.version()));
        assertEquals(3000, stale.getCode());

        // 已有记录但 version 缺省（前端没带）也拒绝，不允许绕过乐观锁
        BizException noVersion = assertThrows(BizException.class,
                () -> skuStockService.setTotal(skuId, today, 999, null));
        assertEquals(3000, noVersion.getCode());

        // 扣减：sold 55 后再扣 6 超过 total 60，0 行 = 售罄
        assertEquals(1, skuStockMapper.sell(skuId, today, 55));
        assertEquals(0, skuStockMapper.sell(skuId, today, 6));
        assertEquals(55, jdbc.queryForObject(
                "SELECT sold_qty FROM sku_stock WHERE sku_id = ?", Integer.class, skuId));

        // 放量后可继续卖；回补不越界
        skuStockService.setTotal(skuId, today, 80, 2);
        assertEquals(1, skuStockMapper.sell(skuId, today, 6));
        assertEquals(1, skuStockMapper.restock(skuId, today, 1));
        assertEquals(0, skuStockMapper.restock(skuId, today, 999));
        }
    }

    /* ==================== D16 / D19 套餐 ==================== */

    @Test
    @DisplayName("套餐铁律：vip_price 拒绝；构成 upsert 改数量不撞唯一键；嵌套套餐拒绝")
    void comboRules() {
        try (var launch = com.dining.saas.module.merchant.service.OpeningMenuSyntheticLaunch.attach(tableEntryGate, jdbc)) {
        Dish combo = new Dish();
        combo.setShopId(SHOP);
        combo.setName("双人套餐");
        combo.setPrice(9900L);
        combo.setVipPrice(8800L);
        BizException vip = assertThrows(BizException.class, () -> comboService.create(combo));
        assertEquals(3000, vip.getCode(), "套餐不叠加会员价（铁律 1）");

        combo.setVipPrice(null);
        Long comboId = comboService.create(combo);
        assertEquals(Integer.valueOf(2), jdbc.queryForObject(
                "SELECT type FROM dish WHERE id = ?", Integer.class, comboId));

        Long subId = insertDishWithSku(76120L, "宫保鸡丁");
        Long riceId = insertDishWithSku(76121L, "米饭");

        ComboItem item = new ComboItem();
        item.setDishId(subId);
        item.setQty(1);
        comboService.addItem(comboId, item);

        // D19：同一子菜品再次提交 = 更新数量（upsert），不是撞 uk_combo_dish 报错
        ComboItem again = new ComboItem();
        again.setDishId(subId);
        again.setQty(2);
        comboService.addItem(comboId, again);

        List<ComboItem> items = comboService.items(comboId);
        assertEquals(1, items.size(), "同一子菜品不产生第二行");
        assertEquals(2, items.get(0).getQty());

        // 嵌套套餐拒绝
        Dish anotherCombo = new Dish();
        anotherCombo.setShopId(SHOP);
        anotherCombo.setName("三人套餐");
        anotherCombo.setPrice(12900L);
        Long anotherId = comboService.create(anotherCombo);
        ComboItem nested = new ComboItem();
        nested.setDishId(anotherId);
        BizException nest = assertThrows(BizException.class,
                () -> comboService.addItem(comboId, nested));
        assertEquals(3000, nest.getCode());

        // D17：套餐编辑不允许带 vip_price；单品不能走套餐编辑
        Dish edit = new Dish();
        edit.setName("双人套餐（升级）");
        edit.setVipPrice(1L);
        BizException editVip = assertThrows(BizException.class,
                () -> comboService.update(comboId, edit));
        assertEquals(3000, editVip.getCode());

        Dish editOk = new Dish();
        editOk.setName("双人套餐（升级）");
        comboService.update(comboId, editOk);
        assertEquals("双人套餐（升级）", jdbc.queryForObject(
                "SELECT name FROM dish WHERE id = ?", String.class, comboId));

        BizException notCombo = assertThrows(BizException.class,
                () -> comboService.update(riceId, editOk));
        assertEquals(3000, notCombo.getCode());

        // 空套餐不能售（下单展开时拒绝，expand 是订单链路的门）
        BizException empty = assertThrows(BizException.class, () -> comboService.expand(anotherId));
        assertEquals(3000, empty.getCode());
        }
    }

    /* ==================== H01–H07 首页区块 ==================== */

    @Test
    @DisplayName("H02 定时上下线落库；未上线/停用的区块 C 端不下发（服务端过滤）")
    void homeBlockScheduledWindow() {
        Long onlineId = createBlock(1, "午市 banner", LocalDateTime.now().minusHours(1), null);
        Long futureId = createBlock(3, "晚市推荐", LocalDateTime.now().plusHours(2), null);
        Long expiredId = createBlock(2, "过期套餐位", null, LocalDateTime.now().minusHours(1));
        Long disabledId = createBlock(4, "停用领券位", null, null);
        jdbc.update("UPDATE home_block SET status = 0 WHERE id = ?", disabledId);

        List<HomeBlockService.BlockVO> visible = homeBlockService.blocks(SHOP);
        List<Long> visibleIds = visible.stream().map(v -> Long.valueOf(v.blockId())).toList();
        assertTrue(visibleIds.contains(onlineId), "在线区块必须下发");
        assertFalse(visibleIds.contains(futureId), "未到 start_at 的区块不能提前下发");
        assertFalse(visibleIds.contains(expiredId), "过了 end_at 的区块不能继续下发");
        assertFalse(visibleIds.contains(disabledId), "停用区块不能下发");

        // H01：管理端看得到全部 4 个，并正确标注 online
        List<AdminHomeBlockService.BlockAdminVO> all = adminBlockService.blocks(SHOP);
        assertEquals(4, all.size());
        assertTrue(byId(all, onlineId).online());
        assertFalse(byId(all, futureId).online());
        assertFalse(byId(all, expiredId).online());
        assertFalse(byId(all, disabledId).online());
        assertEquals(0, byId(all, onlineId).itemCount());

        // 定时窗口倒挂拒绝
        HomeBlock bad = newBlock(1, "倒挂", LocalDateTime.now().plusHours(2), LocalDateTime.now());
        BizException e = assertThrows(BizException.class, () -> adminBlockService.create(bad));
        assertEquals(1000, e.getCode());
    }

    @Test
    @DisplayName("H05 设置内容：全量替换、引用校验；H06 上下移；H07 启停即时生效")
    void homeBlockItemsSortAndStatus() {
        try (var launch = com.dining.saas.module.merchant.service.OpeningMenuSyntheticLaunch.attach(tableEntryGate, jdbc)) {
        Long blockId = createBlock(3, "今日推荐", null, null);
        Long dishA = insertDishWithSku(76130L, "水煮鱼");
        Long dishB = insertDishWithSku(76131L, "毛血旺");

        // 引用不存在的菜品拒绝
        BizException badRef = assertThrows(BizException.class, () -> adminBlockService.setItems(
                blockId, List.of(new AdminHomeBlockService.ItemInput(1, 999999999L, null))));
        assertEquals(2003, badRef.getCode(), "未知或不可访问引用使用同一拒绝，避免暴露归属");

        adminBlockService.setItems(blockId, List.of(
                new AdminHomeBlockService.ItemInput(1, dishA, 1),
                new AdminHomeBlockService.ItemInput(1, dishB, 2)));
        assertEquals(2, homeBlockService.items(blockId).size());

        // 全量替换：再提交一条，旧的清掉
        adminBlockService.setItems(blockId, List.of(
                new AdminHomeBlockService.ItemInput(1, dishA, 1)));
        List<HomeBlockService.ItemVO> after = homeBlockService.items(blockId);
        assertEquals(1, after.size());
        assertEquals(String.valueOf(dishA), after.get(0).refId());

        // H07：停用后 C 端 items 拒绝（内容已下架）
        adminBlockService.setStatus(blockId, 0);
        BizException offline = assertThrows(BizException.class,
                () -> homeBlockService.items(blockId));
        assertEquals(3000, offline.getCode());
        adminBlockService.setStatus(blockId, 1);
        assertEquals(1, homeBlockService.items(blockId).size());

        // H06：三个区块，中间的上移一位
        Long b1 = createBlock(5, "储值入口", null, null);
        Long b3 = createBlock(4, "领券位", null, null);
        jdbc.update("UPDATE home_block SET sort = 1 WHERE id = ?", blockId);
        jdbc.update("UPDATE home_block SET sort = 0 WHERE id = ?", b1);
        jdbc.update("UPDATE home_block SET sort = 2 WHERE id = ?", b3);

        List<Long> order = adminBlockService.move(blockId, "up").stream()
                .map(AdminHomeBlockService.BlockAdminVO::id).toList();
        assertEquals(List.of(blockId, b1, b3), order, "上移后 blockId 排到最前");

        // 已在顶部再上移拒绝
        BizException top = assertThrows(BizException.class,
                () -> adminBlockService.move(blockId, "up"));
        assertEquals(3000, top.getCode());

        // H04：删除区块连带内容项
        adminBlockService.delete(blockId);
        assertEquals(0, countItems(blockId), "区块删了内容项不能留孤儿数据");
        // queryForObject 无行时抛 EmptyResultDataAccessException，用计数断言删除
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM home_block WHERE id = ?", Integer.class, blockId));
        }
    }

    /* ==================== S03 / S04 门店与营业时段 ==================== */

    @Test
    @DisplayName("S03 编辑门店只动传入字段；S04 营业时段全量替换且跨夜合法")
    void shopEditAndBusinessHours() {
        try (var launch = com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attachLegacy(tableEntryGate, jdbc)) {
        Shop edit = new Shop();
        edit.setName("配置测试门店（改名）");
        edit.setProvince("广东省");
        edit.setCity("广州市");

        var patch=json.createObjectNode().put("name",edit.getName()).put("province",edit.getProvince()).put("city",edit.getCity());
        var command=json.createObjectNode().put("contractVersion",2).put("requestId","compat-edit").put("expectedVersion","0").put("reason","原配置测试转v2");command.set("patch",patch);
        resourceService.update(SHOP,com.dining.saas.module.merchant.dto.ShopResourceInput.parse(command.toString(),"UPDATE",null));

        Shop after = shopService.detail(SHOP);
        assertEquals("配置测试门店（改名）", after.getName());
        assertEquals("广州市", after.getCity());
        assertEquals(Integer.valueOf(1), after.getBusinessStatus(), "未传字段不动");

        // S04：保存两条（含跨夜 21:00–02:00）
        BusinessHour h1 = new BusinessHour();
        h1.setDayType(8);
        h1.setOpenTime("09:00");
        h1.setCloseTime("14:00");
        BusinessHour h2 = new BusinessHour();
        h2.setDayType(9);
        h2.setOpenTime("21:00");
        h2.setCloseTime("02:00");
        saveResourceHours("compat-two", "1", List.of(h1,h2));

        List<BusinessHour> hours = businessHourService.list(SHOP);
        assertEquals(2, hours.size());
        assertTrue(hours.stream().anyMatch(
                h -> "21:00".equals(h.getOpenTime()) && "02:00".equals(h.getCloseTime())),
                "跨夜时段（close < open）是合法配置");

        // 全量替换：再存一条，旧的没了
        BusinessHour only = new BusinessHour();
        only.setDayType(1);
        only.setOpenTime("10:00");
        only.setCloseTime("20:00");
        saveResourceHours("compat-one", "2", List.of(only));
        assertEquals(1, businessHourService.list(SHOP).size());

        // 非法时间格式 / 相同开关时间拒绝
        BusinessHour badFormat = new BusinessHour();
        badFormat.setDayType(1);
        badFormat.setOpenTime("9:00");
        badFormat.setCloseTime("20:00");
        assertEquals(1000, assertThrows(BizException.class,
                () -> saveResourceHours("compat-bad", "3", List.of(badFormat))).getCode());

        BusinessHour same = new BusinessHour();
        same.setDayType(1);
        same.setOpenTime("10:00");
        same.setCloseTime("10:00");
        assertEquals(1000, assertThrows(BizException.class,
                () -> saveResourceHours("compat-same", "3", List.of(same))).getCode());
        }
    }

    void saveResourceHours(String key,String version,List<BusinessHour> hours){
        var command=json.createObjectNode().put("contractVersion",2).put("requestId",key).put("expectedVersion",version).put("reason","原时段测试转v2");
        var rows=command.putArray("hours");for(var h:hours)rows.addObject().put("dayType",h.getDayType()).put("openTime",h.getOpenTime()).put("closeTime",h.getCloseTime());
        resourceService.saveHours(SHOP,com.dining.saas.module.merchant.dto.ShopResourceInput.parse(command.toString(),"HOURS",null));
    }

    /* ==================== S05–S09 区域与桌台 ==================== */

    @Test
    @DisplayName("S07 建桌生成 16 位桌码（仅创建时回显）；同店桌号查重")
    void createTableWithQrToken() {
        try(var launch=com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attachLegacy(tableEntryGate,jdbc)) {
        TableArea hall = new TableArea();
        hall.setShopId(SHOP);
        hall.setName("大厅");
        hall.setId(tableConfigService.createArea(hall)); // command copies input; use the returned ID
        TableConfigService.CreateTableResult r = tableConfigService.createTable(table(hall.getId(), "A01", 4));

        assertNotNull(r.qrToken());
        assertEquals(16, r.qrToken().length(), "桌码 16 位随机串");
        assertEquals(r.qrToken(), tableMapper.selectById(r.tableId()).getQrToken());
        assertEquals(Integer.valueOf(0), tableMapper.selectById(r.tableId()).getStatus());

        // 同店重复桌号拒绝（uk_merchant_shop_table 兜底并发）
        BizException dup = assertThrows(BizException.class,
                () -> tableConfigService.createTable(table(hall.getId(), "A01", 4)));
        assertEquals(3000, dup.getCode());

        // S08：改桌号 / 座位 / 区域；桌码不变
        TableArea room = new TableArea();
        room.setShopId(SHOP);
        room.setName("包间");
        room.setId(tableConfigService.createArea(room));
        DiningTable edit = new DiningTable();
        edit.setAreaId(room.getId());
        edit.setTableNo("B01");
        edit.setSeats(8);
        tableConfigService.updateTable(r.tableId(), edit);
        DiningTable updated = tableMapper.selectById(r.tableId());
        assertEquals("B01", updated.getTableNo());
        assertEquals(8, updated.getSeats());
        assertEquals(room.getId(), updated.getAreaId());
        assertEquals(r.qrToken(), updated.getQrToken(), "编辑桌台不允许动桌码（重置走 T06）");

        // S05：区域列表含两个区域
        assertEquals(2, tableConfigService.areas(SHOP).size());
        }
    }

    @Test
    @DisplayName("S06 区域名收严（AD-11）：含逗号/控制字符 1000 拒绝，正常名不受影响")
    void createAreaRejectsCommaAndControlChars() {
        try(var launch=com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attachLegacy(tableEntryGate,jdbc)) {
        // 反例一：逗号 —— 与批量 zones 逗号分隔语法冲突（显式勾选必被拆散）
        TableArea comma = new TableArea();
        comma.setShopId(SHOP);
        comma.setName("大厅,东侧");
        BizException e1 = assertThrows(BizException.class,
                () -> tableConfigService.createArea(comma));
        assertEquals(1000, e1.getCode());
        assertTrue(e1.getMessage().contains("逗号"), "拒绝文案点名逗号：" + e1.getMessage());

        // 反例二：控制字符（CRLF 可伪造 biz-reject 日志行）
        TableArea crlf = new TableArea();
        crlf.setShopId(SHOP);
        crlf.setName("大厅\n二楼");
        BizException e2 = assertThrows(BizException.class,
                () -> tableConfigService.createArea(crlf));
        assertEquals(1000, e2.getCode());
        assertTrue(e2.getMessage().contains("控制字符"));

        // 正常名行为不变：短横/中文/空格原样入库
        TableArea normal = new TableArea();
        normal.setShopId(SHOP);
        normal.setName("A区-外场 一层");
        normal.setId(tableConfigService.createArea(normal));
        assertEquals("A区-外场 一层", jdbc.queryForObject(
                "SELECT name FROM table_area WHERE id = ?", String.class, normal.getId()));
        }
    }

    @Test
    @DisplayName("S09 删桌校验：有进行中会话拒绝；结账清台后可删")
    void deleteTableRequiresNoActiveSession() {
        try(var launch=com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attachLegacy(tableEntryGate,jdbc)) {
        FixtureShopOpening.opened(jdbc,fixtureTransactions,merchantId,SHOP,SHOP+1000);
        FixtureShopCalendar.set(jdbc,fixtureTransactions,merchantId,SHOP,FixtureShopCalendar.allDay());
        TableConfigService.CreateTableResult r =
                tableConfigService.createTable(table(null, "C01", 2));

        // 开台（建进行中会话）
        TableService.OpenResult open = tableService.open(new TableService.OpenRequest(r.tableId(), 2));
        BizException busy = assertThrows(BizException.class,
                () -> tableConfigService.deleteTable(r.tableId()));
        assertEquals(3000, busy.getCode());
        assertNotNull(tableMapper.selectById(r.tableId()), "被拒绝的删除不能把桌弄没");

        // 会话结账（status=2）→ 可删（table.session_id 虽挂着，但会话已非用餐中）
        jdbc.update("UPDATE dining_session SET status = 2, closed_at = NOW(3) WHERE session_no = ?",
                open.sessionNo());
        assertDoesNotThrow(() -> tableConfigService.deleteTable(r.tableId()));
        assertNull(tableMapper.selectById(r.tableId()));
        }
    }

    @Test
    @DisplayName("S07/S08 座位数校验（E2E-BUG-OPEN-03 / D-FIX-04a）：显式非正整数 1001+零写入；null 缺省 4 / 不改列；正整数不回归")
    void seatsExplicitNonPositiveRejected() {
        try(var launch=com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attachLegacy(tableEntryGate,jdbc)) {
        TableArea hall = new TableArea();
        hall.setShopId(SHOP);
        hall.setName("座位校验大厅");
        hall.setId(tableConfigService.createArea(hall));

        long rowsBefore = tableRows();
        // 建桌：显式 -1 / 0 → 1001，且 DB 零写入（AD-15 写前写后计数对照）
        assertEquals(1001, assertThrows(BizException.class,
                () -> tableConfigService.createTable(tableInt(hall.getId(), "NEG-01", -1))).getCode(),
                "显式负座位数必须 1001，不得静默取默认 4");
        assertEquals(1001, assertThrows(BizException.class,
                () -> tableConfigService.createTable(tableInt(hall.getId(), "NEG-02", 0))).getCode(),
                "显式 0 座位必须 1001");
        assertEquals(rowsBefore, tableRows(), "显式非正整数建桌被拒时 DB 零写入");

        // 建桌：null 缺省 → 4（设计语义保留，不回归）
        TableConfigService.CreateTableResult dflt =
                tableConfigService.createTable(tableInt(hall.getId(), "OK-01", null));
        assertEquals(Integer.valueOf(4), tableMapper.selectById(dflt.tableId()).getSeats(), "缺省座位数=4");

        // 建桌：正整数正常
        TableConfigService.CreateTableResult six =
                tableConfigService.createTable(tableInt(hall.getId(), "OK-02", 6));
        assertEquals(Integer.valueOf(6), tableMapper.selectById(six.tableId()).getSeats());

        long rowsAfterCreate = tableRows();

        // 改桌：显式 -1 → 1001，落库值与行数均不变（不透传非正值）
        assertEquals(1001, assertThrows(BizException.class,
                () -> tableConfigService.updateTable(six.tableId(), tableInt(null, null, -1))).getCode());
        assertEquals(Integer.valueOf(6), tableMapper.selectById(six.tableId()).getSeats(), "拒绝改桌不得透传非正值落库");
        assertEquals(rowsAfterCreate, tableRows(), "拒绝改桌 DB 零写入");

        // 改桌：seats=null → 不改该列（同请求其他字段照常生效，非空 SET 兜住空 UPDATE）
        DiningTable touch = new DiningTable();
        touch.setTableNo("OK-02B");
        tableConfigService.updateTable(six.tableId(), touch);
        DiningTable renamed = tableMapper.selectById(six.tableId());
        assertEquals("OK-02B", renamed.getTableNo(), "seats=null 不阻断其他字段更新");
        assertEquals(Integer.valueOf(6), renamed.getSeats(), "seats=null 不改该列（MyBatis-Plus null-skip）");

        // 改桌：正整数正常
        DiningTable edit = new DiningTable();
        edit.setSeats(10);
        tableConfigService.updateTable(six.tableId(), edit);
        assertEquals(Integer.valueOf(10), tableMapper.selectById(six.tableId()).getSeats());
        }
    }

    /* ==================== helpers ==================== */

    private Long insertDishWithSku(long skuId, String name) {
        Dish d = new Dish();
        d.setShopId(SHOP);
        d.setName(name);
        d.setPrice(2800L);
        d.setType(1);
        Long dishId = dishService.create(d);
        jdbc.update("INSERT INTO sku (id, merchant_id, dish_id, spec_signature, price_delta, status)"
                + " VALUES (?,?,?,?,0,1)", skuId, merchantId, dishId, "");
        return dishId;
    }

    private Long createBlock(int type, String title, LocalDateTime startAt, LocalDateTime endAt) {
        HomeBlock b = new HomeBlock();
        b.setShopId(SHOP);
        b.setType(type);
        b.setTitle(title);
        b.setStartAt(startAt);
        b.setEndAt(endAt);
        return adminBlockService.create(b);
    }

    private HomeBlock newBlock(int type, String title, LocalDateTime startAt, LocalDateTime endAt) {
        HomeBlock b = new HomeBlock();
        b.setShopId(SHOP);
        b.setType(type);
        b.setTitle(title);
        b.setStartAt(startAt);
        b.setEndAt(endAt);
        return b;
    }

    private AdminHomeBlockService.BlockAdminVO byId(
            List<AdminHomeBlockService.BlockAdminVO> list, Long id) {
        return list.stream().filter(v -> v.id().equals(id)).findFirst().orElseThrow();
    }

    private long countItems(Long blockId) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM home_block_item WHERE block_id = ?", Long.class, blockId);
    }

    private DiningTable table(Long areaId, String tableNo, int seats) {
        DiningTable t = new DiningTable();
        t.setShopId(SHOP);
        t.setAreaId(areaId);
        t.setTableNo(tableNo);
        t.setSeats(seats);
        return t;
    }

    /** 同 {@link #table(Long, String, int)}，但 seats 为包装类型，可传 null 验证缺省语义（E2E-BUG-OPEN-03 定向） */
    private DiningTable tableInt(Long areaId, String tableNo, Integer seats) {
        DiningTable t = new DiningTable();
        t.setShopId(SHOP);
        t.setAreaId(areaId);
        t.setTableNo(tableNo);
        t.setSeats(seats);
        return t;
    }

    /** 本店 dining_table 行数（E2E-BUG-OPEN-03 零写入断言用，AD-15 写前写后对照） */
    private long tableRows() {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM dining_table WHERE shop_id = ?", Long.class, SHOP);
        return n == null ? 0 : n;
    }

    private void login() {
        FixtureActors.admin(jdbc,merchantId,OPERATOR);
    }
}
