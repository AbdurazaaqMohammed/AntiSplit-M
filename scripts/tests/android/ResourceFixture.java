import com.reandroid.arsc.chunk.PackageBlock;
import com.reandroid.arsc.chunk.TableBlock;
import com.reandroid.arsc.chunk.TypeBlock;
import com.reandroid.arsc.header.TypeHeader;
import com.reandroid.arsc.value.Entry;
import java.io.File;

/** Generates matching resource IDs for the local merge integration fixtures. */
public final class ResourceFixture {
    public static void main(String[] args) throws Exception {
        TableBlock table = new TableBlock();
        PackageBlock pkg = table.newPackage(127, "dev.antisplit.regression.sample");
        if (args[1].startsWith("density-")) {
            String qualifier = args[1].substring("density-".length());
            int index = qualifier.equals("hdpi") ? 10 : qualifier.equals("nodpi") ? 11
                    : qualifier.equals("anydpi") ? 12 : qualifier.equals("xxhdpi") ? 13 : -1;
            if (index < 0) throw new IllegalArgumentException("Unknown density fixture");
            pkg.getOrCreateSpecTypePair(1, "string");
            Entry marker = pkg.getOrCreateTypeBlock((byte) 1, "").getOrCreateEntry(index);
            marker.setValueAsString(qualifier + "-retained");
            marker.setName("density_" + qualifier + "_marker");
            table.refresh();
            table.writeBytes(new File(args[0]));
            return;
        }
        if (args[1].equals("feature")) {
            // Use the shared string type and an unused entry. Set the value before
            // its name: creating the value initializes the entry's name reference.
            pkg.getOrCreateSpecTypePair(1, "string");
            Entry marker = pkg.getOrCreateTypeBlock((byte) 1, "").getOrCreateEntry(9);
            marker.setValueAsString("camera-feature-retained");
            marker.setName("feature_camera_marker");
            table.refresh();
            table.writeBytes(new File(args[0]));
            return;
        }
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
        // Merge interleaved IDs into one sparse configuration, then let Android
        // resolve them in the signed output.
        pkg.getOrCreateSpecTypePair(2, "string_sparse");
        TypeBlock sparse = pkg.getOrCreateTypeBlock((byte) 2, "");
        sparse.getEntryArray().setOffsetType(TypeHeader.OFFSET_SPARSE);
        int first = args[1].equals("base") ? 0 : 1;
        for (int i = first; i < 8; i += 2) {
            Entry entry = sparse.getOrCreateEntry(i);
            entry.setValueAsString("sparse-value-" + i);
            entry.setName("sparse_" + i);
        }
        table.refresh();
        table.writeBytes(new File(args[0]));
    }
}
