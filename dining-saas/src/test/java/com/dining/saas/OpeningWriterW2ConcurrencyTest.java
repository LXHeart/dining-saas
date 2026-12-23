package com.dining.saas;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w2-enabled=true","dining.opening.writer-w1a-enabled=true"})
class OpeningWriterW2ConcurrencyTest extends OpeningWriterW2Cases {
    @Autowired PlatformTransactionManager manager;
    TransactionTemplate tx(){var t=new TransactionTemplate(manager);t.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);return t;}
    @ParameterizedTest @ValueSource(strings={"merchant_entitlement_guard","merchant","opening_source_revision"})
    void actualGuardMerchantAndSourceLocksSerializeTheCommand(String table)throws Exception{
        var held=new CountDownLatch(1);var release=new CountDownLatch(1);var blocker=new AtomicLong();var pool=Executors.newFixedThreadPool(2);
        try{
            var lock=pool.submit(()->tx().execute(t->{jdbc.queryForList("SELECT * FROM "+table+" WHERE "+(table.equals("merchant")?"id":"merchant_id")+"=? FOR UPDATE",M);blocker.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));held.countDown();FixtureLockWait.release(release);return null;}));
            assertTrue(held.await(5,TimeUnit.SECONDS));var write=pool.submit(()->send("INIT"));FixtureLockWait.await(jdbc,table,blocker.get());assertFalse(write.isDone());
            release.countDown();lock.get(5,TimeUnit.SECONDS);ok(write.get(10,TimeUnit.SECONDS));assertEquals(8L,jdbc.queryForObject("SELECT revision FROM opening_source_revision WHERE merchant_id=? AND domain='SERVICE'",Long.class,M));
        }finally{release.countDown();pool.shutdown();assertTrue(pool.awaitTermination(15,TimeUnit.SECONDS));}
    }
    @Test void guardInsertedAfterMissingReadRejectsWithoutReverseLockAndCanRetry()throws Exception{
        jdbc.update("DELETE FROM merchant_entitlement_guard WHERE merchant_id=?",M);var held=new CountDownLatch(1);var release=new CountDownLatch(1);var hit=new AtomicBoolean();var pool=Executors.newSingleThreadExecutor();
        OpeningWriterW1aTest.afterSql=q->{if(q.startsWith("SELECT * FROM merchant_entitlement_guard")&&q.endsWith("FOR UPDATE")&&hit.compareAndSet(false,true)){held.countDown();FixtureLockWait.release(release);}};
        try{
            var write=pool.submit(()->send("INIT"));assertTrue(held.await(5,TimeUnit.SECONDS));
            // A real second RC transaction follows guard-before-merchant and commits while the first read is paused.
            tx().executeWithoutResult(t->{jdbc.update("INSERT INTO merchant_entitlement_guard(merchant_id,version,current_subscription_id) VALUES(?,0,NULL)",M);jdbc.queryForList("SELECT id FROM merchant WHERE id=? FOR UPDATE",M);});
            var before=snapshot();release.countDown();assertEquals(3014,write.get(10,TimeUnit.SECONDS).path("code").asInt());OpeningWriterW1aTest.afterSql=null;assertEquals(before,snapshot());ok(send("INIT"));
        }finally{release.countDown();OpeningWriterW1aTest.afterSql=null;pool.shutdown();assertTrue(pool.awaitTermination(15,TimeUnit.SECONDS));}
    }
    @Test void actualSourceLockTimeoutRollsBackAndFreshCommandSucceeds()throws Exception{
        var before=snapshot();var held=new CountDownLatch(1);var release=new CountDownLatch(1);var blocker=new AtomicLong();var pool=Executors.newFixedThreadPool(2);
        try{
            var lock=pool.submit(()->tx().execute(t->{jdbc.queryForList("SELECT revision FROM opening_source_revision WHERE merchant_id=? FOR UPDATE",M);blocker.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));held.countDown();try{assertTrue(release.await(20,TimeUnit.SECONDS));}catch(InterruptedException e){throw new IllegalStateException(e);}return null;}));
            assertTrue(held.await(5,TimeUnit.SECONDS));long start=System.nanoTime();var write=pool.submit(()->send("INIT"));FixtureLockWait.await(jdbc,"opening_source_revision",blocker.get());var r=write.get(15,TimeUnit.SECONDS);long elapsed=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);
            assertNotEquals(0,r.path("code").asInt());assertTrue(elapsed>=8000&&elapsed<15000,"bounded timeout "+elapsed);release.countDown();lock.get(5,TimeUnit.SECONDS);assertEquals(before,snapshot());ok(send("INIT"));System.out.println("W2_TIMEOUT source-lock elapsedMs="+elapsed+", fullTenantRollback=true");
        }finally{release.countDown();pool.shutdown();assertTrue(pool.awaitTermination(20,TimeUnit.SECONDS));}
    }
    @Test void sourceTailCannotCommitAfterItsTransactionBudgetHasExpired(){
        var before=snapshot();var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=q->{if(q.startsWith("UPDATE opening_source_revision")&&hit.compareAndSet(false,true))try{Thread.sleep(10250);}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}};
        var result=send("INIT");OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertNotEquals(0,result.path("code").asInt());assertEquals(before,snapshot());ok(send("INIT"));
    }

}
