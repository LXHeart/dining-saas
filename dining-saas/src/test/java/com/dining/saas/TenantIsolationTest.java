package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.merchant.entity.Shop;
import com.dining.saas.module.merchant.mapper.ShopMapper;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 租户隔离集成测试 —— 连真实 MySQL，验证 SQL 里真的带了 {@code merchant_id}。
 *
 * <p>这是整个多商家架构的核心承诺：
 * <b>一个商户永远看不到另一个商户的数据</b>。它必须是被验证过的，而不是"看起来对"。
 *
 * <p>运行方式：需要本地 MySQL 已执行 {@code 点餐SaaS系统-DDL-v4.sql}，
 * 见 README 的「跑集成测试」。
 */
@SpringBootTest
@DisplayName("多租户隔离")
class TenantIsolationTest {

    private static final long M1 = 998418900L;
    private static final long M2 = 998418901L;
    private static final long S1=998418910L,S2=998418911L,S3=998418912L;

    @Autowired
    private ShopMapper shopMapper;
    @Autowired
    private JdbcTemplate jdbc;

    private final java.util.Map<Long,Shop> ownedShops=new java.util.LinkedHashMap<>();
    private boolean ownParents;

    @BeforeEach
    void prepare() {
        TenantContext.clear();
        // 用原生 SQL 造数据，绕开 MyBatis 拦截器（否则测试数据会被租户条件挡住）
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id IN (?,?) OR merchant_no IN ('TEST_ISOLATION_C1_A','TEST_ISOLATION_C1_B')",Integer.class,M1,M2),"fixture collision; inspect before cleanup");
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM shop WHERE id IN (?,?,?) OR merchant_id IN (?,?)",Integer.class,S1,S2,S3,M1,M2),"fixture collision; preserve prior rows");
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'TEST_ISOLATION_C1_A','租户隔离合成A',0),(?,'TEST_ISOLATION_C1_B','租户隔离合成B',0)",M1,M2);
        ownParents=true;
        insertRaw(S1, M1, "甲商户-中关村店");
        insertRaw(S2, M1, "甲商户-望京店");
        insertRaw(S3, M2, "乙商户-南京西路店");
    }

    @AfterEach
    void cleanContext() {
        TenantContext.clear();
        cleanFixture();
    }
    private void cleanFixture(){
        if(!ownParents)return;
        var references=jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='shop_id'",String.class);
        for(var shop:ownedShops.values()){
            for(String table:references){assertTrue(table.matches("[a-z_]+"));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM `"+table+"` WHERE shop_id=?",Integer.class,shop.getId()),"unexpected external fixture reference: "+table);}
            assertEquals(1,jdbc.update("DELETE FROM shop WHERE id=? AND merchant_id=? AND name=?",shop.getId(),shop.getMerchantId(),shop.getName()));
        }
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM shop WHERE merchant_id IN (?,?)",Integer.class,M1,M2));
        assertEquals(2,jdbc.update("DELETE FROM merchant WHERE id IN (?,?) AND merchant_no IN ('TEST_ISOLATION_C1_A','TEST_ISOLATION_C1_B')",M1,M2));
        ownParents=false;ownedShops.clear();
    }

    private void insertRaw(long id, long merchantId, String name) {
        jdbc.update("INSERT INTO shop (id, merchant_id, name, type, status, business_status)"
                        + " VALUES (?,?,?,1,1,1)",
                id, merchantId, name);
        Shop own=new Shop();own.setId(id);own.setMerchantId(merchantId);own.setName(name);ownedShops.put(id,own);
    }

    @Test
    @DisplayName("查询自动注入商户条件：每个商户只看得到自己的门店")
    void queryInjectsTenantCondition() {
        TenantContext.setTenantId(M1);
        List<Shop> shops = shopMapper.selectList(null);

        assertEquals(2, shops.size(), "甲商户应有 2 家店");
        assertTrue(shops.stream().allMatch(s -> M1 == s.getMerchantId()),
                "出现了不属于本商户的数据 —— 这就是串号");
        assertTrue(shops.stream().noneMatch(s -> "乙商户-南京西路店".equals(s.getName())),
                "看到了别的商户的数据");

        TenantContext.setTenantId(M2);
        List<Shop> shops2 = shopMapper.selectList(null);
        assertEquals(1, shops2.size(), "乙商户应有 1 家店");
        assertEquals(M2, shops2.get(0).getMerchantId());
    }

    @Test
    @DisplayName("按主键查询同样受隔离保护")
    void selectByIdIsProtected() {
        TenantContext.setTenantId(M2);
        // id=1 属于甲商户，在乙商户上下文下必须查不到
        assertNull(shopMapper.selectById(S1));
        // id=3 属于乙商户，能查到
        assertNotNull(shopMapper.selectById(S3));
    }

    @Test
    @DisplayName("缺少租户上下文时查询必须报错，绝不静默放全表")
    void missingTenantThrows() {
        TenantContext.clear();
        Exception thrown = assertThrows(Exception.class, () -> shopMapper.selectList(null),
                "没有租户上下文却查出了数据，是灾难性的");

        // MyBatis 会把异常包一层，所以要往根因里找，确认它确实是被"缺租户"拦下来的
        Throwable root = thrown;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        assertTrue(root instanceof BizException,
                "根因应当是 BizException(租户上下文缺失)，实际是: " + root.getClass().getName());
        assertTrue(root.getMessage().contains("租户"),
                "异常信息应当说清楚是租户问题，实际是: " + root.getMessage());
    }

    @Test
    @DisplayName("平台层跳过租户后可跨商户查询")
    void skipTenantSeesAll() {
        TenantContext.setSkip(true);
        List<Shop> all = shopMapper.selectList(null);
        assertTrue(all.size() >= 3, "SkipTenant 应当看到全部 3 家门店");

        // 只断言「两家测试商户都看得见」：种子库里还有别的商户，数门店/数商户的精确值都不稳
        java.util.Set<Long> merchants = all.stream().map(Shop::getMerchantId)
                .collect(java.util.stream.Collectors.toSet());
        assertTrue(merchants.contains(M1) && merchants.contains(M2),
                "SkipTenant 应同时看到 M1 与 M2 两家商户的门店，实际=" + merchants);
    }

    @Test
    @DisplayName("新增时自动填充商户号，客户端伪造无效")
    void insertFillsTenant() {
        TenantContext.setTenantId(M1);
        Shop shop = new Shop();
        shop.setName("自动填充测试店");
        shopMapper.insert(shop);
        ownedShops.put(shop.getId(),shop);

        assertNotNull(shop.getId(), "雪花 ID 应自动生成");
        assertEquals(M1, shop.getMerchantId(), "merchant_id 应由框架填充");

        // 回到"另一个商户"上下文，这条数据应当不可见
        TenantContext.setTenantId(M2);
        assertNull(shopMapper.selectById(shop.getId()));
    }

    @Test
    @DisplayName("更新与删除同样带租户条件")
    void updateAndDeleteAreProtected() {
        TenantContext.setTenantId(M2);

        // 试图把乙商户的店名改掉（id=1 是甲商户的），修改行数必须是 0
        Shop cross = new Shop();
        cross.setId(S1);
        cross.setName("被越权修改的名字");
        assertEquals(0, shopMapper.updateById(cross), "跨商户更新必须影响 0 行");

        assertEquals(0, shopMapper.deleteById(S1), "跨商户删除必须影响 0 行");

        // 确认甲商户的数据没被改动
        TenantContext.setTenantId(M1);
        assertEquals("甲商户-中关村店", shopMapper.selectById(S1).getName());
    }
}
