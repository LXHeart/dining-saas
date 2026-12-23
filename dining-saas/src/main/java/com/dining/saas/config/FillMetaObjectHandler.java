package com.dining.saas.config;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.core.handlers.MetaObjectHandler;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.ibatis.reflection.MetaObject;
import org.springframework.stereotype.Component;

/**
 * 自动填充：id（雪花）与 merchantId（租户）。
 *
 * <p>为什么不在业务代码里 set：人会忘。忘了 id 就是主键冲突，忘了 merchantId 就是串号。
 * 交给框架填，至少保证"有"。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FillMetaObjectHandler implements MetaObjectHandler {

    private final IdGenerator idGenerator;

    @Override
    public void insertFill(MetaObject metaObject) {
        // 主键：用非严格填充 fillStrategy。
        // strictInsertFill 依赖 @TableField(fill = INSERT) 声明且受 MP 版本策略影响，
        // 一旦静默跳过，表现就是 "Column 'id' cannot be null" —— 很难查。这里确定性更好。
        Object id = getFieldValByName("id", metaObject);
        if (id == null && !isAutoIncrement(metaObject)) {
            fillStrategy(metaObject, "id", idGenerator.nextId());
        }

        // 租户：同样强制填充，防止客户端伪造或代码漏写导致串号
        Long tenantId = TenantContext.peekTenantId();
        Object merchantId = getFieldValByName("merchantId", metaObject);
        if (merchantId == null && tenantId != null) {
            fillStrategy(metaObject, "merchantId", tenantId);
        }
    }

    @Override
    public void updateFill(MetaObject metaObject) {
        // 不做自动更新填充：updated_at 由数据库 ON UPDATE 维护
    }

    /**
     * 数据库自增主键的表<b>不能</b>填雪花 —— 会直接把自增序列冲乱。
     *
     * <p>目前只有 {@code merchant} 是自增（为满足"自家门店 = merchant_id = 1"的约定，
     * 见方案 9.1 第 4 条）。这条判断是通用的：将来再有自增表也不会踩坑。
     */
    private boolean isAutoIncrement(MetaObject metaObject) {
        Object original = metaObject.getOriginalObject();
        if (original == null) {
            return false;
        }
        TableInfo tableInfo = TableInfoHelper.getTableInfo(original.getClass());
        return tableInfo != null && tableInfo.getIdType() == IdType.AUTO;
    }
}
