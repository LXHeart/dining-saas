package com.dining.saas;

import com.dining.saas.module.merchant.service.OpeningOnboardingTx;
import com.dining.saas.module.merchant.service.OpeningServiceParticipant;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

/** The real outer write must roll back even when the nested error is caught in a suspended transaction. */
final class W2OwnershipProbe {
    static void nested(PlatformTransactionManager manager, int propagation, Runnable action, AtomicReference<RuntimeException> rejection) {
        try {
            var tx = new TransactionTemplate(manager);
            tx.setPropagationBehavior(propagation);
            tx.executeWithoutResult(s -> action.run());
        } catch (RuntimeException ex) { rejection.set(ex); }
    }
    static void rejected(AtomicBoolean hit, AtomicReference<RuntimeException> error) {
        assertTrue(hit.get());
        assertInstanceOf(IllegalStateException.class, error.get());
        assertEquals("Opening writer owners cannot be nested", error.get().getMessage());
    }
}

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.profile-enabled=true","dining.opening.check-material-enabled=true","dining.opening.writer-w2-enabled=true","dining.opening.writer-w1a-enabled=true"})
class OpeningWriterW2OwnershipTest extends OpeningWriterW2ProtocolCases {
    @ParameterizedTest @ValueSource(ints={TransactionDefinition.PROPAGATION_REQUIRES_NEW,TransactionDefinition.PROPAGATION_NOT_SUPPORTED})
    void suspendedPlatformOwnerRemainsSticky(int propagation) {
        var before=snapshot();var hit=new AtomicBoolean();var error=new AtomicReference<RuntimeException>();
        OpeningWriterW1aTest.afterSql=q->{if(q.startsWith("UPDATE opening_source_revision")&&hit.compareAndSet(false,true))
            W2OwnershipProbe.nested(manager,propagation,()->com.dining.saas.module.merchant.service.OpeningCapturedTestBridge.resourceCommand(resources,()->null),error);};
        assertNotEquals(0,send("INIT").path("code").asInt());OpeningWriterW1aTest.afterSql=null;
        W2OwnershipProbe.rejected(hit,error);assertEquals(before,snapshot());ok(send("INIT"));
    }
}

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.profile-enabled=true","dining.opening.check-material-enabled=true","dining.opening.writer-w2-enabled=true","dining.opening.writer-w1a-enabled=true"})
class OpeningWriterW2ResourceOwnerTest extends OpeningWriterW1aCases {
    @Autowired OpeningOnboardingTx platform;
    @ParameterizedTest @ValueSource(ints={TransactionDefinition.PROPAGATION_REQUIRED,TransactionDefinition.PROPAGATION_REQUIRES_NEW,TransactionDefinition.PROPAGATION_NOT_SUPPORTED})
    void resourceCannotSwallowNestedPlatformOwner(int propagation) {
        var before=snapshot();var hit=new AtomicBoolean();var error=new AtomicReference<RuntimeException>();var request=body("UPDATE","w2-owner");
        afterSql=q->{if(q.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true))
            W2OwnershipProbe.nested(manager,propagation,()->platform.status(M,OpeningServiceParticipant.Command.DISABLE,"local","local",()->{}),error);};
        assertNotEquals(0,send("UPDATE",request).path("code").asInt());afterSql=null;
        W2OwnershipProbe.rejected(hit,error);assertEquals(before,snapshot());ok(send("UPDATE",request));
    }
}

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.profile-enabled=true","dining.opening.check-material-enabled=true","dining.opening.writer-w2-enabled=true","dining.opening.writer-w1a-enabled=true","dining.opening.writer-w1b-enabled=true"})
class OpeningWriterW2StaffOwnerTest extends OpeningWriterW1bCases {
    @Autowired OpeningOnboardingTx platform;
    @ParameterizedTest @ValueSource(ints={TransactionDefinition.PROPAGATION_REQUIRED,TransactionDefinition.PROPAGATION_REQUIRES_NEW,TransactionDefinition.PROPAGATION_NOT_SUPPORTED})
    void staffCannotSwallowNestedPlatformOwner(int propagation) {
        var before=snapshot();var hit=new AtomicBoolean();var error=new AtomicReference<RuntimeException>();
        OpeningWriterW1aTest.afterSql=q->{if(q.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true))
            W2OwnershipProbe.nested(manager,propagation,()->platform.status(M,OpeningServiceParticipant.Command.DISABLE,"local","local",()->{}),error);};
        assertNotEquals(0,send("UPDATE",A).path("code").asInt());OpeningWriterW1aTest.afterSql=null;
        W2OwnershipProbe.rejected(hit,error);assertEquals(before,snapshot());ok(send("UPDATE",A));
    }
}

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.profile-enabled=true","dining.opening.check-material-enabled=true","dining.opening.writer-w2-enabled=true","dining.opening.writer-w1a-enabled=true","dining.opening.writer-w1c-enabled=true"})
class OpeningWriterW2TableOwnerTest extends OpeningWriterW1cCases {
    @Autowired OpeningOnboardingTx platform;
    @Autowired PlatformTransactionManager ownerManager;
    @ParameterizedTest @ValueSource(ints={TransactionDefinition.PROPAGATION_REQUIRED,TransactionDefinition.PROPAGATION_REQUIRES_NEW,TransactionDefinition.PROPAGATION_NOT_SUPPORTED})
    void tableCannotSwallowNestedPlatformOwner(int propagation) {
        var before=snapshot();var hit=new AtomicBoolean();var error=new AtomicReference<RuntimeException>();
        OpeningWriterW1aTest.afterSql=q->{if(q.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true))
            W2OwnershipProbe.nested(ownerManager,propagation,()->platform.status(M,OpeningServiceParticipant.Command.DISABLE,"local","local",()->{}),error);};
        assertNotEquals(0,send("UPDATE").path("code").asInt());OpeningWriterW1aTest.afterSql=null;
        W2OwnershipProbe.rejected(hit,error);assertEquals(before,snapshot());ok(send("UPDATE"));
    }
}
