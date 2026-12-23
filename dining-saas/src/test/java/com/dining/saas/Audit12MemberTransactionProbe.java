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

/** Test-only observation around the actual MySQL driver. Never synthesizes SQL rows or commits. */
@TestConfiguration(proxyBeanMethods=false)
class Audit12MemberTransactionProbe {
    static volatile long afterApprovalId=-1,raceApplicant=-1,loseExecutionId=-1,loseApprovalId=-1;
    static volatile CountDownLatch committed=new CountDownLatch(1),continueExecution=new CountDownLatch(1);
    static volatile CountDownLatch driverEntered=new CountDownLatch(2);
    static volatile CountDownLatch raceAttempts=new CountDownLatch(2),raceGo=new CountDownLatch(1),firstAcquired=new CountDownLatch(1),releaseFirst=new CountDownLatch(1);
    static final AtomicBoolean first=new AtomicBoolean();
    static final Set<Long> raceThreads=ConcurrentHashMap.newKeySet();
    static final List<String> observations=new CopyOnWriteArrayList<>();
    static void approval(long id){afterApprovalId=id;committed=new CountDownLatch(1);continueExecution=new CountDownLatch(1);observations.clear();}
    static void race(long applicant){raceApplicant=applicant;driverEntered=new CountDownLatch(2);first.set(false);raceThreads.clear();raceAttempts=new CountDownLatch(2);raceGo=new CountDownLatch(1);firstAcquired=new CountDownLatch(1);releaseFirst=new CountDownLatch(1);observations.clear();}
    static void clear(){afterApprovalId=-1;raceApplicant=-1;loseExecutionId=-1;loseApprovalId=-1;continueExecution.countDown();raceGo.countDown();releaseFirst.countDown();}
    static Object invoke(Object target,Method method,Object[] args)throws Throwable{try{return method.invoke(target,args);}catch(InvocationTargetException e){throw e.getCause();}}
    static void await(CountDownLatch latch)throws SQLException{try{if(!latch.await(20,TimeUnit.SECONDS))throw new SQLException("M12 probe barrier timed out");}catch(InterruptedException e){Thread.currentThread().interrupt();throw new SQLException("M12 probe interrupted");}}
    @Bean static BeanPostProcessor memberDriverObservation(){return new BeanPostProcessor(){
        @Override public Object postProcessAfterInitialization(Object bean,String name){if(!(bean instanceof DataSource source))return bean;
            return Proxy.newProxyInstance(DataSource.class.getClassLoader(),new Class<?>[]{DataSource.class},(p,m,args)->{Object result=invoke(source,m,args);return m.getName().equals("getConnection")&&result instanceof Connection c?connection(c):result;});
        }
    };}
    static Connection connection(Connection actual){AtomicBoolean approval=new AtomicBoolean(),loseExecution=new AtomicBoolean(),loseApproval=new AtomicBoolean();return (Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[]{Connection.class},(p,m,args)->{
        Object result=invoke(actual,m,args);
        if(m.getName().equals("prepareStatement")&&result instanceof PreparedStatement statement){String sql=(String)args[0];Map<Integer,Object> values=new HashMap<>();return Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),new Class<?>[]{PreparedStatement.class},(q,method,a)->{
            if(method.getName().startsWith("set")&&a!=null&&a.length>=2&&a[0] instanceof Integer index)values.put(index,a[1]);
            boolean execute=method.getName().startsWith("execute");
            if(execute&&sql.startsWith("UPDATE member_asset_adjustment SET status='EXECUTING',reviewer_id")&&Objects.equals(values.get(3),afterApprovalId))approval.set(true);
            if(execute&&sql.startsWith("UPDATE member_asset_adjustment SET status='EXECUTING',reviewer_id")&&Objects.equals(values.get(3),loseApprovalId))loseApproval.set(true);
            if(execute&&sql.startsWith("UPDATE member_asset_adjustment SET status='SUCCEEDED'")&&Objects.equals(values.get(5),loseExecutionId))loseExecution.set(true);
            boolean race=execute&&sql.equals("SELECT id FROM admin_user WHERE merchant_id=? AND id=? FOR UPDATE")&&values.get(2) instanceof Number n&&n.longValue()==raceApplicant&&raceThreads.add(Thread.currentThread().getId());
            if(race){observations.add("SQL_LOCK_ATTEMPT "+Thread.currentThread().getId());raceAttempts.countDown();await(raceGo);}
            if(race){observations.add("MYSQL_LOCK_CALL_ENTER "+Thread.currentThread().getId()+" "+System.nanoTime());driverEntered.countDown();}
            Object value=invoke(statement,method,a);
            if(race){observations.add("MYSQL_LOCK_CALL_RETURN "+Thread.currentThread().getId()+" "+System.nanoTime());if(first.compareAndSet(false,true)){firstAcquired.countDown();await(releaseFirst);}}
            return value;
        });}
        if(m.getName().equals("commit")&&(loseExecution.compareAndSet(true,false)||loseApproval.compareAndSet(true,false))){observations.add("MYSQL_COMMIT_RETURNED_ACK_FAILURE_INJECTED");throw new SQLTransientConnectionException("M12 controlled commit acknowledgement loss");}
        if(m.getName().equals("commit")&&approval.compareAndSet(true,false)){observations.add("MYSQL_APPROVAL_COMMIT_RETURNED");committed.countDown();await(continueExecution);}
        return result;
    });}
}
