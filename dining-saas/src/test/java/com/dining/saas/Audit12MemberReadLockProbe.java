package com.dining.saas;

import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import javax.sql.DataSource;
import java.lang.reflect.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Actual driver-only observation. No synthetic results, SQL rewrites or production hooks. */
@TestConfiguration(proxyBeanMethods=false)
class Audit12MemberReadLockProbe {
    static volatile boolean count;
    static volatile long merchant=-1;
    static final List<Map<String,Object>> observations=new CopyOnWriteArrayList<>();
    static final AtomicBoolean held=new AtomicBoolean();
    static volatile CountDownLatch acquired=new CountDownLatch(1),entered=new CountDownLatch(2),release=new CountDownLatch(1);
    static void clear(){count=false;merchant=-1;release.countDown();observations.clear();}
    static void measure(){clear();count=true;}
    static void compete(long tenant){clear();merchant=tenant;held.set(false);acquired=new CountDownLatch(1);entered=new CountDownLatch(2);release=new CountDownLatch(1);}
    static Object call(Object target,Method m,Object[] a)throws Throwable{try{return m.invoke(target,a);}catch(InvocationTargetException e){throw e.getCause();}}
    static void record(String phase,String sql){observations.add(Map.of("phase",phase,"sql",sql,"thread",Thread.currentThread().getId(),"nanos",System.nanoTime()));}
    @Bean static BeanPostProcessor memberReadLockObservation(){return new BeanPostProcessor(){@Override public Object postProcessAfterInitialization(Object bean,String name){if(!(bean instanceof DataSource ds))return bean;return Proxy.newProxyInstance(DataSource.class.getClassLoader(),new Class<?>[]{DataSource.class},(p,m,a)->{var value=call(ds,m,a);return m.getName().equals("getConnection")&&value instanceof Connection c?connection(c):value;});}};}
    static Connection connection(Connection c){return (Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[]{Connection.class},(p,m,a)->{var result=call(c,m,a);if(!m.getName().equals("prepareStatement")||!(result instanceof PreparedStatement statement))return result;String sql=(String)a[0];Map<Integer,Object> params=new HashMap<>();return Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),new Class<?>[]{PreparedStatement.class},(q,method,args)->{
        if(method.getName().startsWith("set")&&args!=null&&args.length>=2&&args[0] instanceof Integer index)params.put(index,args[1]);
        boolean execute=method.getName().startsWith("execute");boolean parent=execute&&merchant>0&&sql.matches("(?is)SELECT id(?:,status)? FROM merchant WHERE id=\\? FOR UPDATE")&&params.get(1) instanceof Number n&&n.longValue()==merchant;
        if(execute&&count)record("SQL",sql);
        if(execute&&merchant>0&&sql.toUpperCase(Locale.ROOT).contains("FOR UPDATE"))record("LOCK_ENTER",sql);
        if(parent)entered.countDown();
        var value=call(statement,method,args);
        if(parent){record("MERCHANT_RETURN",sql);if(held.compareAndSet(false,true)){acquired.countDown();try{if(!release.await(15,TimeUnit.SECONDS))throw new SQLException("MR12 normal policy/catalog barrier timed out");}catch(InterruptedException e){Thread.currentThread().interrupt();throw new SQLException(e);}}}
        return value;
    });});}
}
