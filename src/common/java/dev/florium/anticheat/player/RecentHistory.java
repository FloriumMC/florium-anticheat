package dev.florium.anticheat.player;

import java.util.AbstractList;
import java.util.Objects;
import java.util.RandomAccess;

/** Fixed-size history, indexed from the oldest sample. */
public final class RecentHistory<T> extends AbstractList<T> implements RandomAccess {
    private final Object[] samples;
    private int first;
    private int size;

    public RecentHistory(int capacity) {
        if (capacity < 1) throw new IllegalArgumentException("Expected a positive capacity");
        samples = new Object[capacity];
    }

    @Override
    public int size() {
        return size;
    }

    @Override
    @SuppressWarnings("unchecked")
    public T get(int index) {
        Objects.checkIndex(index, size);
        return (T) samples[(first + index) % samples.length];
    }

    @Override
    public boolean add(T sample) {
        samples[(first + size) % samples.length] = sample;
        if (size == samples.length) first = (first + 1) % samples.length;
        else size++;
        modCount++;
        return true;
    }

    @Override
    public void clear() {
        java.util.Arrays.fill(samples, null);
        first = size = 0;
        modCount++;
    }
}
