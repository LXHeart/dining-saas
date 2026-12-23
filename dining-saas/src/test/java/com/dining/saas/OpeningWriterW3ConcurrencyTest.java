package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties={"dining.opening.writer-w3-enabled=true"})
@Import(OpeningWriterW1aTest.Observation.class)
class OpeningWriterW3ConcurrencyTest extends OpeningWriterW3Fixture {
    int write(){var u=new CurrentUser();u.setUserId(A);u.setMerchantId(M);u.setTokenType(TokenType.ADMIN);u.setSuperAdmin(true);u.setTokenVersion(0);UserContext.set(u);TenantContext.setTenantId(M);try{dishes.changePrice(DISH,200L,null);return 0;}catch(BizException ex){return ex.getCode();}finally{UserContext.clear();TenantContext.clear();}}
    @ParameterizedTest @CsvSource({"merchant,false","shop,false","opening_source_revision,false","merchant,true","shop,true","opening_source_revision,true"})
    void realRowWaitAndTransactionBudget(String table,boolean timeout)throws Exception{
        jdbc.update("INSERT INTO opening_source_revision VALUES(?,'SHOP',?,'MENU',1,NOW(3))",M,S);var before=snapshot();var held=new CountDownLatch(1);var release=new CountDownLatch(1);var blocker=new AtomicLong();var pool=Executors.newFixedThreadPool(2);
        try{
            var lock=pool.submit(()->new TransactionTemplate(manager).execute(tx->{
                if(table.equals("merchant"))jdbc.queryForList("SELECT id FROM merchant WHERE id=? FOR UPDATE",M);
                else if(table.equals("shop"))jdbc.queryForList("SELECT id FROM shop WHERE id=? FOR UPDATE",S);
                else jdbc.queryForList("SELECT revision FROM opening_source_revision WHERE merchant_id=? AND scope_type='SHOP' AND scope_id=? AND domain='MENU' FOR UPDATE",M,S);
                blocker.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));held.countDown();try{assertTrue(release.await(20,TimeUnit.SECONDS));}catch(InterruptedException e){throw new IllegalStateException(e);}return null;}));
            assertTrue(held.await(5,TimeUnit.SECONDS));long start=System.nanoTime();var writing=pool.submit(this::write);FixtureLockWait.await(jdbc,table,blocker.get());assertFalse(writing.isDone());
            if(timeout){assertThrows(ExecutionException.class,()->writing.get(15,TimeUnit.SECONDS));long elapsed=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);assertTrue(elapsed>=8000&&elapsed<15000,"timeout millis "+elapsed);System.out.println("W3_TIMEOUT table="+table+", elapsedMs="+elapsed);release.countDown();lock.get(5,TimeUnit.SECONDS);assertEquals(before,snapshot());assertEquals(0,write());}
            else{release.countDown();lock.get(5,TimeUnit.SECONDS);assertEquals(0,writing.get(5,TimeUnit.SECONDS));}
            assertEquals(2L,sources().get("SHOP:"+S+":MENU"));assertEquals(200L,jdbc.queryForObject("SELECT price FROM dish WHERE id=?",Long.class,DISH));
        }finally{release.countDown();pool.shutdownNow();assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS));}
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void merchantSerializesWriterAndRealTokenRevocation(boolean writerFirst)throws Exception{
        var held=new CountDownLatch(1);var release=new CountDownLatch(1);var blocker=new AtomicLong();var hit=new AtomicBoolean();var pool=Executors.newFixedThreadPool(2);
        if(writerFirst)OpeningWriterW1aTest.afterSql=q->{if(q.contains("FROM merchant WHERE id=? FOR UPDATE")&&hit.compareAndSet(false,true)){blocker.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));held.countDown();FixtureLockWait.release(release);}};
        Callable<Void> revoke=()->{new TransactionTemplate(manager).execute(tx->{jdbc.queryForList("SELECT id FROM merchant WHERE id=? FOR UPDATE",M);jdbc.update("UPDATE admin_user SET token_version=1 WHERE id=?",A);if(!writerFirst){blocker.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));held.countDown();FixtureLockWait.release(release);}return null;});return null;};
        try{
            Future<Integer> writing;Future<Void> revoking;
            if(writerFirst){writing=pool.submit(this::write);assertTrue(held.await(5,TimeUnit.SECONDS));revoking=pool.submit(revoke);}else{revoking=pool.submit(revoke);assertTrue(held.await(5,TimeUnit.SECONDS));writing=pool.submit(this::write);}
            FixtureLockWait.await(jdbc,"merchant",blocker.get());assertFalse(writing.isDone());assertFalse(revoking.isDone());release.countDown();assertEquals(writerFirst?0:2001,writing.get(5,TimeUnit.SECONDS));revoking.get(5,TimeUnit.SECONDS);OpeningWriterW1aTest.afterSql=null;
            assertEquals(writerFirst?200L:100L,jdbc.queryForObject("SELECT price FROM dish WHERE id=?",Long.class,DISH));assertEquals(writerFirst?1:0,sources().size());assertEquals(1,jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,A));
        }finally{release.countDown();pool.shutdownNow();assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS));}
    }
}
