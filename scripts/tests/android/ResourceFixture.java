import com.reandroid.arsc.chunk.PackageBlock;
import com.reandroid.arsc.chunk.TableBlock;
import com.reandroid.arsc.chunk.TypeBlock;
import com.reandroid.arsc.value.Entry;
import java.io.File;

/** Generates matching resource IDs for the local merge integration fixtures. */
public final class ResourceFixture {
    public static void main(String[] args) throws Exception {
        TableBlock table = new TableBlock();
        PackageBlock pkg = table.newPackage(127, "dev.antisplit.regression.sample");
        pkg.getOrCreateSpecTypePair(1, "string");
        String[] configurations = args[1].equals("base") ? new String[]{"", "en"} : new String[]{"fr"};
        for (String config : configurations) {
            TypeBlock type = pkg.getOrCreateTypeBlock((byte) 1, config);
            for (int i = 0; i < 8; i++) {
                Entry entry = type.getOrCreateEntry(i);
                entry.setValueAsString("shared-value-" + i % 2);
                entry.setName("shared_" + i);
            }
            Entry marker = type.getOrCreateEntry(8);
            marker.setValueAsString(config.isEmpty() ? "default-marker" : config + "-marker");
            marker.setName("locale_marker");
        }
        table.refresh();
        table.writeBytes(new File(args[0]));
    }
}
