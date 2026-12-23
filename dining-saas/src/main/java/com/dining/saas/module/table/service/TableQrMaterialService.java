package com.dining.saas.module.table.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.module.mini.gateway.WxLoginGateway;
import com.dining.saas.module.mini.gateway.WxQrCodeGateway;
import com.dining.saas.module.mini.mapper.MerchantMiniappMapper;
import com.dining.saas.module.mini.entity.MerchantMiniapp;
import com.dining.saas.module.merchant.entity.Shop;
import com.dining.saas.module.merchant.mapper.ShopMapper;
import com.dining.saas.module.table.entity.DiningTable;
import com.dining.saas.module.table.entity.TableArea;
import com.dining.saas.module.table.mapper.DiningTableMapper;
import com.dining.saas.module.table.mapper.TableAreaMapper;
import com.dining.saas.security.ShopScope;
import com.dining.saas.security.ShopScopeResolver;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 桌码物料代生成（api-contract 1.30.0 IF-SF-018，F-05 桌码物料两端点；缺陷
 * E2E-BUG-QRCODE-01 实现步）。
 *
 * <p>两个只读端点的业务逻辑（权限点均为 {@code account:manage}，与 T06 重置同族的
 * qr_token 受控回显面；GET 天然幂等 —— 不挂 {@code @Idempotent}、不写
 * {@code admin_operation_log}，重复出码无业务副作用）：
 * <ul>
 *   <li><b>IF-SF-018-A 单桌物料</b> {@code GET /admin/table/{id}/qrcode/material}：
 *       返回原始码图 data URL（桌号水印由前端合成）；校验序
 *       桌台存在/范围 → 停用 → 3020 商户授权 → scene 超长防御 → 3018 通道失败。</li>
 *   <li><b>IF-SF-018-B 批量打包</b> {@code GET /admin/table/qrcode/batch}：
 *       成功 = {@code application/zip} 二进制（<b>不走 Result 信封</b>），每桌
 *       {@code 桌码-{tableNo}.png}（640×700，后端合成桌号/店名水印）+ {@code manifest.json}
 *       （部分失败不整批作废）；各类拒绝仍走 BizException → Result 信封，前端按
 *       Content-Type 分支。</li>
 * </ul>
 *
 * <p>铁律：本服务<b>不生成、不轮换 qr_token</b>（轮换唯一入口是 T06 重置）；
 * 物料即时生成不落库；qr_token 只读回显且仅出现在 account:manage 面。
 */
@Slf4j
@Service
public class TableQrMaterialService {

    /** 桌台停用 */
    private static final int T_DISABLED = 3;
    /** getwxacodeunlimit scene 上限（官方约束 32 字符）—— 防御分支，现生成规则 16 位不触发 */
    private static final int MAX_SCENE_LENGTH = 32;
    /** 单次批量生成上限（PRD F-05 / 契约 IF-SF-018-B） */
    private static final int MAX_BATCH_TABLES = 200;
    /** zones 数量上限 */
    private static final int MAX_ZONES = 20;

    /** 批量物料图布局（与前端 QrSheet renderMaterial 单桌下载一致） */
    private static final int MATERIAL_WIDTH = 640;
    private static final int MATERIAL_HEIGHT = 700;
    private static final int QR_SIZE = 440;
    private static final int QR_TOP = 40;

    /** manifest tables[].status 取值 */
    private static final String ST_OK = "OK";
    private static final String ST_FAILED = "FAILED";
    private static final String ST_SKIPPED_DISABLED = "SKIPPED_DISABLED";
    private static final String ST_SKIPPED_SCENE = "SKIPPED_SCENE_TOO_LONG";
    /** SKIPPED_ 前缀族桶声明（契约 1.30.1 计数桶：前缀即 skip 桶，新增 SKIPPED_XXX 同规则，不逐个枚举） */
    private static final String ST_SKIPPED_PREFIX = "SKIPPED_";
    /** FAILED.reason 短码：不泄漏跨对象详情 */
    private static final String REASON_RATE_LIMITED = "WXACODE_RATE_LIMITED";
    private static final String REASON_WXA_ERROR = "WXACODE_ERROR";
    private static final String REASON_INTERNAL = "INTERNAL";

    /** 桌码入口页路径：服务端配置解析，不接受客户端指定（stub 态不消费该值） */
    @Value("${dining.qrcode.material-page:}")
    private String entryPage;

    private final DiningTableMapper tableMapper;
    private final TableAreaMapper areaMapper;
    private final ShopMapper shopMapper;
    private final ShopScopeResolver scopes;
    private final MerchantMiniappMapper miniappMapper;
    @org.springframework.beans.factory.annotation.Autowired
    private com.dining.saas.module.mini.service.MiniAppIdResolver platformApp;
    private final WxQrCodeGateway qrCodeGateway;
    private final ObjectMapper json;

    /** 出码通道两态（dining.qrcode.gateway=stub 缺省 / http）—— source 字段口径 */
    @Value("${dining.qrcode.gateway:stub}")
    private String gatewayMode;

    public TableQrMaterialService(DiningTableMapper tableMapper, TableAreaMapper areaMapper,
                                  ShopMapper shopMapper, ShopScopeResolver scopes,
                                  MerchantMiniappMapper miniappMapper,
                                  WxQrCodeGateway qrCodeGateway, ObjectMapper json) {
        this.tableMapper = tableMapper;
        this.areaMapper = areaMapper;
        this.shopMapper = shopMapper;
        this.scopes = scopes;
        this.miniappMapper = miniappMapper;
        this.qrCodeGateway = qrCodeGateway;
        this.json = json;
    }

    /* ==================== IF-SF-018-A 单桌物料 ==================== */

    public record MaterialView(Long tableId, String tableNo, String qrToken,
                               String imageBase64, String source) {
    }

    /**
     * 单桌物料：原始码图（不合成桌号水印，前端 canvas 负责；STUB 占位图自带
     * 「非生产物料」标注）。qrToken 只读回显当前生效值 —— T06 重置后立即为新值。
     */
    public MaterialView material(Long tableId) {
        ShopScope scope = scopes.current();
        DiningTable table = tableMapper.selectById(tableId);
        if (table == null) {
            // 存在性先查、范围后核（T06 先例）：错误不泄漏跨对象详情
            throw new BizException(ResultCode.BIZ_ERROR, "桌台不存在");
        }
        scope.require(table.getShopId());
        if (Integer.valueOf(T_DISABLED).equals(table.getStatus())) {
            throw new BizException(ResultCode.BIZ_ERROR, "桌台已停用，不生成桌码物料");
        }
        byte[] image = generate(table.getShopId(), requireCredential(), table.getQrToken());
        log.info("table qrcode material: tableNo={}, operator={}",
                table.getTableNo(), com.dining.saas.security.UserContext.getUserId());
        return new MaterialView(table.getId(), table.getTableNo(), table.getQrToken(),
                dataUrl(image), source());
    }

    /* ==================== IF-SF-018-B 批量打包 ==================== */

    /** manifest tables[] 行：FAILED 才带 reason，OK/SKIPPED 不带（tableId 仅用于 zip 重名兜底命名，不序列化） */
    private record BatchRow(Long tableId, String tableNo, String status, String reason, byte[] png) {
        static BatchRow ok(Long tableId, String tableNo, byte[] png) {
            return new BatchRow(tableId, tableNo, ST_OK, null, png);
        }

        static BatchRow failed(Long tableId, String tableNo, String reason) {
            return new BatchRow(tableId, tableNo, ST_FAILED, reason, null);
        }

        static BatchRow skipped(Long tableId, String tableNo, String status) {
            return new BatchRow(tableId, tableNo, status, null, null);
        }
    }

    /**
     * 批量打包：成功返回 {@code application/zip} 二进制；拒绝抛 BizException
     * （GlobalExceptionHandler 既有路径 → HTTP 200 + Result 信封，前端按 Content-Type 分支）。
     *
     * <p>语义（契约 IF-SF-018-B）：物料按单店打包；zones 缺省=全店、≤20、须真实存在；
     * 停用桌不生成仅入 manifest（SKIPPED_DISABLED）；拟生成桌数 &gt;200 → 1000 分批；
     * 可生成桌=0 → 1000；3020 不返回 zip；部分失败不整批作废；ok=0 且有启用桌 → 3018。
     */
    public ResponseEntity<byte[]> batch(String shopIdParam, String zonesParam) {
        Long shopId = resolveShop(shopIdParam);
        Shop shop = shopMapper.selectById(shopId);
        if (shop == null) {
            // candidates 已保证存在；显式路径的陌生 shopId 已在 resolveShop 拒绝 —— 防御兜底
            throw new BizException(ResultCode.FORBIDDEN, "门店不存在或不可访问");
        }

        List<String> zoneNames = resolveZones(shopId, zonesParam);

        List<DiningTable> allTables = tableMapper.selectList(
                new LambdaQueryWrapper<DiningTable>()
                        .eq(DiningTable::getShopId, shopId)
                        .orderByAsc(DiningTable::getTableNo));
        List<DiningTable> inScope = zoneNames == null ? allTables
                : filterByZones(shopId, allTables, zoneNames);

        // 启用桌=拟生成；停用桌只入 manifest（SKIPPED_DISABLED）
        List<DiningTable> enabled = inScope.stream()
                .filter(t -> !Integer.valueOf(T_DISABLED).equals(t.getStatus())).toList();
        List<DiningTable> disabled = inScope.stream()
                .filter(t -> Integer.valueOf(T_DISABLED).equals(t.getStatus())).toList();
        if (enabled.size() > MAX_BATCH_TABLES) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "单次批量生成上限 200 桌，请分区域分批");
        }
        if (enabled.isEmpty()) {
            throw new BizException(ResultCode.PARAM_ERROR, "所选区域没有可生成的启用桌台");
        }

        // 授权检查（同 018-A 第 4 条）：3020，不返回 zip
        WxLoginGateway.AppCredential credential = requireCredential();

        // 逐桌串行出码（限频护栏的一部分）；部分失败不整批作废
        // shopName 直传（AD-09 / correct-02：batch() 已持有 shop，循环内不再逐桌 selectById）
        List<BatchRow> rows = new ArrayList<>();
        for (DiningTable table : enabled) {
            rows.add(generateForBatch(table, shopId, shop.getName(), credential));
        }
        for (DiningTable table : disabled) {
            rows.add(BatchRow.skipped(table.getId(), table.getTableNo(), ST_SKIPPED_DISABLED));
        }

        // manifest 计数桶（api-contract 1.30.1 增量节，Q-RC-1 定案 a）：rows 全量按 status
        // 分桶 —— OK→okCount / FAILED→failCount / SKIPPED_ 前缀族→skipCount（含
        // SKIPPED_SCENE_TOO_LONG；先例实现把该形态误记 fail 桶，属实现偏差已勘误）。
        // 仅三计数与 info 日志聚合值受影响；zip 产图集合、tables[] 行、错误路径与
        // ok=0→3018 判据（判据=okCount=0）全部不变。
        int okCount = 0;
        int failCount = 0;
        int skipCount = 0;
        for (BatchRow row : rows) {
            String st = row.status();
            if (st != null && st.startsWith(ST_SKIPPED_PREFIX)) {
                skipCount++;
            } else if (ST_OK.equals(st)) {
                okCount++;
            } else if (ST_FAILED.equals(st)) {
                failCount++;
            }
        }
        // 不变式断言（契约 1.30.1：三计数和恒等于 tables.length）——未知 status 宁可
        // 失败不记糊涂账（对齐守恒校验风格），不再用差值兜底掩盖错分
        if (okCount + failCount + skipCount != rows.size()) {
            throw new IllegalStateException("manifest 计数桶不变式破坏：ok=" + okCount
                    + ", fail=" + failCount + ", skip=" + skipCount
                    + ", rows=" + rows.size());
        }

        if (okCount == 0) {
            // 全部生成失败（通常同源网关故障）：不返回空 zip，整批 3018 信封
            log.warn("table qrcode batch all failed: shopId={}, failCount={}", shopId, failCount);
            throw new BizException(3018, "小程序码生成暂不可用，请稍后重试");
        }

        byte[] zip = buildZip(rows, manifest(shopId, shop.getName(), zoneNames, rows,
                okCount, failCount, skipCount));
        log.info("table qrcode batch: shopId={}, ok={}, fail={}, skip={}, operator={}",
                shopId, okCount, failCount, skipCount,
                com.dining.saas.security.UserContext.getUserId());
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/zip"))
                .body(zip);
    }

    /**
     * 解析打包门店：显式 shopId = 要求落在授权内（越界 2003，T01 requested(shopId) 同族）；
     * 缺省 = 当前授权范围解析，门店不唯一（ALL/多店 SET 未显式）→ 1000 要求显式。
     */
    private Long resolveShop(String shopIdParam) {
        if (shopIdParam != null && !shopIdParam.isBlank()) {
            Long shopId;
            try {
                shopId = Long.parseLong(shopIdParam.trim());
            } catch (NumberFormatException e) {
                throw new BizException(ResultCode.PARAM_ERROR, "shopId 格式不正确");
            }
            // T01 requested(shopId) 同族：范围先核（narrow → 2003），存在性后核（陌生 id → 2003）
            scopes.requested(shopId);
            return shopId;
        }
        ShopScope scope = scopes.current();
        List<Long> candidates;
        if (scope.mode() == ShopScope.Mode.SET) {
            candidates = List.copyOf(scope.shopIds());
        } else if (scope.mode() == ShopScope.Mode.ALL) {
            // ALL：本租户全部门店（租户条件由拦截器注入）
            candidates = shopMapper.selectList(new LambdaQueryWrapper<Shop>())
                    .stream().map(Shop::getId).toList();
        } else {
            candidates = List.of();
        }
        if (candidates.size() != 1) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "物料按单店打包，请显式指定门店（shopId）");
        }
        return candidates.get(0);
    }

    /** zones 解析与校验：缺省=全店（返回 null）；≤20；区域名须真实存在于该店 */
    private List<String> resolveZones(Long shopId, String zonesParam) {
        if (zonesParam == null || zonesParam.isBlank()) {
            return null;
        }
        List<String> names = Arrays.stream(zonesParam.split(","))
                .map(String::trim).filter(s -> !s.isEmpty()).distinct().toList();
        if (names.size() > MAX_ZONES) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "区域数量超过上限 20，请减少勾选或分批");
        }
        Set<String> shopAreas = areaMapper.selectList(new LambdaQueryWrapper<TableArea>()
                        .eq(TableArea::getShopId, shopId).eq(TableArea::getStatus, 1))
                .stream().map(TableArea::getName).collect(java.util.stream.Collectors.toSet());
        for (String name : names) {
            if (!shopAreas.contains(name)) {
                // 未知区域按参数错误拒绝（不猜测相近名称）
                throw new BizException(ResultCode.PARAM_ERROR, "区域不存在：" + name);
            }
        }
        return names;
    }

    /** 显式 zones：只保留区域命中勾选名的桌（未分组/未勾选区域桌不在本批） */
    private List<DiningTable> filterByZones(Long shopId, List<DiningTable> tables,
                                            List<String> zoneNames) {
        // 区域名 → areaId 集合（同名区域合并，别漏桌）
        Map<String, Set<Long>> idsByName = new LinkedHashMap<>();
        for (TableArea area : areaMapper.selectList(new LambdaQueryWrapper<TableArea>()
                .eq(TableArea::getShopId, shopId).eq(TableArea::getStatus, 1))) {
            idsByName.computeIfAbsent(area.getName(), k -> new HashSet<>()).add(area.getId());
        }
        Set<Long> selected = new HashSet<>();
        for (String name : zoneNames) {
            Set<Long> ids = idsByName.get(name);
            if (ids != null) {
                selected.addAll(ids);
            }
        }
        return tables.stream()
                .filter(t -> t.getAreaId() != null && selected.contains(t.getAreaId()))
                .toList();
    }

    /* ==================== 出码 ==================== */

    /**
     * 商户授权检查（3020 兼授权探针）：本租户 merchant_miniapp 无 auth_status=1 记录即拒。
     * 凭据取最新一条（OpeningOnboardingTx「ORDER BY id DESC LIMIT 1」同款口径）。
     */
    private WxLoginGateway.AppCredential requireCredential() {
        MerchantMiniapp app = platformApp.currentApp();
        if (app == null || !Integer.valueOf(1).equals(app.getAuthStatus())) {
            throw new BizException(ResultCode.MERCHANT_MINIAPP_NOT_AUTHORIZED);
        }
        return WxLoginGateway.AppCredential.of(app.getAppid(), app.getAppSecretEnc());
    }

    /** 单桌出码：3020 已由 requireCredential 前置；scene 超长防御 → 3018 通道失败 */
    private byte[] generate(Long shopId, WxLoginGateway.AppCredential credential, String scene) {
        if (scene == null || scene.isBlank() || scene.length() > MAX_SCENE_LENGTH) {
            throw new BizException(ResultCode.BIZ_ERROR,
                    "桌码串超长（> 32 字符），无法生成小程序码，请联系平台缩短桌码生成规则");
        }
        try {
            return qrCodeGateway.getUnlimited(credential, scene, entryPage());
        } catch (WxQrCodeGateway.WxQrCodeException e) {
            log.warn("wxacode generate failed: shopId={}, errcode={}", shopId, e.getCode());
            throw new BizException(3018, "小程序码生成暂不可用，请稍后重试");
        } catch (RuntimeException e) {
            log.warn("wxacode generate unexpected failure: shopId={}", shopId, e);
            throw new BizException(3018, "小程序码生成暂不可用，请稍后重试");
        }
    }

    /** 批量单桌出码：失败只标记该桌（FAILED + reason 短码），不中断整批；shopName 由 batch() 直传（AD-09） */
    private BatchRow generateForBatch(DiningTable table, Long shopId, String shopName,
                                      WxLoginGateway.AppCredential credential) {
        String scene = table.getQrToken();
        if (scene == null || scene.isBlank() || scene.length() > MAX_SCENE_LENGTH) {
            // 防御分支（现生成规则 16 位不触发）：该桌按 SKIPPED_SCENE_TOO_LONG 跳过，
            // 其余桌照常 —— 1.30.1 计数桶下该行入 skipCount（数据防御拦截、重试无解，
            // 不与可重试的 FAILED 混桶）
            return BatchRow.skipped(table.getId(), table.getTableNo(), ST_SKIPPED_SCENE);
        }
        try {
            byte[] code = qrCodeGateway.getUnlimited(credential, scene, entryPage());
            return BatchRow.ok(table.getId(), table.getTableNo(),
                    composeMaterial(code, table.getTableNo(), shopName));
        } catch (WxQrCodeGateway.WxQrCodeException e) {
            log.warn("wxacode generate failed (batch): tableNo={}, shopId={}, errcode={}",
                    table.getTableNo(), shopId, e.getCode());
            return BatchRow.failed(table.getId(), table.getTableNo(),
                    WxQrCodeGateway.ERR_RATE_LIMITED.equals(e.getCode())
                            ? REASON_RATE_LIMITED : REASON_WXA_ERROR);
        } catch (RuntimeException e) {
            log.warn("wxacode generate unexpected failure (batch): tableNo={}, shopId={}",
                    table.getTableNo(), shopId, e);
            return BatchRow.failed(table.getId(), table.getTableNo(), REASON_INTERNAL);
        }
    }

    /** 桌码入口页路径：服务端配置解析，不接受客户端指定（stub 态不消费该值） */
    private String entryPage() {
        return entryPage;
    }

    /** 物料 source 口径：http=微信真实小程序码（WXA），其余一律 STUB（占位物料） */
    private String source() {
        return "http".equals(gatewayMode) ? "WXA" : "STUB";
    }

    private String dataUrl(byte[] png) {
        return "data:image/png;base64," + Base64.getEncoder().encodeToString(png);
    }

    /* ==================== manifest 与 zip ==================== */

    private ObjectNode manifest(Long shopId, String shopName, List<String> zoneNames,
                                List<BatchRow> rows, int okCount, int failCount, int skipCount) {
        ObjectNode m = json.createObjectNode();
        // ISO-8601 无时区偏移（Asia/Shanghai 墙钟，与 M16/M19 payDeadline 同口径），截断到秒
        m.put("generatedAt", LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS).toString());
        m.put("shopId", String.valueOf(shopId));
        m.put("shopName", shopName == null ? "" : shopName);
        ArrayNode zones = m.putArray("zones");
        if (zoneNames != null) {
            zoneNames.forEach(zones::add);
        } else {
            // 缺省=全店：manifest.zones 记该店全部启用区域名（未分组桌同样在本批）
            areaMapper.selectList(new LambdaQueryWrapper<TableArea>()
                            .eq(TableArea::getShopId, shopId).eq(TableArea::getStatus, 1)
                            .orderByAsc(TableArea::getSort))
                    .forEach(a -> zones.add(a.getName()));
        }
        m.put("source", source());
        m.put("okCount", okCount);
        m.put("failCount", failCount);
        m.put("skipCount", skipCount);
        ArrayNode tables = m.putArray("tables");
        for (BatchRow row : rows) {
            ObjectNode t = tables.addObject();
            t.put("tableNo", row.tableNo());
            t.put("status", row.status());
            if (row.reason() != null) {
                t.put("reason", row.reason());
            }
        }
        return m;
    }

    private byte[] buildZip(List<BatchRow> rows, ObjectNode manifest) {
        try {
            byte[] manifestBytes = json.writeValueAsBytes(manifest);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            // UTF-8 文件名（桌码-{tableNo}.png 为中文文件名，必须显式 UTF-8）
            try (ZipOutputStream zos = new ZipOutputStream(bos, StandardCharsets.UTF_8)) {
                Set<String> usedNames = new HashSet<>();
                for (BatchRow row : rows) {
                    if (row.png() == null) {
                        continue; // FAILED/SKIPPED 不产图、只入 manifest
                    }
                    String base = zipSafeTableNo(row.tableNo());
                    String name = "桌码-" + base + ".png";
                    if (!usedNames.add(name)) {
                        // 同店桌号理论唯一；防御性兜底避免 zip 内同名条目互相覆盖
                        name = "桌码-" + base + "-" + row.tableId() + ".png";
                        usedNames.add(name);
                    }
                    zos.putNextEntry(new ZipEntry(name));
                    zos.write(row.png());
                    zos.closeEntry();
                }
                zos.putNextEntry(new ZipEntry("manifest.json"));
                zos.write(manifestBytes);
                zos.closeEntry();
            }
            return bos.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("桌码批量打包 zip 构建失败", e);
        }
    }

    /**
     * zip 条目名安全化（AD-04 / security-01「Zip Slip」面）：桌号建桌入口只校验非空，
     * VARCHAR(32) 内的 {@code /}、{@code \}、控制字符均可入库并原样进入
     * {@code 桌码-{tableNo}.png} —— 被解压端当路径展开时可写出目标目录之外。
     * 此处把路径分隔符、Windows 文件名非法字符与控制字符统一归一为 {@code _}；
     * 正常桌号（字母数字/中文/短横/空格/点等）逐字原样保留，条目名行为不变。
     *
     * <p>条目名恒有「桌码-」前缀与「.png」后缀，消毒后不含任何路径分隔符，
     * 剩余部分（含 ".."）只能是单个文件名的普通字符，无法再构成 {@code ../} 段。
     * manifest 中的 tableNo 保持原值（JSON 转义面，非路径面）。
     */
    private static String zipSafeTableNo(String tableNo) {
        String raw = tableNo == null || tableNo.isBlank() ? "-" : tableNo;
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            boolean dangerous = c == '/' || c == '\\' || c < 0x20 || c == 0x7F
                    || "<>:\"|?*".indexOf(c) >= 0;
            sb.append(dangerous ? '_' : c);
        }
        return sb.toString();
    }

    /* ==================== 批量物料图合成（后端水印） ==================== */

    /**
     * 640×700 物料图：码图 440×440 居中（上距 40）、桌号大字居中、门店名小字（存在时）。
     * STUB 态额外印「非生产物料 · 占位码，禁止印刷张贴」标注行（占位物料必须可辨别，
     * zip 内图片无法由前端加工，后端合成）。
     */
    private byte[] composeMaterial(byte[] codeImage, String tableNo, String shopName) {
        try {
            BufferedImage canvas = new BufferedImage(
                    MATERIAL_WIDTH, MATERIAL_HEIGHT, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = canvas.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                    RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, MATERIAL_WIDTH, MATERIAL_HEIGHT);

            BufferedImage code = ImageIO.read(new ByteArrayInputStream(codeImage));
            if (code == null) {
                g.dispose();
                throw new IllegalStateException("出码响应不是可解析图片");
            }
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(code, (MATERIAL_WIDTH - QR_SIZE) / 2, QR_TOP, QR_SIZE, QR_SIZE, null);

            g.setColor(new Color(0x1F, 0x1F, 0x1F));
            g.setFont(fitFont(Font.SANS_SERIF, Font.BOLD, 52, tableNo));
            // 桌号行基线对齐前端 QrSheet renderMaterial fillText(40+QR+92)=572（契约 IF-SF-018-B
            // 「布局与前端单桌下载一致」，E2E-BUG-QRCODE-02：560 曾超 ±10px 容差）
            drawCentered(g, tableNo, 572);
            if (shopName != null && !shopName.isBlank()) {
                g.setColor(new Color(0x66, 0x66, 0x66));
                g.setFont(fitFont(Font.SANS_SERIF, Font.PLAIN, 26, shopName));
                drawCentered(g, shopName, 618);
            }
            if (isStubSource()) {
                g.setColor(new Color(0xC0, 0x39, 0x2B));
                g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 22));
                drawCentered(g, "非生产物料 · 占位码，禁止印刷张贴", 664);
            }
            g.dispose();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(canvas, "png", out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("桌码物料图合成失败", e);
        }
    }

    private boolean isStubSource() {
        return !"http".equals(gatewayMode);
    }

    /** 超长文本（超宽店名/桌号）按宽度收字号，最小 16，宁可缩小不裁切 */
    private Font fitFont(String family, int style, int size, String text) {
        Font font = new Font(family, style, size);
        BufferedImage probe = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = probe.createGraphics();
        try {
            while (size > 16 && g.getFontMetrics(font).stringWidth(text) > MATERIAL_WIDTH - 16) {
                size -= 2;
                font = font.deriveFont((float) size);
            }
        } finally {
            g.dispose();
        }
        return font;
    }

    private void drawCentered(Graphics2D g, String text, int baselineY) {
        FontMetrics fm = g.getFontMetrics();
        int x = Math.max((MATERIAL_WIDTH - fm.stringWidth(text)) / 2, 8);
        g.drawString(text, x, baselineY);
    }
}
