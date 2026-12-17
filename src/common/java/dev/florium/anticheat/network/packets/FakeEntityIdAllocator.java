package dev.florium.anticheat.network.packets;

import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ThreadLocalRandom;

public final class FakeEntityIdAllocator {

    private static final Queue<Integer> RETIRED = new ConcurrentLinkedQueue<>();
    private static final Set<Integer> ACTIVE_REAL = ConcurrentHashMap.newKeySet();
    private static final Set<Integer> ACTIVE_FAKE = ConcurrentHashMap.newKeySet();

    public static void add(int id) {
        ACTIVE_REAL.add(id);
    }

    public static int allocate() {
        Integer id;

        while ((id = RETIRED.poll()) != null) {
            if (!ACTIVE_REAL.contains(id) && ACTIVE_FAKE.add(id)) {
                return id;
            }
        }

        return ThreadLocalRandom.current().nextInt(1000, 7000);
    }

    public static void release(int id) {
        ACTIVE_FAKE.remove(id);
        RETIRED.offer(id);
    }

    private FakeEntityIdAllocator() {
    }
}
