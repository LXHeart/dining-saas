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

/** Observe and delay genuine JDBC only: never supplies a result or invents a successful SQL operation. */
@TestConfiguration(proxyBeanMethods=false)
class Audit12ProductSupplementProbe {
 static volatile long tenant=-1;static volatile boolean tracked=true,race=false;
 static volatile CountDownLatch firstAcquired=new CountDownLatch(1),secondEntered=new CountDownLatch(1),release=new CountDownLatch(1);
 static final AtomicLong conns=new AtomicLong();static final AtomicInteger enters=new AtomicInteger();static volatile Thread waitingThread;
 static final List<Object> EVENTS=new CopyOnWriteArrayList<>();
 static void arm(long t,boolean tr){tenant=t;tracked=tr;race=true;enters.set(0);firstAcquired=new CountDownLatch(1);secondEntered=new CountDownLatch(1);release=new CountDownLatch(1);waitingThread=null;}
 static synchronized void record(String type,Object v){EVENTS.add(Map.of("type",type,"nano",System.nanoTime(),"thread",Thread.currentThread().getName(),"value",v));try{Audit12ProductSupplementSupport.J.writerWithDefaultPrettyPrinter().writeValue(Audit12ProductSupplementSupport.OUT.resolve("jdbc-events.json").toFile(),EVENTS);}catch(Exception e){throw new IllegalStateException(e);}}
 static Object call(Object t,Method m,Object[] args)throws Throwable{try{return m.invoke(t,args);}catch(InvocationTargetException e){throw e.getCause();}}
 @Bean static BeanPostProcessor productSupplementObserver(){return new BeanPostProcessor(){public Object postProcessAfterInitialization(Object bean,String name){if(!(bean instanceof DataSource d))return bean;return Proxy.newProxyInstance(DataSource.class.getClassLoader(),new Class<?>[]{DataSource.class},(p,m,a)->{var x=call(d,m,a);return m.getName().equals("getConnection")&&x instanceof Connection c?conn(c):x;});}};}
 static Connection conn(Connection c){long serial=conns.incrementAndGet();return (Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[]{Connection.class},(p,m,a)->{
  Object x=call(c,m,a);if(Set.of("commit","rollback").contains(m.getName()))record(m.getName(),Map.of("connection",serial));
  if(m.getName().equals("prepareStatement")&&x instanceof PreparedStatement s){String sql=(String)a[0];Map<Integer,Object> params=new TreeMap<>();return Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),new Class<?>[]{PreparedStatement.class},(q,n,b)->{
   if(n.getName().startsWith("set")&&b!=null&&b.length>=2&&b[0] instanceof Integer i)params.put(i,n.getName().equals("setNull")?null:b[1]);
   boolean exec=n.getName().startsWith("execute");boolean relevant=exec&&sql.matches("(?is).*(merchant |shop |admin_user|dish|sku|catalog_command_receipt|opening_source_revision|point_account|point_flow|stored_account|stored_flow|member_asset_adjustment|admin_operation_log).*" );
   boolean target=exec&&race&&params.values().stream().anyMatch(v->v instanceof Number z&&z.longValue()==tenant)&&(tracked?sql.equals("SELECT id,status FROM merchant WHERE id=? FOR UPDATE"):(sql.contains("FROM admin_user WHERE")&&sql.endsWith("FOR UPDATE")));
   int position=target?enters.incrementAndGet():0;
   if(target){record("LOCK_ENTER",Map.of("position",position,"connection",serial,"sql",sql,"params",new TreeMap<>(params)));if(position==2){waitingThread=Thread.currentThread();secondEntered.countDown();}}
   if(relevant)record("SQL_ENTER",Map.of("connection",serial,"sql",sql,"params",new TreeMap<>(params),"autoCommit",c.getAutoCommit()));
   Object value;try{value=call(s,n,b);}catch(Throwable e){if(relevant)record("SQL_ERROR",Map.of("connection",serial,"sql",sql,"message",String.valueOf(e.getMessage())));throw e;}
   if(relevant)record("SQL_RETURN",Map.of("connection",serial,"sql",sql,"result",String.valueOf(value)));
   if(target){record("LOCK_ACQUIRED",Map.of("position",position,"connection",serial));if(position==1){firstAcquired.countDown();if(!release.await(6,TimeUnit.SECONDS))throw new SQLException("PS12 lock observation timed out");}}
   return value;
  });}return x;
 });}
}
