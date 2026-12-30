import com.reandroid.arsc.io.BlockReader;
import com.reandroid.arsc.item.FixedLengthString;
import com.reandroid.arsc.item.StringItem;
import java.io.EOFException;
import java.nio.charset.StandardCharsets;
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

    private static String repeat(char c, int length) {
        char[] chars = new char[length];
        Arrays.fill(chars, c);
        return new String(chars);
    }

    private static byte[] serialized(String value, boolean utf8, int... prefix) {
        byte[] payload = value.getBytes(utf8 ? StandardCharsets.UTF_8 : StandardCharsets.UTF_16LE);
        byte[] bytes = new byte[prefix.length + payload.length + (utf8 ? 1 : 2)];
        for (int i = 0; i < prefix.length; i++) bytes[i] = (byte) prefix[i];
        System.arraycopy(payload, 0, bytes, prefix.length, payload.length);
        return bytes;
    }

    private static void checkBytes(String value, boolean utf8, int... prefix) {
        Item item = new Item(utf8);
        byte[] expected = serialized(value, utf8, prefix);
        if (!Arrays.equals(expected, item.encode(value))) {
            throw new AssertionError("Wrong bytes for length " + value.length() + ", utf8=" + utf8);
        }
        // Legacy prefixes wrap above the representable UTF-8 length.
        if (!utf8 || value.length() <= 32767) equal(value, item.decode(expected));
    }

    private static void boundaries() {
        checkBytes("", true, 0, 0);
        checkBytes("\ud83d\ude03", true, 2, 4);
        checkBytes("\ud83d\ude03", false, 2, 0);
        checkBytes(repeat('x', 127), true, 127, 127);
        checkBytes(repeat('x', 128), true, 128, 128, 128, 128);
        checkBytes(repeat('é', 64), true, 128, 64, 128, 128);
        checkBytes(repeat('x', 32767), true, 255, 255, 255, 255);
        checkBytes(repeat('x', 32768), true, 128, 0, 128, 0);
        checkBytes(repeat('x', 65536), true, 0, 0);
    }

    private static void malformed() {
        equal("a\ufffdb", new Item(true).decode(new byte[]{3, 3, 'a', (byte) 0xff, 'b', 0}));
        equal("\ufffd", new Item(false).decode(new byte[]{1, 0, 0, (byte) 0xd8, 0, 0}));
    }

    private static void sliced(StringItem item, String value, byte[] bytes) throws Exception {
        byte[] backing = new byte[bytes.length + 9];
        System.arraycopy(bytes, 0, backing, 5, bytes.length);
        BlockReader reader = new BlockReader(backing, 3, bytes.length + 3);
        reader.seek(2);
        item.onReadBytes(reader);
        equal(value, item.get());
        if (reader.available() != 1) throw new AssertionError("Wrong slice position");
        BlockReader shortSlice = new BlockReader(backing, 5, bytes.length - 1);
        try {
            item.onReadBytes(shortSlice);
            throw new AssertionError("Read past slice");
        } catch (EOFException expected) {
            if (shortSlice.getPosition() != 0) throw new AssertionError("Consumed partial string");
        }
    }

    private static void slices() throws Exception {
        sliced(new Item(true), "abc", serialized("abc", true, 3, 3));
        String value = repeat('é', 64);
        sliced(new Item(true), value, serialized(value, true, 64, 128, 128));
        sliced(new Item(true), "abc", serialized("abc", true, 128, 3, 3));
        sliced(new Item(false), "abc", serialized("abc", false, 3, 0));
        value = repeat('x', 65537);
        sliced(new Item(false), value, serialized(value, false, 1, 128, 1, 0));
        sliced(new FixedLengthString(6), "abc", new byte[]{'a', 0, 'b', 0, 'c', 0});
    }

    private static void longUtf16() {
        for (int length : new int[]{32767, 32768, 65535, 65536, 65537, 131073}) {
            String value = repeat('x', length);
            if (length >= 32768) {
                checkBytes(value, false, length >>> 16, 128, length, length >>> 8);
            } else {
                checkBytes(value, false, length, length >>> 8);
            }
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
        for (String name : new String[]{"roundTrip", "boundaries", "malformed", "slices", "longUtf16", "concurrent"}) {
            try {
                if (name.equals("roundTrip")) roundTrip();
                else if (name.equals("boundaries")) boundaries();
                else if (name.equals("malformed")) malformed();
                else if (name.equals("slices")) slices();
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
