package com.dining.saas;

import com.dining.saas.common.BizException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties={"dining.opening.writer-w3-enabled=true"})
@Import(OpeningWriterW1aTest.Observation.class)
class OpeningWriterW3BoundaryTest extends OpeningWriterW3Fixture {
    @Test void unexpectedBusinessStateBeforeTheSourceTailIsRejected(){
        var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=q->{if(q.toLowerCase().startsWith("update dish ")&&hit.compareAndSet(false,true))jdbc.update("UPDATE dish SET name='Unexpected' WHERE id=?",DISH);};
        assertEquals(3013,assertThrows(BizException.class,()->dishes.changePrice(DISH,200L,null)).getCode());
        OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"BACKWARD","NEGATIVE","MAX_PLUS_ONE","THROW"})
    void sourceTailClockFaultRollsBackEverything(String fault){
        var before=snapshot();long began=OpeningWriterW1aTest.NOW.get();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=q->{if(q.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true)){
            if(fault.equals("THROW"))OpeningWriterW1aTest.CLOCK_FAILURE=new IllegalStateException("CLOCK_FAILURE");
            else OpeningWriterW1aTest.NOW.set(fault.equals("BACKWARD")?began-1:fault.equals("NEGATIVE")?-1:253402271999999L+1);
        }};
        assertEquals(3013,assertThrows(BizException.class,()->dishes.changePrice(DISH,200L,null)).getCode());
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.CLOCK_FAILURE=null;OpeningWriterW1aTest.NOW.set(began);
        assertTrue(hit.get());assertEquals(before,snapshot());dishes.changePrice(DISH,200L,null);
    }
    @Test void caughtNestedWriterCannotCommitItsOuterMenuChange(){
        var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=q->{if(q.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true))assertThrows(IllegalStateException.class,()->dishes.setStatus(DISH,0));};
        assertThrows(IllegalStateException.class,()->dishes.changePrice(DISH,200L,null));
        OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());dishes.changePrice(DISH,200L,null);
    }
    @ParameterizedTest @ValueSource(longs={-1,0,Long.MAX_VALUE-1,Long.MAX_VALUE})
    void malformedOrExhaustedSourceRejectsTheWholeCommand(long revision){
        jdbc.update("INSERT INTO opening_source_revision VALUES(?,'SHOP',?,'MENU',?,NOW(3))",M,S,revision);var before=snapshot();
        assertEquals(revision==Long.MAX_VALUE-1?3014:3013,assertThrows(BizException.class,()->dishes.changePrice(DISH,200L,null)).getCode());assertEquals(before,snapshot());
    }
}
