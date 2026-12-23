package com.dining.saas;

import com.dining.saas.module.order.mapper.RefundOrderMapper;
import com.dining.saas.module.stored.mapper.StoredRefundOrderMapper;
import com.dining.saas.module.pay.gateway.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.ibatis.annotations.Update;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.*;
import static org.junit.jupiter.api.Assertions.*;

/** Executes the production success SQL on H2; no claim about MySQL locking or tenant interception. */
class FinanceTimeSqlR1Test {
    JdbcTemplate database(){var ds=new JdbcDataSource();ds.setURL("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1");return new JdbcTemplate(ds);}
    int update(JdbcTemplate jdbc, Class<?> mapper, String method, Map<String,Object> values) {
        var found=Arrays.stream(mapper.getMethods()).filter(x->x.getName().equals(method)).findFirst().orElseThrow();
        String sql=String.join(" ",found.getAnnotation(Update.class).value());var matcher=Pattern.compile("#\\{(\\w+)\\}").matcher(sql);
        var args=new ArrayList<Object>();while(matcher.find())args.add(values.get(matcher.group(1)));
        return jdbc.update(sql.replaceAll("#\\{\\w+\\}","?"),args.toArray());
    }
    @Test void orderCasPersistsExplicitBusinessTimeAndNeverRewritesDuplicate() {
        var jdbc=database();jdbc.execute("CREATE TABLE refund_order(refund_no VARCHAR(30),status INT,execution_phase VARCHAR(30),wx_refund_id VARCHAR(30),refunded_at TIMESTAMP(3),wxpay_amount BIGINT,cash_amount BIGINT,channel_status VARCHAR(30),channel_confirmed_at TIMESTAMP(3),channel_result_json VARCHAR(4000))");
        var at=LocalDateTime.of(2026,11,28,23,59,30);
        jdbc.update("INSERT INTO refund_order VALUES('R',0,'CONFIRMED','WX',NULL,100,0,'SUCCESS',?,'{}')",at);
        var args=new HashMap<String,Object>();args.put("refundNo","R");args.put("businessAt",at);
        assertEquals(1,update(jdbc,RefundOrderMapper.class,"markSucceeded",args));
        assertEquals(at,jdbc.queryForObject("SELECT refunded_at FROM refund_order",LocalDateTime.class));
        args.put("businessAt",at.plusDays(1));assertEquals(0,update(jdbc,RefundOrderMapper.class,"markSucceeded",args));
        assertEquals(at,jdbc.queryForObject("SELECT refunded_at FROM refund_order",LocalDateTime.class));
        jdbc.update("UPDATE refund_order SET status=0,execution_phase='CONFIRMED',refunded_at=NULL");args.put("businessAt",null);
        assertEquals(0,update(jdbc,RefundOrderMapper.class,"markSucceeded",args));assertNull(jdbc.queryForObject("SELECT refunded_at FROM refund_order",LocalDateTime.class));
    }
    @Test void storedParentCasUsesSuppliedLatestTimeAndNullCannotComplete() {
        var jdbc=database();jdbc.execute("CREATE TABLE stored_refund_order(refund_no VARCHAR(30),status INT,wx_refund_ids VARCHAR(100),refunded_at TIMESTAMP(3))");
        jdbc.update("INSERT INTO stored_refund_order VALUES('SR',0,NULL,NULL)");var args=new HashMap<String,Object>();args.put("refundNo","SR");args.put("wxRefundIds","WX1;WX2");
        assertEquals(0,update(jdbc,StoredRefundOrderMapper.class,"complete",args));
        var last=LocalDateTime.of(2026,11,29,0,1,30);args.put("businessAt",last);
        assertEquals(1,update(jdbc,StoredRefundOrderMapper.class,"complete",args));
        args.put("businessAt",last.plusHours(9));assertEquals(0,update(jdbc,StoredRefundOrderMapper.class,"complete",args));
        assertEquals(last,jdbc.queryForObject("SELECT refunded_at FROM stored_refund_order",LocalDateTime.class));
    }
    @Test void offsetTimeIsConvertedToShanghaiAndMalformedOrAbsentTimeCannotConfirm() throws Exception {
        var json=new ObjectMapper();var n=json.createObjectNode();n.put("out_refund_no","R").put("refund_id","WX").put("out_trade_no","P").put("transaction_id","T").put("status","SUCCESS");
        n.putObject("amount").put("refund",100).put("total",1000).put("currency","CNY");
        n.put("success_time","2026-11-28T15:59:30Z");var result=RefundChannelResult.parse(n,"M",RefundChannelResult.Source.QUERY);
        result.requireMatch("R","P","T","M",100,1000);assertEquals(LocalDateTime.of(2026,11,28,23,59,30),result.successTime());
        for(String invalid:List.of("2026-11-28T23:59:30","not-a-date","2026-13-99T25:00:00+08:00")){
            n.put("success_time",invalid);assertThrows(WxPayGateway.WxPayException.class,()->RefundChannelResult.parse(n,"M",RefundChannelResult.Source.QUERY));
        }
        n.remove("success_time");var missing=RefundChannelResult.parse(n,"M",RefundChannelResult.Source.QUERY);
        assertThrows(WxPayGateway.WxPayException.class,()->missing.requireMatch("R","P","T","M",100,1000));
    }
}
