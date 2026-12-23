package com.dining.saas.module.mini.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.*;
import com.dining.saas.module.mini.entity.*;
import com.dining.saas.module.mini.mapper.CustomerIdentityMapper;
import com.dining.saas.module.mini.gateway.WxLoginGateway;
import com.dining.saas.module.order.entity.Member;
import com.dining.saas.module.order.mapper.MemberMapper;
import com.dining.saas.module.merchant.entity.Merchant;
import com.dining.saas.module.merchant.mapper.MerchantMapper;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Objects;

@Service
@RequiredArgsConstructor
public class CustomerIdentityService {
    private final CustomerIdentityMapper customers;
    private final MemberMapper members;
    private final MerchantMapper merchants;
    private final MiniAppIdResolver appResolver;
    private final WxLoginGateway gateway;
    private final SecretCipher cipher;
    private final com.dining.saas.module.mini.mapper.MemberJoinRequestMapper joins;
    private final org.springframework.transaction.PlatformTransactionManager transactions;
    private final com.dining.saas.module.mini.mapper.MerchantMembershipPolicyMapper policies;

    /** Caller holds a transaction. Merchant lock serializes login/link and join uniqueness. */
    public CustomerIdentity identify(MerchantMiniapp app, WxLoginGateway.Session session) {
        if (session == null || session.openid() == null || session.openid().isBlank())
            throw new BizException(ResultCode.UNAUTHORIZED, "微信身份未核验成功");
        lockMerchant();
        CustomerIdentity c = customers.selectOne(new LambdaQueryWrapper<CustomerIdentity>()
                .eq(CustomerIdentity::getAppid, app.getAppid()).eq(CustomerIdentity::getOpenid, session.openid()));
        if (c == null) {
            c = new CustomerIdentity(); c.setAppid(app.getAppid()); c.setOpenid(session.openid());
            c.setUnionid(session.unionid()); c.setStatus(1); c.setTokenVersion(0);
            Member old = members.selectOne(new LambdaQueryWrapper<Member>().eq(Member::getOpenid, session.openid()));
            if (old != null && session.openid().equals(old.getOpenid()) && app.getAppid().equals(old.getIdentityAppid())) {
                CustomerIdentity linked = customers.selectOne(new LambdaQueryWrapper<CustomerIdentity>().eq(CustomerIdentity::getMemberId, old.getId()));
                if (linked != null) throw new BizException(3013, "既有会员的应用归属需要核对，请联系门店");
                c.setMemberId(old.getId());
            }
            customers.insert(c);
        }
        validate(c, app.getAppid(), null);
        return c;
    }

    public CustomerIdentity validate(CustomerIdentity c, String appid, Integer version) {
        if (c == null || !Integer.valueOf(1).equals(c.getStatus())
                || !Objects.equals(c.getMerchantId(), TenantContext.getTenantId())
                || appid == null || !appid.equals(c.getAppid())
                || (version != null && !Objects.equals(version, c.getTokenVersion())))
            throw new BizException(ResultCode.UNAUTHORIZED, "顾客身份已失效，请重新进入小程序");
        if (c.getMemberId() != null) {
            Member m = members.selectById(c.getMemberId());
            if (m == null || !Integer.valueOf(1).equals(m.getStatus()))
                throw new BizException(ResultCode.UNAUTHORIZED, "会员身份暂不可用，请联系门店");
        }
        return c;
    }

    public CustomerIdentity current() {
        CurrentUser u = UserContext.get();
        if (u == null || u.getTokenType() != TokenType.CUSTOMER) throw new BizException(ResultCode.UNAUTHORIZED);
        return validate(customers.selectById(u.getUserId()), u.getAppid(), u.getTokenVersion());
    }

    public record IdentityView(String customerId, String identityType, String memberId,
                               String consentVersion, String consentText, String consentHash, boolean membershipAvailable) {}
    private MerchantMembershipPolicy policy() {return policies.selectOne(new LambdaQueryWrapper<MerchantMembershipPolicy>());}
    private boolean available(MerchantMembershipPolicy p) {
        return p!=null && Integer.valueOf(1).equals(p.getEnabled()) && p.getConsentVersion()!=null && !p.getConsentVersion().isBlank()
                && p.getConsentText()!=null && !p.getConsentText().isBlank();
    }
    public IdentityView me() {
        MerchantMembershipPolicy p=policy();boolean ready=available(p);
        String version=ready?p.getConsentVersion():"",text=ready?p.getConsentText():"",hash=ready?requestDigest(text):"";
        CurrentUser u=UserContext.get();
        if(u!=null && u.getTokenType()==TokenType.MEMBER)
            return new IdentityView(null,"MEMBER",String.valueOf(u.getUserId()),version,text,hash,ready);
        CustomerIdentity c=current();
        return new IdentityView(String.valueOf(c.getId()),c.getMemberId()==null?"GUEST":"MEMBER",
                c.getMemberId()==null?null:String.valueOf(c.getMemberId()),version,text,hash,ready);
    }

    public record JoinRequest(String phoneCode, String consentVersion, String consentHash, String requestId) {}
    public record JoinResult(String memberId, String identityType, String phoneMasked) {}
    public record JoinReceipt(String requestId, String status, String reason, JoinResult result) {}
    private record Prepared(MemberJoinRequest request, boolean verify) {}

    /** No ambient transaction: external phone verification never holds a merchant/customer row lock. */
    public JoinResult join(JoinRequest req) {
        if (req==null || req.phoneCode()==null || req.phoneCode().isBlank() || req.phoneCode().length()>1024
                || req.requestId()==null || !req.requestId().matches("[A-Za-z0-9_-]{1,64}"))
            throw new BizException(ResultCode.PARAM_ERROR,"请主动授权手机号并确认会员协议");
        CustomerIdentity verified=current();
        String hash=requestDigest(req.consentVersion()+"\n"+req.consentHash()+"\n"+req.phoneCode());
        Prepared prepared=tx(()-> {
            lockMerchant();
            CustomerIdentity c=customers.lockById(verified.getId());
            validate(c,verified.getAppid(),verified.getTokenVersion());
            MemberJoinRequest old=findJoin(c.getId(),req.requestId());
            if (old!=null) {
                if (!hash.equals(old.getRequestHash())) throw new BizException(ResultCode.PARAM_ERROR,"请求号已用于不同的授权内容");
                return new Prepared(old,false);
            }
            checkConsent(req.consentVersion(),req.consentHash());
            // Serializes admission per customer. An expired unknown verification never retries a consumed code.
            for (MemberJoinRequest active:joins.selectList(new LambdaQueryWrapper<MemberJoinRequest>()
                    .eq(MemberJoinRequest::getCustomerId,c.getId()).in(MemberJoinRequest::getStatus,"PROCESSING","VERIFIED"))) {
                if ("VERIFIED".equals(active.getStatus()) && !currentConsent(active)) {
                    invalidateConsent(active); continue;
                }
                if ("VERIFIED".equals(active.getStatus()) || active.getLeaseUntil().isAfter(now()))
                    throw new BizException(3018,"上次会员申请仍在处理中，请先查询原申请结果");
                active.setStatus("UNKNOWN");joins.updateById(active);
            }
            MemberJoinRequest r=new MemberJoinRequest();r.setCustomerId(c.getId());r.setRequestId(req.requestId());
            r.setRequestHash(hash);r.setConsentVersion(req.consentVersion());r.setConsentTextHash(req.consentHash());r.setLeaseUntil(now().plusSeconds(60));
            if(c.getMemberId()!=null) {r.setStatus("SUCCEEDED");r.setMemberId(c.getMemberId());}
            else r.setStatus("PROCESSING");
            joins.insert(r);return new Prepared(r,c.getMemberId()==null);
        });
        if (prepared.verify()) {
            MerchantMiniapp app=appResolver.currentApp();
            if (!verified.getAppid().equals(app.getAppid())) throw new BizException(ResultCode.FORBIDDEN,"小程序身份不一致");
            String phone;
            try { phone=gateway.getPhoneNumber(WxLoginGateway.AppCredential.of(app.getAppid(),app.getAppSecretEnc()),req.phoneCode()); }
            catch (WxLoginGateway.WxLoginException e) {
                finishVerification(verified,req.requestId(),"FAILED",null);
                throw new BizException(3017,"手机号核验未通过，请重新授权");
            } catch (Exception e) {
                finishVerification(verified,req.requestId(),"UNKNOWN",null);
                throw new BizException(3018,"手机号核验结果暂无法确认，请查询申请结果后重新授权");
            }
            if (phone==null || !phone.matches("^1[0-9]{10}$")) {
                finishVerification(verified,req.requestId(),"FAILED",null);
                throw new BizException(3017,"手机号核验未通过，请重新授权");
            }
            // Commit the verified result before membership creation; a DB rollback can resume without consuming code twice.
            finishVerification(verified,req.requestId(),"VERIFIED",cipher.encryptString(phone));
        }
        return resumeJoin(req.requestId());
    }

    private void finishVerification(CustomerIdentity verified,String id,String status,byte[] phone) {
        tx(()-> {
            lockMerchant();CustomerIdentity c=customers.lockById(verified.getId());
            validate(c,verified.getAppid(),verified.getTokenVersion());
            MemberJoinRequest r=findJoin(c.getId(),id);
            if(r!=null && "PROCESSING".equals(r.getStatus())) {
                r.setStatus(status);r.setPhoneEnc(phone);joins.updateById(r);
            }
            return null;
        });
    }

    public JoinResult resumeJoin(String requestId) {
        CustomerIdentity verified=current();
        JoinReceipt receipt=tx(()-> {
            lockMerchant();CustomerIdentity c=customers.lockById(verified.getId());
            validate(c,verified.getAppid(),verified.getTokenVersion());
            MemberJoinRequest r=findJoin(c.getId(),requestId);
            if(r==null) throw new BizException(ResultCode.BIZ_ERROR,"此会员申请不存在");
            if("SUCCEEDED".equals(r.getStatus())) return receiptView(r);
            if(!"VERIFIED".equals(r.getStatus())) return receiptView(r);
            if(!currentConsent(r)) {
                invalidateConsent(r); return receiptView(r);
            }
            if(c.getMemberId()==null) {
                Member existingIdentity=members.selectOne(new LambdaQueryWrapper<Member>().eq(Member::getOpenid,c.getOpenid()));
                if(existingIdentity!=null) {
                    r.setStatus("FAILED");r.setReason("IDENTITY_REVIEW_REQUIRED");r.setPhoneEnc(null);joins.updateById(r);return receiptView(r);
                }
                String phone=cipher.decryptToString(r.getPhoneEnc());
                for(Member member:members.selectList(new LambdaQueryWrapper<Member>().isNotNull(Member::getPhoneEnc))) {
                    if(phone.equals(cipher.decryptToString(member.getPhoneEnc()))) {
                        r.setStatus("FAILED");r.setReason("PHONE_CONFLICT");r.setPhoneEnc(null);joins.updateById(r);return receiptView(r);
                    }
                }
                Member member=new Member();member.setOpenid(c.getOpenid());member.setIdentityAppid(c.getAppid());member.setUnionid(c.getUnionid());
                member.setPhoneEnc(r.getPhoneEnc());member.setLevel(1);member.setStatus(1);member.setTokenVersion(0);
                members.insert(member);c.setMemberId(member.getId());c.setConsentVersion(r.getConsentVersion());c.setJoinedAt(now());
                customers.updateById(c);
            }
            r.setMemberId(c.getMemberId());r.setStatus("SUCCEEDED");r.setPhoneEnc(null);joins.updateById(r);return receiptView(r);
        });
        if(receipt.result()!=null) return receipt.result();
        if("CONSENT_CHANGED".equals(receipt.reason())) throw new BizException(3014,"会员协议已更新，请重新阅读并主动授权");
        if("FAILED".equals(receipt.status())) throw new BizException(3017,"手机号核验或会员关联未通过，如已有会员请联系门店核验");
        throw new BizException(3018,"申请结果待确认，请查询原申请；需重新授权时请使用新的申请号");
    }

    public JoinReceipt joinReceipt(String id) {
        CustomerIdentity c=current();MemberJoinRequest r=findJoin(c.getId(),id);
        if(r==null) throw new BizException(ResultCode.BIZ_ERROR,"此会员申请不存在");
        // A timed-out worker may still finish; a fresh request fences it under the merchant/customer lock.
        if("PROCESSING".equals(r.getStatus()) && r.getLeaseUntil().isBefore(now()))
            return new JoinReceipt(r.getRequestId(),"UNKNOWN","VERIFICATION_TIMEOUT",null);
        return receiptView(r);
    }
    private JoinReceipt receiptView(MemberJoinRequest r) {
        JoinResult result=null;
        if("SUCCEEDED".equals(r.getStatus())) {
            Member member=members.selectById(r.getMemberId());
            if(member==null) throw new BizException(ResultCode.UNAUTHORIZED);
            result=new JoinResult(String.valueOf(member.getId()),"MEMBER",mask(member.getPhoneEnc()));
        }
        return new JoinReceipt(r.getRequestId(),r.getStatus(),r.getReason(),result);
    }
    private void invalidateConsent(MemberJoinRequest r) {
        r.setStatus("FAILED");r.setReason("CONSENT_CHANGED");
        joins.update(null,new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<MemberJoinRequest>()
                .eq(MemberJoinRequest::getId,r.getId()).set(MemberJoinRequest::getStatus,"FAILED")
                .set(MemberJoinRequest::getReason,"CONSENT_CHANGED").set(MemberJoinRequest::getPhoneEnc,null));
        r.setPhoneEnc(null);
    }
    private MemberJoinRequest findJoin(Long customer,String id) {
        return joins.selectOne(new LambdaQueryWrapper<MemberJoinRequest>()
                .eq(MemberJoinRequest::getCustomerId,customer).eq(MemberJoinRequest::getRequestId,id));
    }
    private boolean currentConsent(MemberJoinRequest r) {
        MerchantMembershipPolicy p=policy();
        return available(p) && p.getConsentVersion().equals(r.getConsentVersion()) && requestDigest(p.getConsentText()).equals(r.getConsentTextHash());
    }
    private void checkConsent(String version,String hash) {
        MerchantMembershipPolicy p=policy();
        if(!available(p)) throw new BizException(3013,"门店尚未配置会员协议，请继续游客点餐");
        if(!p.getConsentVersion().equals(version) || !requestDigest(p.getConsentText()).equals(hash))
            throw new BizException(3014,"会员协议已更新，请重新阅读确认");
    }
    private <T>T tx(java.util.function.Supplier<T> work) {
        return new org.springframework.transaction.support.TransactionTemplate(transactions).execute(s->work.get());
    }
    private LocalDateTime now() {return LocalDateTime.now(ZoneId.of("Asia/Shanghai"));}
    private String requestDigest(String value) {
        try { return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8))); }
        catch(java.security.NoSuchAlgorithmException e) {throw new IllegalStateException(e);}
    }
    private void lockMerchant() {
        if (merchants.selectOne(new LambdaQueryWrapper<Merchant>().eq(Merchant::getId,TenantContext.getTenantId()).last("FOR UPDATE"))==null)
            throw new BizException(ResultCode.UNAUTHORIZED);
    }
    private String mask(byte[] enc) {
        if (enc==null) return null;
        String p=cipher.decryptToString(enc);
        return p==null||p.length()!=11?null:p.substring(0,3)+"****"+p.substring(7);
    }
}
