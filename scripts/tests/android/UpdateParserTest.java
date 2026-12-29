package com.abdurazaaqmohammed.utils;

import android.text.Html;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Offline fixtures. Run with app_process and the debug APK on CLASSPATH. */
public final class UpdateParserTest {
    private static final String URL = "https://github.com/owner/repo/releases/download/2.9/app.apk";
    private static int checks;

    private static void equal(Object expected, Object actual) {
        checks++;
        if (!expected.equals(actual))
            throw new AssertionError("Expected [" + expected + "] but got [" + actual + "]");
    }

    private static UpdateUtil.ReleaseInfo parse(String json) throws IOException {
        return UpdateUtil.parseReleaseResponse(new ByteArrayInputStream(
                json.getBytes(StandardCharsets.UTF_8)));
    }

    private static String asset(String url) {
        return "{\"browser_download_url\":\"" + url + "\"}";
    }

    private static String release(String url, String body) {
        return "{\"assets\":[" + asset(url) + "],\"body\":" + body + "}";
    }

    private static void invalid(String json) throws Exception {
        try {
            parse(json);
            throw new AssertionError("Accepted invalid or absent update: " + json);
        } catch (IOException expected) {
            checks++;
        }
    }

    private static void newer(String current, String latest, boolean expected) {
        equal(expected, UpdateUtil.isNewerVersion(current, latest));
    }

    public static void main(String[] args) throws Exception {
        UpdateUtil.ReleaseInfo compact = parse("[" + release(URL, "\"compact\"") + "]");
        equal("2.9", compact.version);
        equal(URL, compact.downloadUrl);
        equal("compact", compact.changelog);
        String escaped = "\"caf\\u00e9 \\\"quote\\\" \\\\path\\r\\n<text> & end\\nnext\"";
        String decoded = "café \"quote\" \\path\r\n<text> & end\nnext";
        UpdateUtil.ReleaseInfo reordered = parse("[\n {\n \"body\": " + escaped
                + ",\n \"assets\": [\n " + asset(URL) + "\n ]\n }\n]");
        equal(decoded, reordered.changelog);
        String html = UpdateUtil.changelogHtml(decoded);
        equal(false, html.contains("<text>"));
        equal(true, html.contains("&lt;text&gt;"));
        equal(true, html.contains("<br />"));
        equal(decoded.replace("\r\n", "\n"), Html.fromHtml(html).toString());
        equal("literal \\n", Html.fromHtml(UpdateUtil.changelogHtml("literal \\n")).toString());
        equal("<br />a<br /><br />b<br />", UpdateUtil.changelogHtml("\r\na\r\rb\n"));
        equal("", UpdateUtil.changelogHtml(""));
        equal("雪", parse("[" + release(URL, "\"雪\"") + "]").changelog);

        String lastUrl = URL.replace("app.apk", "last.apk");
        UpdateUtil.ReleaseInfo selected = parse("["
                + release(URL.replace("2.9", "3.0"), "\"unrelated first\"") + ","
                + "{\"body\":\"own body\",\"assets\":[" + asset(URL) + ","
                + asset(URL.replace(".apk", ".zip")) + "," + asset(lastUrl) + "]},"
                + release(URL.replace("2.9", "2.8"), "\"unrelated later\"") + "]");
        equal(lastUrl, selected.downloadUrl);
        equal("own body", selected.changelog);
        // Missing/null body stays with this release; never borrow another release's body.
        equal("", parse("[{\"assets\":[" + asset(URL) + "]},"
                + release(URL, "\"do not borrow\"") + "]").changelog);
        equal("", parse("[" + release(URL, "null") + "]").changelog);
        invalid("[" + release(URL.replace("2.9", "v2.9"), "\"unsupported\"") + "]");
        invalid("[" + release("https://example.com/2.9/app.apk", "\"short\"") + "]");
        invalid("[" + release(URL + "?download=1", "\"suffix\"") + "]");
        // Do not add a prerelease exclusion or sort the API response.
        equal("2.9-beta", parse("[" + release(URL.replace("2.9", "2.9-beta"), "null")
                + "," + release(URL.replace("2.9", "2.99"), "null") + "]").version);
        for (String json : new String[]{"", "[", "{}", "null", "[]", "[{}]",
                "[{\"assets\":null}]", "[{\"assets\":[null,{},"
                + "{\"browser_download_url\":42}]}]", "[] trailing",
                "[" + release(URL, "42") + "]"}) invalid(json);
        byte[] bounded = new byte[UpdateUtil.MAX_RELEASE_RESPONSE_BYTES];
        Arrays.fill(bounded, (byte) ' ');
        byte[] prefix = ("[" + release(URL, "null") + "]").getBytes(StandardCharsets.UTF_8);
        System.arraycopy(prefix, 0, bounded, 0, prefix.length);
        equal(URL, UpdateUtil.parseReleaseResponse(new ByteArrayInputStream(bounded)).downloadUrl);
        try {
            UpdateUtil.parseReleaseResponse(new ByteArrayInputStream(
                    Arrays.copyOf(bounded, bounded.length + 1)));
            throw new AssertionError("Accepted response above byte limit");
        } catch (IOException expected) { checks++; }

        final int[] zeroReads = {0};
        try {
            UpdateUtil.parseReleaseResponse(new InputStream() {
                @Override public int read() { throw new AssertionError("Unexpected single-byte read"); }
                @Override public int read(byte[] buffer, int offset, int length) {
                    if (++zeroReads[0] > 8)
                        throw new AssertionError("Unbounded zero-progress reads");
                    return 0;
                }
            });
            throw new AssertionError("Accepted stream without progress");
        } catch (IOException expected) {
            equal("Update response made no progress after 8 reads", expected.getMessage());
            equal(8, zeroReads[0]);
        }

        newer("v2.9", "2.10", true);
        newer("2.9", "v2.10", true);
        newer("v2.9", "2.9", false);
        newer("2.9", "2.9.0.000", false);
        newer("2.09.000", "2.9", false);
        newer("2.9.1", "2.9.0", false);
        newer("prefix---2_9", "release2-10", true);
        newer("2.2147483647", "2.2147483648", true);
        newer("2.999999999999999999999999999999", "2.1000000000000000000000000000000", true);
        newer("2.000999999999999999999999999999999", "2.999999999999999999999999999999", false);
        newer("2.999999999999999999999999999999", "2.999999999999999999999999999998", false);
        newer(null, "2.0", true);
        newer("2.0", null, false);
        newer("", "", false);
        newer("prefix", "0.0", false);
        System.out.println("PASS UpdateParserTest " + checks + " checks");
    }
}
