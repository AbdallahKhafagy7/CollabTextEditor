package crdt;

/** One Lamport counter per client. Clock strings are zero-padded so string order == numeric order. */
public class LocalClock {
    public static final String ZERO = "0000000000";

    private long counter;
    private final int userId;

    public LocalClock(int userId) {
        this.userId = userId;
        this.counter = 0;
    }

    public LocalClock(int userId, int startCounter) {
        this.userId = userId;
        this.counter = startCounter;
    }

    public static String pad(long c) {
        return String.format("%010d", c);
    }

    public synchronized CharacterId next() {
        counter++;
        return new CharacterId(userId, pad(counter));
    }

    /** counter = max(counter, c). Call for every remote op and after any load/snapshot. */
    public synchronized void observe(String clock) {
        if (clock == null || clock.length() != 10) return; // ignore legacy / foreign formats
        try {
            long c = Long.parseLong(clock);
            if (c > counter) counter = c;
        } catch (NumberFormatException ignored) {
            // old-format or malformed clock: ignore
        }
    }

    public void observe(CharacterId id) {
        if (id != null) observe(id.clock);
    }

    public synchronized long getCounter() {
        return counter;
    }

    public int getUserId() {
        return userId;
    }
}
