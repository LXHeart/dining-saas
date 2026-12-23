package com.dining.saas.module.merchant.service;

import java.util.List;
import java.util.Objects;

/** Pure simulation transitions. Has no persistence, clock, gateway or formal-transaction dependency. */
public final class OpeningRehearsalMachine {
    private OpeningRehearsalMachine() {}

    public enum Scenario {
        HAPPY_PATH, PAYMENT_UNKNOWN_ONCE, REFUND_UNKNOWN_ONCE, BOTH_UNKNOWN_ONCE
    }

    public enum Stage {
        AWAITING_SIM_PAYMENT, SIM_PAYMENT_UNKNOWN, SIM_PAID, SIM_PREPARING,
        SIM_READY, SIM_REFUND_UNKNOWN, COMPLETED
    }

    public enum Action {
        SIMULATE_PAYMENT, RESOLVE_SIM_PAYMENT, START_SIM_PREPARATION,
        COMPLETE_SIM_PREPARATION, SIMULATE_REFUND, RESOLVE_SIM_REFUND
    }

    public enum Outcome { APPLIED, SIMULATED_UNKNOWN }

    public record State(Scenario scenario, Stage stage, long version,
                        boolean simulatedPaid, boolean simulatedRefunded) {
        public State {
            Objects.requireNonNull(scenario, "scenario");
            Objects.requireNonNull(stage, "stage");
            int paymentExtra = paymentUnknown(scenario) ? 1 : 0;
            int refundExtra = refundUnknown(scenario) ? 1 : 0;
            long expectedVersion = switch (stage) {
                case AWAITING_SIM_PAYMENT -> 1;
                case SIM_PAYMENT_UNKNOWN -> paymentExtra == 1 ? 2 : -1;
                case SIM_PAID -> 2 + paymentExtra;
                case SIM_PREPARING -> 3 + paymentExtra;
                case SIM_READY -> 4 + paymentExtra;
                case SIM_REFUND_UNKNOWN -> refundExtra == 1 ? 5 + paymentExtra : -1;
                case COMPLETED -> 5 + paymentExtra + refundExtra;
            };
            boolean expectedPaid = stage != Stage.AWAITING_SIM_PAYMENT && stage != Stage.SIM_PAYMENT_UNKNOWN;
            if (version < 1 || version != expectedVersion || simulatedPaid != expectedPaid
                    || simulatedRefunded != (stage == Stage.COMPLETED)) {
                throw new IllegalArgumentException("Inconsistent rehearsal state");
            }
        }
    }

    public record Transition(Action action, State before, State after, Outcome outcome) {}

    public static State start(Scenario scenario) {
        return new State(scenario, Stage.AWAITING_SIM_PAYMENT, 1, false, false);
    }

    public static List<Action> allowedActions(State state) {
        Objects.requireNonNull(state, "state");
        Action action = switch (state.stage()) {
            case AWAITING_SIM_PAYMENT -> Action.SIMULATE_PAYMENT;
            case SIM_PAYMENT_UNKNOWN -> Action.RESOLVE_SIM_PAYMENT;
            case SIM_PAID -> Action.START_SIM_PREPARATION;
            case SIM_PREPARING -> Action.COMPLETE_SIM_PREPARATION;
            case SIM_READY -> Action.SIMULATE_REFUND;
            case SIM_REFUND_UNKNOWN -> Action.RESOLVE_SIM_REFUND;
            case COMPLETED -> null;
        };
        return action == null ? List.of() : List.of(action);
    }

    /** Explicit user intent only; reading a state never advances it. */
    public static Transition apply(State state, Action action) {
        Objects.requireNonNull(action, "action");
        if (!allowedActions(state).contains(action)) {
            throw new InvalidTransitionException();
        }
        Stage next = switch (action) {
            case SIMULATE_PAYMENT -> paymentUnknown(state.scenario()) ? Stage.SIM_PAYMENT_UNKNOWN : Stage.SIM_PAID;
            case RESOLVE_SIM_PAYMENT -> Stage.SIM_PAID;
            case START_SIM_PREPARATION -> Stage.SIM_PREPARING;
            case COMPLETE_SIM_PREPARATION -> Stage.SIM_READY;
            case SIMULATE_REFUND -> refundUnknown(state.scenario()) ? Stage.SIM_REFUND_UNKNOWN : Stage.COMPLETED;
            case RESOLVE_SIM_REFUND -> Stage.COMPLETED;
        };
        boolean unknown = next == Stage.SIM_PAYMENT_UNKNOWN || next == Stage.SIM_REFUND_UNKNOWN;
        State after = new State(state.scenario(), next, state.version() + 1,
                next != Stage.SIM_PAYMENT_UNKNOWN, next == Stage.COMPLETED);
        return new Transition(action, state, after, unknown ? Outcome.SIMULATED_UNKNOWN : Outcome.APPLIED);
    }

    public static final class InvalidTransitionException extends IllegalStateException {
        private InvalidTransitionException() { super("Action is not allowed at this rehearsal stage"); }
    }

    private static boolean paymentUnknown(Scenario scenario) {
        return scenario == Scenario.PAYMENT_UNKNOWN_ONCE || scenario == Scenario.BOTH_UNKNOWN_ONCE;
    }

    private static boolean refundUnknown(Scenario scenario) {
        return scenario == Scenario.REFUND_UNKNOWN_ONCE || scenario == Scenario.BOTH_UNKNOWN_ONCE;
    }
}
