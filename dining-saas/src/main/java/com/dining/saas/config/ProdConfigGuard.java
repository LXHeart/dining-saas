package com.dining.saas.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 生产配置守卫（R16 / R11）：prod profile 启动时逐一核对安全敏感配置，
 * 任何一项踩线直接抛异常终止启动 —— <b>日志提醒不构成生产保护</b>。
 *
 * <p>核对清单（只判「值是否安全」；多数键的存在性由 application-prod.yml 的
 * 无默认占位符保证，带默认空占位的键由对应条件项兜住——见第 7 项）：
 * <ol>
 *   <li>{@code dining.mini.gateway} 必须是 {@code http} —— stub 登录网关
 *       会接受编造的 code 伪造身份（R11）；</li>
 *   <li>{@code dining.pay.gateway} 不允许 {@code stub} —— 假支付网关
 *       会把没付的钱标记成已付；</li>
 *   <li>{@code dining.qrcode.gateway} 必须是 {@code http} —— stub 出码产出
 *       带占位标注的可印刷假桌码，贴进门店即假物料（IF-SF-018，R16 同款守卫）；</li>
 *   <li>{@code dining.jwt.secret}：非空、≥32 字节、不能是内置开发值；</li>
 *   <li>{@code dining.pay.master-key}：不能是 application.yml 的内置开发密钥；</li>
 *   <li>{@code dining.pay.public-base-url}：不能含 {@code yourdomain} 占位 ——
 *       回调地址错了支付结果永远收不到；</li>
 *   <li>{@code dining.order.quote-signing-key}：须是有效标准 Base64 且解码后至少 32 字节，
 *       与订单报价签名实际使用的解码和长度规则一致；</li>
 *   <li>{@code dining.wx.component-gateway} 必须精确为 {@code http}，
 *       否则真实开放平台网关未装配，而 stub 或缺省选择可能产生假授权凭证；</li>
 *   <li>{@code dining.qrcode.gateway=http} 时 {@code dining.qrcode.material-page}
 *       必须非空（AD-10 / correct-04 + security-04）——该键在 prod yml 带默认空
 *       占位（{@code ${DINING_QRCODE_MATERIAL_PAGE:}}），漏配时守卫若放行，
 *       启动照常而每次出码都失败（单桌 3018 / 批量全 FAILED），fail-fast 退化为
 *       运行期全量失败且文案与根因不符。</li>
 * </ol>
 *
 * <p>失败信息<b>只说哪个键不合规，不回显值</b>（审查清单要求：报告不复制密钥内容）。
 * 轮换 master-key 需要旧密钥解密历史数据，属运维流程，不由本类背书。
 */
@Slf4j
@Component
public class ProdConfigGuard implements ApplicationRunner {

    /** application.yml 里内置的开发 JWT 密钥前缀 —— 出现即拒绝 */
    private static final String DEV_JWT_SECRET = "change-me-please-32bytes-at-least";

    /** application.yml 里内置的开发主密钥（Base64）—— 出现即拒绝 */
    private static final String DEV_MASTER_KEY = "vhCl04PTdGaBwCcBbGTnWdT0tabWRaYrTXPBnk9QoHA=";

    private final Environment env;

    public ProdConfigGuard(Environment env) {
        this.env = env;
    }

    @Override
    public void run(ApplicationArguments args) {
        List<String> active = Arrays.asList(env.getActiveProfiles());
        String mode = env.getProperty("dining.opening.authorization-mode", "none");
        boolean local = hasLocalLaunchInput(env);
        if (!List.of("none", "production", "integration").contains(mode)
                || "production".equals(mode) && (!active.contains("prod") || local)
                || "integration".equals(mode) && (!active.equals(List.of("integration")) || local)
                || active.contains("prod") && local) {
            throw new IllegalStateException("dining.opening.authorization-mode / prod 与 local 启动参数冲突或模式无效");
        }
        if (!active.contains("prod")) {
            return; // 开发/测试环境不设卡
        }

        List<String> problems = new ArrayList<>();

        try {
            ProductionDatabaseTls.declaredPolicy(env);
        } catch (RuntimeException failure) {
            problems.add("spring.datasource.hikari.data-source-properties: 要求 VERIFY_IDENTITY、专用文件 trustStore/type/password、fallbackToSystemTrustStore=false、allowPublicKeyRetrieval=false");
        }

        String miniGateway = env.getProperty("dining.mini.gateway", "");
        if (!"http".equals(miniGateway)) {
            problems.add("dining.mini.gateway=" + (miniGateway.isBlank() ? "(未配置)" : miniGateway)
                    + " —— 生产必须用真实登录网关 http，stub 会接受编造身份（R11）");
        }

        String payGateway = env.getProperty("dining.pay.gateway", "");
        if (!"http".equals(payGateway)) {
            problems.add("dining.pay.gateway —— 生产必须使用真实支付网关 http");
        }

        String qrGateway = env.getProperty("dining.qrcode.gateway", "");
        if (!"http".equals(qrGateway)) {
            problems.add("dining.qrcode.gateway=" + (qrGateway.isBlank() ? "(未配置)" : qrGateway)
                    + " —— 生产必须用真实小程序码网关 http，stub 产出可印刷的占位假码（非生产物料）");
        }

        String jwtSecret = env.getProperty("dining.jwt.secret", "");
        if (jwtSecret.isBlank()) {
            problems.add("dining.jwt.secret 未配置");
        } else if (jwtSecret.getBytes(StandardCharsets.UTF_8).length < 32) {
            problems.add("dining.jwt.secret 少于 32 字节（HMAC-SHA256 要求）");
        } else if (jwtSecret.startsWith(DEV_JWT_SECRET)) {
            problems.add("dining.jwt.secret 仍是内置开发值 —— 用 openssl rand -base64 32 生成新值");
        }

        String masterKey = env.getProperty("dining.pay.master-key", "");
        if (masterKey.isBlank()) {
            problems.add("dining.pay.master-key 未配置");
        } else if (DEV_MASTER_KEY.equals(masterKey.trim())) {
            problems.add("dining.pay.master-key 仍是内置开发密钥 —— 密钥等同明文，"
                    + "用 openssl rand -base64 32 生成并 DINING_MASTER_KEY 注入");
        }

        String publicBaseUrl = env.getProperty("dining.pay.public-base-url", "");
        if (publicBaseUrl.isBlank()) {
            problems.add("dining.pay.public-base-url 未配置");
        } else if (publicBaseUrl.contains("yourdomain") || publicBaseUrl.contains("example.com")) {
            problems.add("dining.pay.public-base-url 是占位域名 —— 回调收不到，支付结果永远对不上账");
        }

        String quoteSigningKey = env.getProperty("dining.order.quote-signing-key", "");
        try {
            if (Base64.getDecoder().decode(quoteSigningKey).length < 32) {
                problems.add("dining.order.quote-signing-key 解码后少于 32 字节");
            }
        } catch (IllegalArgumentException failure) {
            problems.add("dining.order.quote-signing-key 未配置或不是有效标准 Base64（至少 32 字节）");
        }

        // HttpWxComponentGateway is selected only for havingValue=http. The stub condition
        // matches both stub and missing configuration, so fail closed on every other value.
        String componentGateway = env.getProperty("dining.wx.component-gateway", "");
        if (!"http".equals(componentGateway)) {
            problems.add("dining.wx.component-gateway —— 生产必须使用真实开放平台网关 http；stub 或缺配置会关闭假授权令牌路径");
        }

        // AD-10（correct-04 + security-04）：第 7 项仅在 qrcode.gateway=http 时绑定——
        // stub 态不消费该键（占位物料不走微信通道），且此时第 3 项已必然拒启；
        // 条件绑定让失败信息聚焦根因，不重复点名。
        if ("http".equals(qrGateway)
                && env.getProperty("dining.qrcode.material-page", "").isBlank()) {
            problems.add("dining.qrcode.material-page 未配置或为空 —— 网关为 http 时每桌出码都会"
                    + "因缺入口页路径失败（单桌 3018 / 批量全 FAILED），先配好再启动");
        }

        if (!problems.isEmpty()) {
            // 逐行列出，不回显任何密钥值
            StringBuilder sb = new StringBuilder("生产配置守卫拦截，启动终止（R16）：\n");
            for (String p : problems) {
                sb.append("  - ").append(p).append('\n');
            }
            throw new IllegalStateException(sb.toString());
        }
        log.info("ProdConfigGuard: 生产配置声明核对通过；数据库实际 TLS 由 production loader 核验");
    }

    /** The production loader must complete every guard before installing a capability. */
    public void requireProductionConfiguration() {
        if (!Arrays.asList(env.getActiveProfiles()).contains("prod")) {
            throw new IllegalStateException("正式运行授权要求 prod profile");
        }
        run(null);
    }

    public static boolean hasLocalLaunchInput(Environment environment) {
        return System.getProperties().stringPropertyNames().stream().anyMatch(k -> k.startsWith("opening.local."))
                || environment.containsProperty("opening.local.launch")
                || environment.containsProperty("opening.local.input-sha256")
                || Arrays.asList(environment.getActiveProfiles()).contains("local");
    }
}
