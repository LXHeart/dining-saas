package com.dining.saas;

import com.dining.saas.module.merchant.service.OpeningRehearsalMachine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import java.util.List;
import java.util.Map;
import static com.dining.saas.module.merchant.service.OpeningRehearsalMachine.*;
import static org.junit.jupiter.api.Assertions.*;

class OpeningRehearsalMachineTest {
    // Expected paths come from F04 AC06's frozen candidate transition table, not the implementation.
    private static final Map<Scenario,List<Stage>> PATHS = Map.of(
        Scenario.HAPPY_PATH, List.of(Stage.AWAITING_SIM_PAYMENT,Stage.SIM_PAID,Stage.SIM_PREPARING,Stage.SIM_READY,Stage.COMPLETED),
        Scenario.PAYMENT_UNKNOWN_ONCE, List.of(Stage.AWAITING_SIM_PAYMENT,Stage.SIM_PAYMENT_UNKNOWN,Stage.SIM_PAID,Stage.SIM_PREPARING,Stage.SIM_READY,Stage.COMPLETED),
        Scenario.REFUND_UNKNOWN_ONCE, List.of(Stage.AWAITING_SIM_PAYMENT,Stage.SIM_PAID,Stage.SIM_PREPARING,Stage.SIM_READY,Stage.SIM_REFUND_UNKNOWN,Stage.COMPLETED),
        Scenario.BOTH_UNKNOWN_ONCE, List.of(Stage.AWAITING_SIM_PAYMENT,Stage.SIM_PAYMENT_UNKNOWN,Stage.SIM_PAID,Stage.SIM_PREPARING,Stage.SIM_READY,Stage.SIM_REFUND_UNKNOWN,Stage.COMPLETED));
    private static final Map<Stage,Action> NEXT = Map.of(
        Stage.AWAITING_SIM_PAYMENT,Action.SIMULATE_PAYMENT,Stage.SIM_PAYMENT_UNKNOWN,Action.RESOLVE_SIM_PAYMENT,
        Stage.SIM_PAID,Action.START_SIM_PREPARATION,Stage.SIM_PREPARING,Action.COMPLETE_SIM_PREPARATION,
        Stage.SIM_READY,Action.SIMULATE_REFUND,Stage.SIM_REFUND_UNKNOWN,Action.RESOLVE_SIM_REFUND);

    @ParameterizedTest @EnumSource(Scenario.class)
    void explicitPaymentPreparationRefundPath(Scenario scenario) {
        State current=start(scenario);List<Stage> expected=PATHS.get(scenario);
        assertEquals(new State(scenario,Stage.AWAITING_SIM_PAYMENT,1,false,false),current);
        for (int n=1;n<expected.size();n++) {
            State before=current;Action action=NEXT.get(expected.get(n-1));var result=apply(before,action);current=result.after();
            assertEquals(before,result.before());assertEquals(action,result.action());
            assertEquals(expected.get(n),current.stage());assertEquals(n+1,current.version());assertEquals(scenario,current.scenario());
            assertEquals(current.stage()!=Stage.SIM_PAYMENT_UNKNOWN,current.simulatedPaid());
            assertEquals(current.stage()==Stage.COMPLETED,current.simulatedRefunded());
            assertEquals(List.of(Stage.SIM_PAYMENT_UNKNOWN,Stage.SIM_REFUND_UNKNOWN).contains(expected.get(n))?Outcome.SIMULATED_UNKNOWN:Outcome.APPLIED,result.outcome());
            assertEquals(n,before.version(),"original immutable state must remain unchanged");
        }
        assertEquals(List.of(),allowedActions(current));assertTrue(current.simulatedPaid());assertTrue(current.simulatedRefunded());
    }

    @ParameterizedTest @EnumSource(Scenario.class)
    void readsNeverAdvanceAndOutOfOrderOrRepeatedActionsAreRejected(Scenario scenario) {
        List<Stage> path=PATHS.get(scenario);
        for (int n=0;n<path.size();n++) {
            Stage stage=path.get(n);State state=new State(scenario,stage,n+1,stage!=Stage.AWAITING_SIM_PAYMENT&&stage!=Stage.SIM_PAYMENT_UNKNOWN,stage==Stage.COMPLETED);
            Action expected=NEXT.get(stage);assertEquals(expected==null?List.of():List.of(expected),allowedActions(state));
            for(Action action:Action.values()) if(action!=expected) assertThrows(InvalidTransitionException.class,()->apply(state,action));
            for(int i=0;i<5;i++)allowedActions(state);
            assertEquals(n+1,state.version());assertEquals(stage,state.stage());
        }
    }

    @ParameterizedTest @EnumSource(Scenario.class)
    void corruptedSnapshotsCannotBecomeSuccessfulSimulation(Scenario scenario) {
        List<Stage> path=PATHS.get(scenario);
        for(int n=0;n<path.size();n++) {
            final int version=n+1;Stage stage=path.get(n);boolean paid=stage!=Stage.AWAITING_SIM_PAYMENT&&stage!=Stage.SIM_PAYMENT_UNKNOWN,refunded=stage==Stage.COMPLETED;
            assertThrows(IllegalArgumentException.class,()->new State(scenario,stage,version+1,paid,refunded));
            assertThrows(IllegalArgumentException.class,()->new State(scenario,stage,version,!paid,refunded));
            assertThrows(IllegalArgumentException.class,()->new State(scenario,stage,version,paid,!refunded));
            assertThrows(IllegalArgumentException.class,()->new State(scenario,stage,Long.MAX_VALUE,paid,refunded));
            assertThrows(IllegalArgumentException.class,()->new State(scenario,stage,-1,paid,refunded));
        }
        for(Stage stage:Stage.values()) if(!path.contains(stage)) assertThrows(IllegalArgumentException.class,()->new State(scenario,stage,2,false,false));
    }

    @Test void unknownOutcomeIsNotAnImplicitResolutionOrException() {
        State original=start(Scenario.BOTH_UNKNOWN_ONCE);var unknown=apply(original,Action.SIMULATE_PAYMENT);
        assertEquals(Outcome.SIMULATED_UNKNOWN,unknown.outcome());assertFalse(unknown.after().simulatedPaid());
        assertThrows(InvalidTransitionException.class,()->apply(unknown.after(),Action.START_SIM_PREPARATION));
        assertThrows(InvalidTransitionException.class,()->apply(unknown.after(),Action.SIMULATE_PAYMENT));
        assertEquals(Stage.SIM_PAID,apply(unknown.after(),Action.RESOLVE_SIM_PAYMENT).after().stage());
        assertEquals(Stage.AWAITING_SIM_PAYMENT,original.stage());
    }

    @Test void simulatorOwnsNoInfrastructureOrBusinessService() {
        assertEquals(0,OpeningRehearsalMachine.class.getDeclaredFields().length);
        assertEquals(0,OpeningRehearsalMachine.class.getDeclaredAnnotations().length);
        assertThrows(NullPointerException.class,()->start(null));
        assertThrows(NullPointerException.class,()->apply(start(Scenario.HAPPY_PATH),null));
    }
}
