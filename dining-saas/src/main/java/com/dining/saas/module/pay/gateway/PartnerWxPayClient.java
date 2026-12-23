package com.dining.saas.module.pay.gateway;

import com.dining.saas.module.pay.service.ServiceProviderSettings;
import com.dining.saas.module.pay.entity.MerchantPayConfig;
import com.dining.saas.module.pay.crypto.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.X509EncodedKeySpec;
import java.time.*;
import java.util.*;

/** Ordinary service-provider v3 protocol. Every response is authenticated before interpretation. */
@Component @RequiredArgsConstructor
public class PartnerWxPayClient {
    private final ServiceProviderSettings settings;
    private final SecretCipher cipher;
    private final ObjectMapper json;
    public String upload(MerchantPayConfig c,byte[] bytes){
        boolean png=bytes.length>=8 && bytes[0]==(byte)137 && bytes[1]==80 && bytes[2]==78 && bytes[3]==71 && bytes[4]==13 && bytes[5]==10 && bytes[6]==26 && bytes[7]==10;
        boolean jpg=bytes.length>=3 && bytes[0]==(byte)255 && bytes[1]==(byte)216 && bytes[2]==(byte)255;
        if(bytes.length==0||bytes.length>5*1024*1024||(!png&&!jpg))throw new WxPayGateway.WxPayException("PARAM_ERROR","请上传5MB以内的JPG或PNG图片");
        try{
            String filename=png?"material.png":"material.jpg",path="/v3/merchant/media/upload",boundary="WechatUpload"+UUID.randomUUID().toString().replace("-","");
            String meta=json.createObjectNode().put("filename",filename).put("sha256",HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))).toString();
            var stream=new java.io.ByteArrayOutputStream();
            stream.write(("--"+boundary+"\r\nContent-Disposition: form-data; name=\"meta\"\r\nContent-Type: application/json\r\n\r\n"+meta+"\r\n--"+boundary+"\r\nContent-Disposition: form-data; name=\"file\"; filename=\""+filename+"\"\r\nContent-Type: "+(png?"image/png":"image/jpeg")+"\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            stream.write(bytes);stream.write(("\r\n--"+boundary+"--\r\n").getBytes(StandardCharsets.UTF_8));
            var request=HttpRequest.newBuilder(URI.create(settings.getHost()+path)).timeout(Duration.ofSeconds(30))
                .header("Accept","application/json").header("Content-Type","multipart/form-data; boundary="+boundary)
                .header("Authorization",WxPayRequestSigner.authorization(c.getSpMchId(),c.getCertSerialNo(),cipher.decryptToString(c.getPrivateKeyEnc()),"POST",path,meta))
                .POST(HttpRequest.BodyPublishers.ofByteArray(stream.toByteArray())).build();
            var result=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build().send(request,HttpResponse.BodyHandlers.ofString());
            verify(c,result.headers().firstValue("Wechatpay-Serial").orElse(null),result.headers().firstValue("Wechatpay-Timestamp").orElse(null),result.headers().firstValue("Wechatpay-Nonce").orElse(null),result.headers().firstValue("Wechatpay-Signature").orElse(null),result.body());
            String id=json.readTree(result.body()).path("media_id").asText("");if(result.statusCode()!=200||id.isBlank()||id.length()>256)throw new WxPayGateway.WxPayException("MEDIA_ERROR","材料上传未成功，请重试");return id;
        }catch(WxPayGateway.WxPayException e){throw e;}catch(Exception e){if(e instanceof InterruptedException)Thread.currentThread().interrupt();throw new WxPayGateway.WxPayException("MEDIA_ERROR","材料上传未完成，请重试");}
    }
    public JsonNode call(MerchantPayConfig c,String method,String path,JsonNode body){
        String payload=body==null?"":body.toString();
        var request=HttpRequest.newBuilder(URI.create(settings.getHost()+path)).timeout(Duration.ofSeconds(15))
            .header("Accept","application/json").header("Content-Type","application/json")
            .header("Wechatpay-Serial",c.getWechatSerial())
            .header("Authorization",WxPayRequestSigner.authorization(c.getSpMchId(),c.getCertSerialNo(),cipher.decryptToString(c.getPrivateKeyEnc()),method,path,payload))
            .method(method,payload.isEmpty()?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(payload)).build();
        HttpResponse<String> result;
        try{result=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build().send(request,HttpResponse.BodyHandlers.ofString());}
        catch(Exception failure){if(failure instanceof InterruptedException)Thread.currentThread().interrupt();throw new WxPayGateway.WxPayException("NETWORK_ERROR","微信支付响应未取得，请查询原申请");}
        verify(c,result.headers().firstValue("Wechatpay-Serial").orElse(null),result.headers().firstValue("Wechatpay-Timestamp").orElse(null),
            result.headers().firstValue("Wechatpay-Nonce").orElse(null),result.headers().firstValue("Wechatpay-Signature").orElse(null),result.body());
        try{
            JsonNode node=result.body().isBlank()?json.createObjectNode():json.readTree(result.body());
            if(result.statusCode()<200 || result.statusCode()>=300){
                String code=node.path("code").asText("HTTP_"+result.statusCode());
                String no=path.contains("/refunds/")?path.substring(path.lastIndexOf('/')+1).split("\\?")[0]:null;
                throw new WxPayGateway.WxPayException(code,"微信支付返回 "+code,result.statusCode(),true,"GET".equals(method)?RefundChannelResult.Source.QUERY:RefundChannelResult.Source.APPLY,c.getMchId(),no);
            }
            return node;
        }catch(WxPayGateway.WxPayException e){throw e;}
        catch(Exception e){throw new WxPayGateway.WxPayException("PARSE_ERROR","微信支付响应无法读取，请查询原申请");}
    }
    public static PublicKey publicKey(String pem){
        try{
            if(pem.contains("BEGIN CERTIFICATE"))return WxPayV3Crypto.parsePem(pem);
            String raw=pem.replace("-----BEGIN PUBLIC KEY-----","").replace("-----END PUBLIC KEY-----","").replaceAll("\\s","");
            return KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(raw)));
        }catch(Exception e){throw new WxPayGateway.WxPayException("SIGNATURE_ERROR","平台微信支付验签密钥不可用");}
    }
    public static void verify(MerchantPayConfig c,String serial,String timestamp,String nonce,String signature,String body){
        try{
            long now=Instant.now().getEpochSecond(),signed=Long.parseLong(timestamp);
            if(!Objects.equals(c.getWechatSerial(),serial)||Math.abs(now-signed)>300||nonce==null||signature==null
                || !WxPayV3Crypto.verifyRsa(publicKey(c.getWechatPublicKey()),signature,timestamp,nonce,body))throw new IllegalArgumentException();
        }catch(RuntimeException invalid){throw new WxPayGateway.WxPayException("SIGNATURE_ERROR","微信支付响应验签失败，结果待核对");}
    }
    public String prepay(MerchantPayConfig c,WxPayGateway.JsapiOrder order){
        ObjectNode body=json.createObjectNode();body.put("sp_appid",order.appid());body.put("sp_mchid",c.getSpMchId());body.put("sub_mchid",c.getMchId());
        body.put("description",order.description());body.put("out_trade_no",order.outTradeNo());body.put("notify_url",order.notifyUrl());
        body.putObject("amount").put("total",order.amount()).put("currency","CNY");body.putObject("payer").put("sp_openid",order.openid());
        if(order.expireAt()!=null)body.put("time_expire",order.expireAt().atZone(ZoneId.of("Asia/Shanghai")).toOffsetDateTime().toString());
        String id=call(c,"POST","/v3/pay/partner/transactions/jsapi",body).path("prepay_id").asText("");
        if(id.isBlank())throw new WxPayGateway.WxPayException("NO_PREPAY_ID","支付准备结果未知，请查询原单");return id;
    }
    public RefundChannelResult refund(MerchantPayConfig c,WxPayGateway.RefundApply a){
        ObjectNode body=json.createObjectNode();body.put("sub_mchid",c.getMchId());body.put("out_trade_no",a.paymentNo());body.put("out_refund_no",a.outRefundNo());body.put("reason",a.reason());body.put("notify_url",a.notifyUrl());
        body.putObject("amount").put("refund",a.refund()).put("total",a.total()).put("currency","CNY");
        return refundResult(c,call(c,"POST","/v3/refund/domestic/refunds",body),RefundChannelResult.Source.APPLY);
    }
    public RefundChannelResult queryRefund(MerchantPayConfig c,String no){return refundResult(c,call(c,"GET","/v3/refund/domestic/refunds/"+encode(no)+"?sub_mchid="+encode(c.getMchId()),null),RefundChannelResult.Source.QUERY);}
    private RefundChannelResult refundResult(MerchantPayConfig c,JsonNode node,RefundChannelResult.Source source){
        if(node.hasNonNull("sub_mchid")&&!c.getMchId().equals(node.path("sub_mchid").asText()))throw new WxPayGateway.WxPayException("UNTRUSTED_REFUND","退款子商户不匹配");
        var normalized=node.deepCopy();
        if(normalized.hasNonNull("mchid")){
            if(!c.getSpMchId().equals(normalized.path("mchid").asText()))throw new WxPayGateway.WxPayException("UNTRUSTED_REFUND","退款服务商不匹配");
            ((ObjectNode)normalized).put("mchid",c.getMchId());
        }
        return RefundChannelResult.parse(normalized,c.getMchId(),source);
    }
    public JsonNode queryOrder(MerchantPayConfig c,String no){return call(c,"GET","/v3/pay/partner/transactions/out-trade-no/"+encode(no)+"?sp_mchid="+encode(c.getSpMchId())+"&sub_mchid="+encode(c.getMchId()),null);}
    public void closeOrder(MerchantPayConfig c,String no){var body=json.createObjectNode().put("sp_mchid",c.getSpMchId()).put("sub_mchid",c.getMchId());call(c,"POST","/v3/pay/partner/transactions/out-trade-no/"+encode(no)+"/close",body);}
    public JsonNode tradeBill(MerchantPayConfig c,String date){if(!date.matches("\\d{4}-\\d{2}-\\d{2}"))throw new IllegalArgumentException("Invalid bill date");return call(c,"GET","/v3/bill/tradebill?bill_date="+date+"&bill_type=ALL&sub_mchid="+encode(c.getMchId()),null);}
    public static String encode(String value){return URLEncoder.encode(value,StandardCharsets.UTF_8).replace("+","%20");}
}
