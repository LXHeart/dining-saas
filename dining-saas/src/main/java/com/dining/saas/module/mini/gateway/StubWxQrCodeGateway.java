package com.dining.saas.module.mini.gateway;

import lombok.extern.slf4j.Slf4j;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * 占位小程序码网关（{@code dining.qrcode.gateway} 未配置或配 {@code stub} 时启用）。
 *
 * <p>契约要求（IF-SF-018 / qr-contract-note §3.7）：占位物料必须<b>可辨别</b>，
 * 不得伪装生产物料 —— 图内自带「非生产物料」标注，不依赖前端再加工；单桌/批量
 * 两种物料形态行为一致。
 *
 * <p>实现为<b>确定性</b>占位 PNG（440×440）：
 * <ol>
 *   <li>伪码点阵由 {@code sha256(appid:scene)} 派生 —— 同一 (appid, scene) 永远同一张图，
 *       便于测试稳定复现与截图比对；故意缺 timing/format 区带，<b>不可扫码</b>；</li>
 *   <li>scene（桌码）以等宽小字印在伪码下方，桌号水印由调用方合成（批量物料由后端
 *       {@code TableQrMaterialService} 合成桌号/店名，单桌原始码图由前端 canvas 合成）；</li>
 *   <li>底部红字「非生产物料 · 占位码，禁止印刷张贴」—— 即便调用方忘了二次标注，
 *       占位图本身也不具备可印刷物料的外观。</li>
 * </ol>
 */
@Slf4j
public class StubWxQrCodeGateway implements WxQrCodeGateway {

    /** 占位图尺寸：与批量物料 440×440 码区一致，合成时无需缩放 */
    public static final int STUB_SIZE = 440;

    private static final Color LABEL_RED = new Color(0xC0, 0x39, 0x2B);

    @Override
    public byte[] getUnlimited(WxLoginGateway.AppCredential app, String scene, String page) {
        if (scene == null || scene.isBlank()) {
            throw new IllegalArgumentException("scene 不能为空");
        }
        String appid = app == null ? "" : app.appid();
        byte[] png = renderPlaceholder(appid + ":" + scene, scene);
        log.info("stub wxacode getUnlimited: appid={}, scene={}..., page={}",
                appid, scene.substring(0, Math.min(6, scene.length())), page);
        return png;
    }

    /** 确定性占位图：伪码点阵 + scene 小字 + 非生产物料标注 */
    private byte[] renderPlaceholder(String seed, String scene) {
        try {
            BufferedImage image = new BufferedImage(
                    STUB_SIZE, STUB_SIZE, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = image.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                    RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, STUB_SIZE, STUB_SIZE);

            // 伪码点阵：25×25 模块区（330×330），三个定位角 + scene 派生的伪随机模块。
            // 刻意不做 timing/format 区带 —— 扫码枪与微信扫一扫都解不出来
            int moduleArea = 330;
            int origin = (STUB_SIZE - moduleArea) / 2 - 15; // 上移给底部文字留空间
            int modules = 25;
            int cell = moduleArea / modules;
            long rng = seedLong(seed);
            g.setColor(new Color(0x21, 0x21, 0x21));
            for (int my = 0; my < modules; my++) {
                for (int mx = 0; mx < modules; mx++) {
                    if (inFinder(mx, my, modules) || lcg(rng, mx, my) % 100 < 45) {
                        g.fillRect(origin + mx * cell, origin + my * cell, cell, cell);
                    }
                }
            }
            drawFinder(g, origin, origin, cell);
            drawFinder(g, origin + (modules - 7) * cell, origin, cell);
            drawFinder(g, origin, origin + (modules - 7) * cell, cell);

            // scene 小字（桌码），等宽便于人工核对
            g.setColor(new Color(0x44, 0x44, 0x44));
            g.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 22));
            drawCentered(g, scene, STUB_SIZE - 68);

            // 非生产物料标注（契约硬要求：占位物料必须自带，不依赖前端）
            g.setColor(LABEL_RED);
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 24));
            drawCentered(g, "非生产物料 · 占位码", STUB_SIZE - 28);

            g.dispose();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(image, "png", out);
            return out.toByteArray();
        } catch (java.io.IOException e) {
            throw new IllegalStateException("占位码图渲染失败", e);
        }
    }

    /** 三个定位角（7×7 外框 + 5×5 留白 + 3×3 实心），形似 QR 但不构成可解码符号 */
    private void drawFinder(Graphics2D g, int px, int py, int cell) {
        int span = 7 * cell;
        g.setColor(new Color(0x21, 0x21, 0x21));
        g.setStroke(new BasicStroke(Math.max(2f, cell * 0.8f)));
        g.drawRect(px + cell / 2, py + cell / 2, span - cell, span - cell);
        g.fillRect(px + 2 * cell, py + 2 * cell, 3 * cell, 3 * cell);
    }

    private boolean inFinder(int mx, int my, int modules) {
        return (mx < 7 && my < 7) || (mx >= modules - 7 && my < 7) || (mx < 7 && my >= modules - 7);
    }

    /** sha256(seed) 前 8 字节为 LCG 初始态 —— 跨 JVM 确定性，不依赖 Random 内部实现 */
    private long seedLong(String seed) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256")
                    .digest(seed.getBytes(StandardCharsets.UTF_8));
            long v = 0;
            for (int i = 0; i < 8; i++) {
                v = (v << 8) | (d[i] & 0xFFL);
            }
            return v;
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /** 简单确定性伪随机：行 × 1103515245 + 列 × 12345 + 初始态，再做大间隔散列 */
    private long lcg(long seed, int mx, int my) {
        long v = seed ^ (mx * 1103515245L + my * 65537L);
        v ^= v >>> 33; v *= 0xff51afd7ed558ccdL; v ^= v >>> 33;
        return v;
    }

    private void drawCentered(Graphics2D g, String text, int baselineY) {
        FontMetrics fm = g.getFontMetrics();
        int x = Math.max((STUB_SIZE - fm.stringWidth(text)) / 2, 4);
        g.drawString(text, x, baselineY);
    }
}
