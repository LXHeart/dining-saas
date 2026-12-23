package com.dining.saas.module.merchant.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.dining.saas.common.BizException;
import com.dining.saas.common.PageResult;
import com.dining.saas.common.ResultCode;
import com.dining.saas.module.merchant.entity.Shop;
import com.dining.saas.module.merchant.mapper.ShopMapper;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Objects;

/**
 * 门店服务 —— <b>演示租户隔离的正确写法</b>。
 *
 * <p>注意这里<b>没有任何一处手写 {@code merchant_id}</b> ：
 * 查询条件由 {@code TenantLineInnerInterceptor} 自动注入，
 * 新增时由 {@code FillMetaObjectHandler} 自动填充。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ShopService {

    private final com.dining.saas.module.entitlement.service.EntitlementAdmission admission;
    private final ShopMapper shopMapper;
    private final com.dining.saas.security.ShopScopeResolver scopes;

    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final ShopQuotaReader quotaReader;
    public record Option(Long id,String name,String lifecycle) {}
    @org.springframework.transaction.annotation.Transactional(rollbackFor=Exception.class,isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public java.util.List<Option> options() {
        long tenant=TenantContext.getTenantId();
        boolean guarded=!jdbc.query("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR SHARE",(r,n)->r.getLong(1),tenant).isEmpty();
        var statuses=jdbc.query("SELECT status FROM merchant WHERE id=? FOR SHARE",(r,n)->r.getObject(1,Integer.class),tenant);
        if(statuses.size()!=1 || !com.dining.saas.security.MerchantAccess.permitsOrdinaryIdentity(statuses.get(0)))throw new BizException(ResultCode.UNAUTHORIZED);
        var scope=scopes.resolve(com.dining.saas.security.UserContext.get());var usage=quotaReader.read(tenant,guarded);
        return shopMapper.selectList(scope.restrict(new LambdaQueryWrapper<Shop>().orderByAsc(Shop::getId),Shop::getId))
                .stream().map(s->new Option(s.getId(),s.getName(),usage.lifecycles().getOrDefault(s.getId(),"UNVERIFIED"))).toList();
    }

    public PageResult<Shop> list(long page, long pageSize) {
        IPage<Shop> p = new Page<>(page, pageSize);
        IPage<Shop> res = shopMapper.selectPage(p,
                scopes.current().restrict(new LambdaQueryWrapper<Shop>().orderByAsc(Shop::getId),Shop::getId));
        return PageResult.of(res.getCurrent(), res.getSize(), res.getTotal(), res.getRecords());
    }

    /**
     * 按 ID 查询后必须回验租户 —— <b>越权校验兜底</b>。
     *
     * <p>拦截器已经加了条件，理论上查不到别家的数据。但这层校验是最后一道防线：
     * 万一哪天有人写了 raw SQL 绕过了插件，这里还能挡住。多租户系统值得多花这三行。
     */
    public Shop detail(Long id) {
        scopes.current().require(id);
        Shop shop = shopMapper.selectById(id);
        if (shop == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "门店不存在");
        }
        if (!Objects.equals(shop.getMerchantId(), TenantContext.getTenantId())) {
            log.error("!!! 越权访问：shop={} 属于商户 {}, 当前商户 {}",
                    id, shop.getMerchantId(), TenantContext.peekTenantId());
            throw new BizException(ResultCode.OVER_PERMISSION);
        }
        return shop;
    }

    public Long create(Shop input){throw new BizException(3013,"旧门店写入方式已停用，请使用v2并先核对原申请");}
    public void update(Long id,Shop input){throw new BizException(3013,"旧门店写入方式已停用，请使用v2版本校验");}
}
