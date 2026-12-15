package com.botts.impl.system.lane.helpers.occupancy.state;

import net.opengis.swe.v20.DataComponent;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;

public abstract class StateManager {

    private static final Logger logger = LoggerFactory.getLogger(StateManager.class);

    private record PendingTransition(State fromState, State toState) {}

    public enum State {
        NON_OCCUPANCY,
        OCCUPANCY,
        ALARMING_OCCUPANCY
    }

    protected static class Transition {
        public final BooleanSupplier condition;
        public final State newState;
        Transition(BooleanSupplier condition, State to) {
            this.condition = Objects.requireNonNull(condition);
            this.newState = Objects.requireNonNull(to);
        }
    }

    public static final int TO_STATE = 0;
    public static final int DURING_STATE = 1;
    public static final int FROM_STATE = 2;

    final ReentrantLock lock = new ReentrantLock(true);
    DataComponent dailyFile;
    volatile State currentState;
    List<IStateListener> listeners = new CopyOnWriteArrayList<>();
    Map<State, Runnable> stateActionMap = new HashMap<>();
    private Instant sampleTime;
    private volatile Instant occupancyStartTimeHint;
    private List<PendingTransition> pendingTransitions;
    //Map<State, Transition[]> transitionMap = new HashMap<State, Transition[]>();

    public StateManager() {
        currentState = State.NON_OCCUPANCY;
        initStates();
    }

    protected abstract boolean isAlarming();

    protected abstract boolean isOccupied();

    protected abstract boolean isNonOccupied();


    /**
     * Create states and their actions. Each "during" action should contain the state's transitions to other states using
     * {@link #transitionToState(State)} to invoke the transition. In this method, each state must be registered by
     * invoking {@link #registerState(State, Runnable[])}.
     */
    private void initStates() {
        Runnable nonOccupancyTransition;
        Runnable occupancyTransition;
        Runnable alarmTransition;

        // The "to" and "from" transitional runnables may be unneeded. Keeping them only for the time being.
        // --------------------------- Non-occupancy actions ---------------------------
        nonOccupancyTransition = () -> {
            if (isOccupied())
                transitionToState(State.OCCUPANCY);
            else if (isAlarming()) {
                // Might be possible to receive alarm characters when previously not occupied? Including transition in case
                transitionToState(State.ALARMING_OCCUPANCY);
            }
        };

        // --------------------------- Non-alarming occupancy actions ---------------------------
        occupancyTransition = () -> {
            if (isAlarming())
                transitionToState(State.ALARMING_OCCUPANCY);
            else if (isNonOccupied())
                transitionToState(State.NON_OCCUPANCY);
        };

        // --------------------------- Alarming occupancy actions ---------------------------
        alarmTransition = () -> {
            if (isNonOccupied())
                transitionToState(State.NON_OCCUPANCY);
        };

        registerState(State.NON_OCCUPANCY,  nonOccupancyTransition);
        registerState(State.OCCUPANCY,  occupancyTransition);
        registerState(State.ALARMING_OCCUPANCY,  alarmTransition);
    }

    protected void registerState(State state, Runnable transitionFunction) {
        Objects.requireNonNull(state);
        Objects.requireNonNull(transitionFunction);
        /*
        if (transitions == null || transitions.length == 0) {
            throw new IllegalArgumentException("Transition count must be greater than 0.");
        }
         */
        stateActionMap.put(state, transitionFunction);
        //transitionMap.put(state, transitions);
    }

    /**
     * Applies one RPM daily-file sample.
     *
     * @return {@code true} when the sample contained a recognized occupancy
     * state, or {@code false} when it was empty, malformed, or unrelated to an
     * occupancy transition
     */
    public boolean updateDailyFile(DataComponent dailyFile) {
        return updateDailyFile(dailyFile, Instant.now());
    }

    /**
     * Applies a daily-file sample using the observation's phenomenon time as the correlation key.
     * The same instant is retained for the complete occupancy so the eventual occupancy record can
     * be matched exactly even when camera close callbacks arrive out of order.
     */
    public boolean updateDailyFile(DataComponent dailyFile, Instant observationTime) {
        List<PendingTransition> transitionsToDispatch = null;
        boolean parsed;
        lock.lock();
        try {
            this.dailyFile = dailyFile;
            this.sampleTime = Objects.requireNonNull(observationTime, "observationTime");
            if (!parseDailyFile())
                return false;
            this.pendingTransitions = new ArrayList<>(2);
            try {
                stateActionMap.get(currentState).run();
                transitionsToDispatch = this.pendingTransitions;
                parsed = true;
            } finally {
                this.pendingTransitions = null;
            }
        } finally {
            lock.unlock();
        }

        if (transitionsToDispatch != null && !transitionsToDispatch.isEmpty()) {
            for (PendingTransition transition : transitionsToDispatch) {
                notifyStateTransition(transition.fromState(), transition.toState());
            }
        }
        return parsed;
    }

    protected abstract boolean parseDailyFile();

    protected void transitionToState(State newState) {
        Objects.requireNonNull(newState, "newState");
        State fromState = currentState;
        if (fromState == State.NON_OCCUPANCY && newState != State.NON_OCCUPANCY)
            occupancyStartTimeHint = sampleTime;
        currentState = newState;
        if (newState == State.NON_OCCUPANCY)
            occupancyStartTimeHint = null;
        if (lock.isHeldByCurrentThread() && pendingTransitions != null) {
            pendingTransitions.add(new PendingTransition(fromState, newState));
        } else {
            notifyStateTransition(fromState, newState);
        }
    }

    public void notifyStateTransition(State fromState, State toState) {
        for (IStateListener listener : listeners) {
            try {
                listener.onTransition(fromState, toState);
            } catch (Throwable t) {
                logger.error("State transition listener failed for {} -> {}", fromState, toState, t);
            }
        }
    }

    public State getCurrentState() { return currentState; }
    public boolean hasActiveOccupancy() { return currentState != State.NON_OCCUPANCY; }
    public Instant getOccupancyStartTimeHint() { return occupancyStartTimeHint; }
    public void addListener(IStateListener listener) { listeners.add(listener); }
    public void removeListener(IStateListener listener) { listeners.remove(listener); }
    public void clearListeners() { listeners.clear(); }
}
