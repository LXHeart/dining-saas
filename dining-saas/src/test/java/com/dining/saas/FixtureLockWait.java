package com.dining.saas;

import org.springframework.jdbc.core.JdbcTemplate;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

/** Observes an actual InnoDB waiter blocked by the exact captured connection. */
final class FixtureLockWait {
    static void release(CountDownLatch latch){
        try{assertTrue(latch.await(8,TimeUnit.SECONDS),"Release the held transaction");}
        catch(InterruptedException error){Thread.currentThread().interrupt();throw new IllegalStateException(error);}
    }
    static void await(JdbcTemplate jdbc,String table,long blocker)throws InterruptedException{
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while(System.nanoTime()<until){
            var rows=jdbc.queryForList("SELECT requested.LOCK_DATA,rt.PROCESSLIST_ID AS waiter FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks blocked ON blocked.ENGINE_LOCK_ID=w.BLOCKING_ENGINE_LOCK_ID JOIN performance_schema.threads bt ON bt.THREAD_ID=blocked.THREAD_ID JOIN performance_schema.data_locks requested ON requested.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID JOIN performance_schema.threads rt ON rt.THREAD_ID=requested.THREAD_ID WHERE blocked.OBJECT_SCHEMA=DATABASE() AND blocked.OBJECT_NAME=? AND bt.PROCESSLIST_ID=?",table,blocker);
            if(!rows.isEmpty()){System.out.println("W1b actual lock wait table="+table+", blocker="+blocker+", waiters="+rows);return;}
            Thread.sleep(10);
        }
        fail("No actual "+table+" row lock waiter for connection "+blocker);
    }
}
