import com.reandroid.arsc.item.StringItem;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.ArrayList;
import java.util.List;

/** Standalone regression for independent resource strings decoded in parallel. */
public class ResourceStringsTest {
    private static class Item extends StringItem {
        Item(boolean utf8) { super(utf8); }
        byte[] encode(String value) { return encodeString(value); }
        String decode(byte[] bytes) { return decodeString(bytes); }
    }

    private static void equal(String expected, String actual) {
        if (!expected.equals(actual)) throw new AssertionError("String content changed");
    }

    private static void roundTrip() {
        String[] values = {"", "ASCII", "\u0000", "caf\u00e9 \u4e2d\u6587", "a\ud83d\ude03z"};
        for (boolean utf8 : new boolean[]{true, false}) {
            for (String value : values) {
                Item item = new Item(utf8);
                equal(value, item.decode(item.encode(value)));
            }
        }
        // Android resources can encode a surrogate pair as two three-byte sequences.
        byte[] surrogate = {2, 6, (byte) 0xed, (byte) 0xa0, (byte) 0xbd,
                (byte) 0xed, (byte) 0xb8, (byte) 0x83, 0};
        Item item = new Item(true);
        String value = item.decode(surrogate);
        equal("\ud83d\ude03", value);
        equal(value, item.decode(item.encode(value)));
    }

    private static void longUtf16() {
        for (int length : new int[]{32767, 32768, 65535, 65536, 65537, 131073}) {
            char[] chars = new char[length];
            Arrays.fill(chars, 'x');
            String value = new String(chars);
            Item item = new Item(false);
            byte[] bytes = item.encode(value);
            if (length >= 32768) {
                int high = (bytes[0] & 255) | ((bytes[1] & 255) << 8);
                int low = (bytes[2] & 255) | ((bytes[3] & 255) << 8);
                if (high != (0x8000 | (length >>> 16)) || low != (length & 65535)) {
                    throw new AssertionError("Wrong long UTF16 prefix for " + length);
                }
            }
            equal(value, item.decode(bytes));
        }
    }

    private static void concurrent() throws Exception {
        int workers = 12;
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> results = new ArrayList<>();
        try {
            for (int thread = 0; thread < workers; thread++) {
                final int id = thread;
                results.add(pool.submit(() -> {
                    Item utf8 = new Item(true);
                    Item utf16 = new Item(false);
                    String value = "worker-" + id + " caf\u00e9 \u4e2d\u6587 \ud83d\ude03";
                    byte[] bytes8 = utf8.encode(value);
                    byte[] bytes16 = utf16.encode(value);
                    byte[] surrogate = {2, 6, (byte) 0xed, (byte) 0xa0, (byte) 0xbd,
                            (byte) 0xed, (byte) 0xb8, (byte) 0x83, 0};
                    try {
                        start.await();
                        for (int i = 0; i < 10000; i++) {
                            equal(value, utf8.decode(bytes8));
                            equal(value, utf16.decode(bytes16));
                            equal("\ud83d\ude03", utf8.decode(surrogate));
                        }
                    } catch (Exception ex) { throw new RuntimeException(ex); }
                }));
            }
            start.countDown();
            for (Future<?> result : results) result.get();
        } finally { pool.shutdownNow(); }
    }

    public static void main(String[] args) throws Exception {
        int failures = 0;
        for (String name : new String[]{"roundTrip", "longUtf16", "concurrent"}) {
            try {
                if (name.equals("roundTrip")) roundTrip();
                else if (name.equals("longUtf16")) longUtf16();
                else concurrent();
                System.out.println("PASS " + name);
            } catch (Throwable ex) {
                failures++;
                System.out.println("FAIL " + name + ": " + ex);
                ex.printStackTrace(System.out);
            }
        }
        if (failures != 0) throw new AssertionError(failures + " failed checks");
    }
}
