package dev.florium.anticheat.checks.neural.aim;

import dev.florium.anticheat.api.neural.AimCapture;

import java.util.*;

/** Consecutive client ticks. Attacks read the history; they never shorten it. */
final class AimTickHistory<T> implements Iterable<T> {
    static final int WINDOW = AimCapture.WINDOW_TICKS;
    private final ArrayDeque<T> ticks=new ArrayDeque<>(WINDOW);
    void add(T tick) { ticks.addLast(Objects.requireNonNull(tick));if(ticks.size()>WINDOW)ticks.removeFirst(); }
    void clear(){ticks.clear();}
    int size(){return ticks.size();}
    boolean isEmpty(){return ticks.isEmpty();}
    T getLast(){return ticks.getLast();}
    List<T> snapshot(){return List.copyOf(ticks);}
    public Iterator<T> iterator(){return ticks.iterator();}
}
