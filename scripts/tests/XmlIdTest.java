import com.reandroid.arsc.chunk.xml.ResXmlDocument;
import com.reandroid.arsc.item.ResXmlString;
import com.reandroid.arsc.pool.ResXmlStringPool;
import java.io.ByteArrayInputStream;

/** Sparse resource map regression for #850. */
public final class XmlIdTest {
    public static void main(String[] args) throws Exception {
        ResXmlDocument document = new ResXmlDocument();
        ResXmlStringPool pool = document.getStringPool();
        pool.getOrCreate("b").getOrCreateResXmlID();
        pool.getOrCreate("c").getOrCreateResXmlID();
        pool.getOrCreate("a");
        pool.sort();
        document.getDocumentElement().setName("manifest");
        ResXmlString name = pool.getOrCreate(0x01010003, "name");
        document.refresh();
        document.refresh();
        if (name.getResourceId() != 0x01010003 || name.getIndex() != 0)
            throw new AssertionError("Lost name ID");
        ResXmlDocument copy = new ResXmlDocument();
        copy.readBytes(new ByteArrayInputStream(document.getBytes()));
        if (!"name".equals(copy.getResXmlIDMap().get(0).getName()) ||
                copy.getResXmlIDMap().get(0).get() != 0x01010003)
            throw new AssertionError("Incorrect ID after reload");
        System.out.println("PASS sparse XML ID map, repeated refresh and binary round trip");
    }
}
