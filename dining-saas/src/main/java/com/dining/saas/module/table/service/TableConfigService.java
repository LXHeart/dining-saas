package com.dining.saas.module.table.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.merchant.mapper.ShopMapper;
import com.dining.saas.module.table.entity.DiningSession;
import com.dining.saas.module.table.entity.DiningTable;
import com.dining.saas.module.table.entity.TableArea;
import com.dining.saas.module.table.mapper.DiningSessionMapper;
import com.dining.saas.module.table.mapper.DiningTableMapper;
import com.dining.saas.module.table.mapper.TableAreaMapper;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.util.List;
import java.util.Objects;

/**
 * 桌台与区域 · 配置侧（接口清单 S05–S09）。
 *
 * <p>与 {@link TableService}（T 组<b>运营操作</b>：开台 / 并台 / 转台 / 清台）相对，
 * 这里是<b>开店配置</b>：建区域、建桌、改桌、删桌 —— 动的是桌子本身。
 *
 * <p>{@code qr_token} 是桌码机密：建桌时生成一次，编辑（S08）<b>永不改也不回显</b>，
 * 泄露靠 T06 重置止血。删除（S09）必须校验<b>无进行中会话</b> ——
 * 把还有客人的桌删了，这桌的账就再也找不到桌子头上。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TableConfigService {

    /** 会话：1 用餐中 */
    private static final int S_DINING = 1;

    private final TableAreaMapper areaMapper;
    private final DiningTableMapper tableMapper;
    private final DiningSessionMapper sessionMapper;
    private final ShopMapper shopMapper;
    private final com.dining.saas.security.ShopScopeResolver scopes;
    private final IdGenerator idGenerator;
    private final com.dining.saas.module.merchant.service.OpeningTableWriterTx tableWriter;

    private final SecureRandom random = new SecureRandom();

    /** Configuration fields only; operational sessions and QR credentials have separate permissions. */
    public record TableConfigView(Long tableId, Long shopId, Long areaId, String tableNo, Integer seats, Integer status) {}

    public List<TableConfigView> tables(Long shopId) {
        requireShop(shopId);
        return tableMapper.selectList(new LambdaQueryWrapper<DiningTable>()
                        .eq(DiningTable::getShopId, shopId).orderByAsc(DiningTable::getId))
                .stream().map(table -> new TableConfigView(table.getId(), table.getShopId(), table.getAreaId(),
                        table.getTableNo(), table.getSeats(), table.getStatus())).toList();
    }

    /* ==================== S05 区域列表 ==================== */

    public List<TableArea> areas(Long shopId) {
        requireShop(shopId);
        return areaMapper.selectList(new LambdaQueryWrapper<TableArea>()
                .eq(TableArea::getShopId, shopId)
                .orderByAsc(TableArea::getSort));
    }

    /* ==================== S06 新建区域 ==================== */

    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.SUPPORTS)
    public Long createArea(TableArea area) {return tableWriter.createArea(area,this::createAreaWork);}
    private Long createAreaWork(TableArea area) {
        scopes.requireWrite("account:manage").require(area.getShopId());
        requireShop(area.getShopId());
        if (area.getName() == null || area.getName().isBlank()) {
            throw new BizException(ResultCode.PARAM_MISSING, "区域名称不能为空");
        }
        // AD-11（correct-12 + security-02）：区域名与批量打包 zones 的逗号分隔语法共享
        // 命名空间 —— 含逗号的名字显式勾选必被拆散 → 1000「区域不存在」，创建入口直接
        // 拒绝（与 zones 参数解析语义一致）；控制字符（CRLF 等）进入 biz-reject 日志可
        // 伪造日志行，一并拒绝。仅收紧本入口，不扩大为全项目通用字符校验。
        String name = area.getName();
        if (name.indexOf(',') >= 0 || name.chars().anyMatch(c -> c < 0x20 || c == 0x7F)) {
            throw new BizException(ResultCode.PARAM_ERROR, "区域名称不能包含逗号或控制字符（如换行）");
        }
        if(!tableWriter.enabled())area.setId(idGenerator.nextId());
        area.setMerchantId(TenantContext.getTenantId());
        area.setSort(area.getSort() == null ? 0 : area.getSort());
        area.setStatus(1);
        tableWriter.beforeMutation(area.getShopId(),null,null,null);
        areaMapper.insert(area);
        return area.getId();
    }

    /* ==================== S07 新建桌台 ==================== */

    /** 建桌结果：qrToken 只在创建这一刻给前端拿去生成二维码物料，之后不再回显 */
    public record CreateTableResult(Long tableId, String tableNo, String qrToken) {
    }

    /**
     * 建桌台：校验桌号在同店内唯一（{@code uk_merchant_shop_table} 兜底并发），
     * 并生成 16 位随机桌码。座位数缺省 4（<b>仅缺省</b>：显式传非正整数直接 1001
     * 拒绝，不再静默取默认 —— E2E-BUG-OPEN-03 / D-FIX-04a）。
     */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.SUPPORTS)
    public CreateTableResult createTable(DiningTable input) {
        return tableWriter.createTable(normalizeTableInput(input, true),this::createTableWork);
    }
    private CreateTableResult createTableWork(DiningTable input) {
        scopes.requireWrite("account:manage").require(input.getShopId());
        requireShop(input.getShopId());
        if (input.getTableNo() == null || input.getTableNo().isBlank()) {
            throw new BizException(ResultCode.PARAM_MISSING, "桌号不能为空");
        }
        // D-FIX-04a（E2E-BUG-OPEN-03）：显式非正座位数拒绝（1001），不静默取默认；
        // null 缺省→4 为建桌设计语义保留（下方三元的 null 分支）。
        if (input.getSeats() != null && input.getSeats() <= 0) {
            throw new BizException(ResultCode.PARAM_MISSING, "座位数必须为正整数");
        }
        requireArea(input.getAreaId(),input.getShopId());

        Long same = tableMapper.selectCount(new LambdaQueryWrapper<DiningTable>()
                .eq(DiningTable::getShopId, input.getShopId())
                .eq(DiningTable::getTableNo, input.getTableNo()));
        if (same != null && same > 0) {
            throw new BizException(ResultCode.BIZ_ERROR,
                    "桌号已存在：" + input.getTableNo());
        }

        DiningTable table = new DiningTable();
        table.setId(tableWriter.enabled()?input.getId():idGenerator.nextId());
        table.setMerchantId(TenantContext.getTenantId());
        table.setShopId(input.getShopId());
        table.setAreaId(input.getAreaId());
        table.setTableNo(input.getTableNo());
        table.setSeats(input.getSeats() == null || input.getSeats() <= 0 ? 4 : input.getSeats());
        table.setQrToken(tableWriter.enabled()?input.getQrToken():newQrToken());
        table.setStatus(0);
        tableWriter.beforeMutation(table.getShopId(),table.getId(),table.getAreaId(),table.getAreaId());
        try {
            tableMapper.insert(table);
        } catch (org.springframework.dao.DuplicateKeyException conflict) {
            throw tableConflict(conflict, table.getTableNo());
        }

        log.info("table created: shop={}, tableNo={}, operator={}",
                input.getShopId(), input.getTableNo(), UserContext.getUserId());
        return new CreateTableResult(table.getId(), table.getTableNo(), table.getQrToken());
    }

    /* ==================== S08 编辑桌台 ==================== */

    /**
     * 编辑桌台：桌号 / 座位数 / 归属区域。改桌号同样查重；
     * <b>占用中的桌也可以编辑</b>（换个区域挂、改座位数，不影响在用餐的客人）。
     * qrToken 与状态不在此接口的修改范围（重置走 T06，状态走 T 组 / 清台）。
     */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.SUPPORTS)
    public void updateTable(Long id, DiningTable input) {
        tableWriter.update(id,normalizeTableInput(input, false),value->updateTableWork(id,value));
    }
    private void updateTableWork(Long id, DiningTable input) {
        var scope=scopes.requireWrite("account:manage");
        DiningTable exist = tableMapper.selectOne(new LambdaQueryWrapper<DiningTable>().eq(DiningTable::getId,id).last("FOR UPDATE"));
        if (exist == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "桌台不存在");
        }

        scope.require(exist.getShopId());
        if(input.getShopId()!=null && !Objects.equals(input.getShopId(),exist.getShopId()))
            throw new BizException(ResultCode.FORBIDDEN,"不能通过编辑桌台改变所属门店");
        // D-FIX-04a（E2E-BUG-OPEN-03）：显式非正座位数拒绝（1001），不透传落库；
        // null=不改该列（下方 update.setSeats(null) 走 MyBatis-Plus null-skip）。
        if (input.getSeats() != null && input.getSeats() <= 0) {
            throw new BizException(ResultCode.PARAM_MISSING, "座位数必须为正整数");
        }
        if (input.getTableNo() != null && !input.getTableNo().equals(exist.getTableNo())) {
            Long same = tableMapper.selectCount(new LambdaQueryWrapper<DiningTable>()
                    .eq(DiningTable::getShopId, exist.getShopId())
                    .eq(DiningTable::getTableNo, input.getTableNo())
                    .ne(DiningTable::getId, id));
            if (same != null && same > 0) {
                throw new BizException(ResultCode.BIZ_ERROR, "桌号已存在：" + input.getTableNo());
            }
        }
        requireArea(input.getAreaId(),exist.getShopId());

        DiningTable update = new DiningTable();
        update.setId(id);
        update.setAreaId(input.getAreaId());
        update.setTableNo(input.getTableNo());
        update.setSeats(input.getSeats());
        tableWriter.beforeMutation(exist.getShopId(),exist.getId(),exist.getAreaId(),input.getAreaId());
        try {
            tableMapper.updateById(update);
        } catch (org.springframework.dao.DuplicateKeyException conflict) {
            throw tableConflict(conflict, update.getTableNo());
        }
    }

    /* ==================== S09 删除桌台 ==================== */

    /**
     * 删除桌台：<b>必须无进行中的会话</b>（清单 S09 原文）。
     *
     * <p>校验两条（双保险，防脏数据漏网）：
     * ① 桌上挂着 {@code session_id} 且该会话仍是「用餐中」；
     * ② 会话表里存在 {@code table_id = 本桌} 且状态「用餐中」的记录
     * （并台后 table.session_id 已释放，但若有脏数据仍指向本桌也能拦住）。
     */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.SUPPORTS)
    public void deleteTable(Long id) {tableWriter.delete(id,()->deleteTableWork(id));}
    private void deleteTableWork(Long id) {
        var scope=scopes.requireWrite("account:manage");
        DiningTable table = tableMapper.selectOne(new LambdaQueryWrapper<DiningTable>().eq(DiningTable::getId,id).last("FOR UPDATE"));
        if (table == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "桌台不存在");
        }

        scope.require(table.getShopId());
        if (table.getSessionId() != null) {
            DiningSession s = sessionMapper.selectById(table.getSessionId());
            if (s != null && s.getStatus() == S_DINING) {
                throw new BizException(ResultCode.BIZ_ERROR,
                        "该桌台有正在进行的用餐会话，请先结账清台再删除：" + table.getTableNo());
            }
        }
        Long active = sessionMapper.selectCount(new LambdaQueryWrapper<DiningSession>()
                .eq(DiningSession::getTableId, id)
                .eq(DiningSession::getStatus, S_DINING));
        if (active != null && active > 0) {
            throw new BizException(ResultCode.BIZ_ERROR,
                    "该桌台有正在进行的用餐会话，请先结账清台再删除：" + table.getTableNo());
        }

        tableWriter.beforeMutation(table.getShopId(),table.getId(),table.getAreaId(),null);
        tableMapper.deleteById(id);
        log.info("table deleted: shop={}, tableNo={}, operator={}",
                table.getShopId(), table.getTableNo(), UserContext.getUserId());
    }

    /* ==================== helpers ==================== */

    /** Normalize before OpeningTableWriterTx freezes its expected projection, not inside the mutation callback. */
    private DiningTable normalizeTableInput(DiningTable input, boolean creating) {
        if (input == null) throw new BizException(ResultCode.PARAM_MISSING, "缺少桌台配置");
        String tableNo = input.getTableNo() == null ? null : input.getTableNo().trim();
        if ((creating && tableNo == null) || (tableNo != null && tableNo.isBlank()))
            throw new BizException(ResultCode.PARAM_MISSING, "桌号不能为空");
        if (tableNo != null && tableNo.length() > 32)
            throw new BizException(ResultCode.PARAM_ERROR, "桌号不能超过 32 个字符");
        if (input.getSeats() != null && input.getSeats() <= 0)
            throw new BizException(ResultCode.PARAM_MISSING, "座位数必须为正整数");
        DiningTable normalized = new DiningTable();
        normalized.setShopId(input.getShopId()); normalized.setAreaId(input.getAreaId());
        normalized.setTableNo(tableNo); normalized.setSeats(input.getSeats());
        return normalized;
    }

    private BizException tableConflict(org.springframework.dao.DuplicateKeyException conflict, String tableNo) {
        String cause = conflict.getMostSpecificCause().getMessage();
        if (cause != null && cause.contains("uk_merchant_shop_table"))
            return new BizException(ResultCode.BIZ_ERROR, "桌号已存在：" + tableNo);
        return new BizException(ResultCode.BIZ_ERROR, "桌台保存冲突，请刷新后核对桌号");
    }

    /** selectById 已被租户拦截器过滤；这里再防"建到别商户门店下"的脏引用 */
    private void requireShop(Long shopId) {
        if (shopId == null) {
            throw new BizException(ResultCode.PARAM_MISSING, "缺少门店 shopId");
        }
        scopes.current().require(shopId);
        if (shopMapper.selectById(shopId) == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "门店不存在");
        }
    }

    private void requireArea(Long id,Long shopId) {
        if(id==null)return;
        TableArea area=areaMapper.selectById(id);
        if(area==null || !Objects.equals(area.getShopId(),shopId))
            throw new BizException(ResultCode.FORBIDDEN,"所属区域不属于当前门店");
    }

    /**
     * 新桌码：16 位随机小写字母数字。唯一键 {@code uk_qr_token} 兜底防撞 ——
     * 撞了（概率低到可以忽略）由数据库拒绝，这里不做重试循环。
     */
    private String newQrToken() {
        String chars = "abcdefghijklmnopqrstuvwxyz0123456789";
        StringBuilder sb = new StringBuilder(16);
        for (int i = 0; i < 16; i++) {
            sb.append(chars.charAt(random.nextInt(chars.length())));
        }
        return sb.toString();
    }
}
