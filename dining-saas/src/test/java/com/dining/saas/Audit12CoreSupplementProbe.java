package com.dining.saas;

import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import javax.sql.DataSource;
import java.lang.reflect.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Test observer wraps real JDBC operations; it never supplies rows or successful write results. */
@TestConfiguration(proxyBeanMethods=false)
class Audit12CoreSupplementProbe {
    static final List<Object> SQL=new CopyOnWriteArrayList<>();
    static volatile long raceTenant=-1;
    static volatile CountDownLatch calculated=new CountDownLatch(2),releaseCalculations=new CountDownLatch(1),firstLock=new CountDownLatch(1),releaseLock=new CountDownLatch(1),secondEntered=new CountDownLatch(2),assets=new CountDownLatch(2),firstCalculated=new CountDownLatch(1),allowNewCount=new CountDownLatch(1);
    static final Set<Long> ready=ConcurrentHashMap.newKeySet();
    static final AtomicBoolean first=new AtomicBoolean();
    static final AtomicLong connections=new AtomicLong();
    static void event(String type,Object value){SQL.add(Map.of("type",type,"nano",System.nanoTime(),"thread",Thread.currentThread().getName(),"value",value));try{Audit12CoreIntegrationSupport.save("driver-events",SQL);}catch(Exception e){throw new IllegalStateException(e);}}
    static Object call(Object target,Method method,Object[] args)throws Throwable{try{return method.invoke(target,args);}catch(InvocationTargetException e){throw e.getCause();}}
    static void waitFor(CountDownLatch latch)throws Exception{if(!latch.await(25,TimeUnit.SECONDS))throw new SQLException("S12 observation barrier timed out");}
    @Bean static BeanPostProcessor supplementDriver(){return new BeanPostProcessor(){public Object postProcessAfterInitialization(Object bean,String name){if(!(bean instanceof DataSource d))return bean;return Proxy.newProxyInstance(DataSource.class.getClassLoader(),new Class<?>[]{DataSource.class},(p,m,a)->{Object x=call(d,m,a);return m.getName().equals("getConnection")&&x instanceof Connection c?connection(c):x;});}};}
    static Connection connection(Connection c){long serial=connections.incrementAndGet();return (Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[]{Connection.class},(p,m,a)->{
        Object x=call(c,m,a);
        if(Set.of("commit","rollback").contains(m.getName()))event(m.getName(),Map.of("connection",serial));
        if(m.getName().equals("prepareStatement")&&x instanceof PreparedStatement s){String sql=(String)a[0];Map<Integer,Object> params=new LinkedHashMap<>();return Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),new Class<?>[]{PreparedStatement.class},(q,n,b)->{
            if(n.getName().startsWith("set")&&b!=null&&b.length>=2&&b[0] instanceof Integer i)params.put(i,n.getName().equals("setNull")?null:b[1]);
            boolean exec=n.getName().startsWith("execute");boolean relevant=sql.matches("(?is).*(coupon_instance|coupon_use_record|idempotent_commit|daily_check_log|daily_check_notify_cursor|wxpay_notify_log).*");
            long tid=Thread.currentThread().getId();boolean target=exec&&raceTenant>0&&params.values().stream().anyMatch(v->v instanceof Number z&&z.longValue()==raceTenant);
            boolean calculation=target&&sql.contains("COUNT(*) FROM wxpay_notify_log")&&sql.contains("received_at >=")&&ready.add(tid);
            boolean lock=target&&ready.contains(tid)&&sql.contains("daily_check_notify_cursor")&&sql.contains("FOR UPDATE");
            if(calculation&&Thread.currentThread().getName().equals("S12-new"))waitFor(allowNewCount);
            if(lock&&Thread.currentThread().getName().equals("S12-old"))waitFor(firstLock);
            if(lock){event("RACE_LOCK_ENTER",Map.of("connection",serial,"sql",sql));secondEntered.countDown();}
            if(exec&&relevant)event("SQL_ENTER",Map.of("connection",serial,"autoCommit",c.getAutoCommit(),"isolation",c.getTransactionIsolation(),"sql",sql,"params",new LinkedHashMap<>(params)));
            Object result;try{result=call(s,n,b);}catch(Throwable ex){if(exec&&relevant)event("SQL_ERROR",Map.of("connection",serial,"sql",sql,"message",ex.getMessage()));throw ex;}
            if(exec&&relevant)event("SQL_RETURN",Map.of("connection",serial,"sql",sql,"result",String.valueOf(result)));
            if(target&&sql.contains("INSERT INTO daily_check_log")&&Objects.equals(params.get(4),3)){assets.countDown();waitFor(assets);}
            if(calculation){event("RACE_CALCULATION_RETURNED",Map.of("connection",serial));firstCalculated.countDown();calculated.countDown();waitFor(releaseCalculations);}
            if(lock&&first.compareAndSet(false,true)){event("RACE_FIRST_LOCK_ACQUIRED",Map.of("connection",serial));firstLock.countDown();waitFor(releaseLock);}
            return result;
        });}return x;
    });}
}
