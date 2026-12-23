package com.dining.saas.module.pay.notify;

import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.pay.entity.MerchantPayConfig;
import com.dining.saas.module.pay.entity.WxpayNotifyLog;
import com.dining.saas.module.pay.mapper.MerchantPayConfigMapper;
import com.dining.saas.module.pay.mapper.WxpayNotifyLogMapper;
import com.dining.saas.tenant.SkipTenant;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 回调的「无租户阶段」—— <b>{@code @SkipTenant} 第二个被批准的使用位置</b>。
 *
 * <p>为什么这里必须用：方案 8.4.3 的回调死锁 ——
 * 微信 v3 回调的<b>外层报文里没有 {@code mchid}</b>，商户号只在 {@code resource}
 * 解密后才出现；而解密又必须先拿到该商户的 APIv3 密钥。
 * 也就是「不知道是哪个商户 → 拿不到密钥 → 解不开 → 还是不知道是哪个商户」。
 *
 * <p>破局办法是下单时把 {@code notify_url} 写成 {@code /pay/notify/{notifyToken}}，
 * 用一个随机串在<b>解密之前</b>就把商户认出来。所以本类的四个方法必然跑在
 * 没有租户上下文的时刻 —— 这不是偷懒，是这个阶段压根没有租户。
 *
 * <p>批准清单（CI 要按这个查）：
 * <ol>
 *   <li>{@code module.platform.**} —— 平台层跨商户查询；</li>
 *   <li>{@code module.pay.notify.NotifyGateway} —— 回调解密前的路由阶段。</li>
 * </ol>
 * 除此之外任何地方出现 {@code @SkipTenant} 都应当构建失败。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NotifyGateway {

    private final WxpayNotifyLogMapper notifyLogMapper;
    private final MerchantPayConfigMapper payConfigMapper;
    private final IdGenerator idGenerator;
    @org.springframework.beans.factory.annotation.Autowired
    private com.dining.saas.module.pay.service.PartnerPayRoutes partnerRoutes;

    /** 处理状态：0未处理 1已处理 2处理失败 3重复忽略 */
    public static final int P_TODO = 0;
    public static final int P_DONE = 1;
    public static final int P_FAIL = 2;
    public static final int P_DUP = 3;

    /** 状态机处理结果：状态码 + 写进回调日志的 error_msg（成功时为 null） */
    public record ProcessResult(int processStatus, String errorMsg) {
    }

    /**
     * 落原始报文。<b>必须在解密之前先落</b> ——
     * 一旦解密失败，这张表里的原始报文就是唯一的排查线索（此时 merchant_id 只能是 NULL）。
     *
     * @param notifyType 1支付回调（N01）2退款回调（N02），对应 DDL {@code wxpay_notify_log.notify_type}
     */
    @SkipTenant("回调：解密前无法确定商户，先落原始报文")
    public Long logReceived(String notifyToken, String rawBody, int notifyType) {
        WxpayNotifyLog log = new WxpayNotifyLog();
        log.setId(idGenerator.nextId());
        log.setNotifyToken(notifyToken);
        log.setNotifyType(notifyType);
        log.setRawBody(rawBody);
        log.setDecryptStatus(0);
        log.setProcessStatus(P_TODO);
        log.setReceivedAt(java.time.LocalDateTime.now());
        notifyLogMapper.insert(log);
        return log.getId();
    }

    /** 靠 URL 里的随机串反查商户配置 —— 死锁的解药 */
    @SkipTenant("回调：按 notify_token 路由到商户")
    public MerchantPayConfig findConfig(String notifyToken) {
        if(notifyToken!=null && notifyToken.startsWith("sp_"))return partnerRoutes.byNotifyToken(notifyToken);
        return payConfigMapper.findByNotifyToken(notifyToken);
    }

    /** Called only after signature/decryption, payment merchant and amount validation. */
    public void fillTrustedPayment(Long logId, Long merchantId, String orderNo, String paymentNo,
                                    String transactionId, long amount, String exceptionCode) {
        notifyLogMapper.fillTrustedPayment(logId,merchantId,orderNo,paymentNo,transactionId,amount,exceptionCode);
    }

    /** Outer error handling must never rewrite an already trusted business fact without its parent lock. */
    @SkipTenant("回调：仅记录尚未绑定业务的接收错误")
    public void failUnbound(Long logId,Long merchantId,String error){notifyLogMapper.failUnbound(logId,merchantId,error);}

    /** 回填解密与处理结果。这条记录的 merchant_id 可能本来是 NULL，必须跳过租户条件 */
    @SkipTenant("回调：回填结果（该记录的 merchant_id 可能为空）")
    public void fillResult(Long logId, Long merchantId, String eventType, String resourceId,
                           int decryptStatus, int processStatus, String errorMsg) {
        notifyLogMapper.fillResult(logId, merchantId, eventType, resourceId,
                decryptStatus, processStatus, errorMsg);
    }
}
