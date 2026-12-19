package webisourceinventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs the pair and inspect commands end to end against a small in-process stub of the Raylight API, so the
 * HTTP layer (logon token, Accept headers, 404 handling, unload, logoff) is exercised. The stub only knows the
 * shapes from the REST guide's examples; it is not a real BI server.
 */
class StubServerTest {
    private HttpServer server;
    private String baseUrl;
    private final List<String> calls = Collections.synchronizedList(new ArrayList<>());
    private InputStream stdin;

    /** Documents 11 (Oracle) and 12 (its _SF version); 12's provider is on another universe and its SQL uses ROWNUM. */
    private final Map<String, String> routes = Map.ofEntries(
            Map.entry("GET /documents?offset=0&limit=50",
                    "<documents><document><id>11</id><name>report1</name><folderId>5</folderId></document>"
                            + "<document><id>12</id><name>report1_SF</name><folderId>5</folderId></document>"
                            + "<document><id>13</id><name>lonely</name><folderId>5</folderId></document></documents>"),
            Map.entry("GET /documents/11/dataproviders", "<dataproviders><dataprovider><id>DP0</id><name>Query 1</name><dataSourceId>100</dataSourceId><dataSourceType>unx</dataSourceType></dataprovider></dataproviders>"),
            Map.entry("GET /documents/12/dataproviders", "<dataproviders><dataprovider><id>DP0</id><name>Query 1</name><dataSourceId>200</dataSourceId><dataSourceType>unx</dataSourceType></dataprovider></dataproviders>"),
            Map.entry("GET /documents/11/dataproviders/DP0", dictionary("String")),
            Map.entry("GET /documents/12/dataproviders/DP0", dictionary("Numeric")),
            Map.entry("GET /documents/11/dataproviders/DP0/queryplan", "<queryplan custom=\"false\"><statement index=\"1\">SELECT CITY FROM T</statement></queryplan>"),
            Map.entry("GET /documents/12/dataproviders/DP0/queryplan", "<queryplan custom=\"false\"><statement index=\"1\">SELECT CITY FROM T WHERE ROWNUM &lt; 5</statement></queryplan>"),
            Map.entry("GET /documents/11/dataproviders/DP0/specification", "<QuerySpec><bOQuery name=\"Query\"><resultObjects name=\"City\"/></bOQuery></QuerySpec>"),
            Map.entry("GET /documents/12/dataproviders/DP0/specification", "<QuerySpec><bOQuery name=\"Query\"><resultObjects name=\"City\"/></bOQuery></QuerySpec>"),
            Map.entry("GET /documents/11/variables", "<variables/>"),
            Map.entry("GET /documents/12/variables", "<variables/>"),
            Map.entry("GET /documents/11/reports", "<reports><report><id>1</id><name>Tab A</name></report></reports>"),
            Map.entry("GET /documents/12/reports", "<reports><report><id>1</id><name>Tab A</name></report></reports>"),
            Map.entry("GET /documents/11/reports/1/elements", "<elements><element type=\"VTable\"><id>7</id><name>Block 1</name></element></elements>"),
            Map.entry("GET /documents/12/reports/1/elements", "<elements><element type=\"VTable\"><id>7</id><name>Block 1</name></element></elements>"),
            Map.entry("GET /documents/11/reports/1/specification", "<REPORT rId=\"1\"><VTABLE bId=\"7\"><CONTENT>=[City]</CONTENT></VTABLE></REPORT>"),
            Map.entry("GET /documents/12/reports/1/specification", "<REPORT rId=\"1\"><VTABLE bId=\"7\"><CONTENT>=[City]</CONTENT></VTABLE></REPORT>"));

    private static String dictionary(String cityType) {
        return "<dataprovider><id>DP0</id><dictionary><expression dataType=\"" + cityType + "\" qualification=\"Dimension\"><id>DP0.DO1</id><name>City</name>"
                + "<dataSourceObjectId>C</dataSourceObjectId></expression></dictionary></dataprovider>";
    }

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/biprws";
        stdin = System.in;
        System.setIn(new ByteArrayInputStream("secret\n".getBytes(StandardCharsets.UTF_8))); // The password prompt reads it when there is no console.
    }

    @AfterEach
    void stop() {
        server.stop(0);
        System.setIn(stdin);
    }

    private void handle(HttpExchange exchange) throws IOException {
        var method = exchange.getRequestMethod();
        var path = exchange.getRequestURI().getRawPath();
        var query = exchange.getRequestURI().getRawQuery();
        var body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        calls.add(method + " " + path + (query == null ? "" : "?" + query) + " token=" + exchange.getRequestHeaders().getFirst("X-SAP-LogonToken"));

        if (path.equals("/biprws/logon/long")) {
            if (!body.contains(">secret</attr>")) {
                send(exchange, 401, "<error/>");
                return;
            }

            exchange.getResponseHeaders().add("X-SAP-LogonToken", "\"TOKEN-1\"");
            send(exchange, 200, "<attrs/>");
            return;
        }

        if (path.equals("/biprws/logoff")) {
            send(exchange, 200, "");
            return;
        }

        if (!"\"TOKEN-1\"".equals(exchange.getRequestHeaders().getFirst("X-SAP-LogonToken"))) {
            send(exchange, 401, "<error>no token</error>");
            return;
        }

        var relative = path.substring("/biprws/raylight/v1".length()) + (query == null ? "" : "?" + query);
        if (method.equals("PUT") && body.contains("<state>Unused</state>")) {
            send(exchange, 200, "<success/>");
            return;
        }

        var answer = routes.get(method + " " + relative);
        if (answer == null) {
            send(exchange, 404, "<error><message>not here</message></error>");
            return;
        }

        send(exchange, 200, answer);
    }

    private static void send(HttpExchange exchange, int status, String body) throws IOException {
        var bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/xml; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            exchange.getResponseBody().write(bytes);
        }

        exchange.close();
    }

    @Test
    void pair_then_inspect_against_a_stub_server(@TempDir Path out) throws Exception {
        assertEquals(0, PairCommand.run(new String[] {"--base-url", baseUrl, "--user", "u", "--out", out.toString()}));

        var pairs = PairsFile.read(out.resolve(PairsFile.FILE_NAME));
        assertEquals(List.of(new PairsFile.Pair(11, 12, "report1", "report1_SF")), pairs);
        var unpaired = Cli.readCsv(out.resolve("unpaired.csv"));
        assertEquals("NoSnowflakeVersion", unpaired.get(0).get("Reason"));

        System.setIn(new ByteArrayInputStream("secret\n".getBytes(StandardCharsets.UTF_8)));
        assertEquals(1, InspectCommand.run(new String[] {"--base-url", baseUrl, "--user", "u", "--out", out.toString()}));

        var summary = Cli.readCsv(out.resolve("inspect_summary.csv"));
        assertEquals("Problems", summary.get(0).get("Verdict"), summary.toString());
        var findings = Cli.readCsv(out.resolve("inspect_findings.csv"));
        assertTrue(findings.stream().anyMatch(f -> f.get("Area").equals("Object") && f.get("Detail").contains("now Numeric")), findings.toString());
        assertTrue(findings.stream().anyMatch(f -> f.get("Area").equals("Sql") && f.get("Detail").contains("ROWNUM") && f.get("Suggestion").contains("LIMIT")), findings.toString());
        assertTrue(Files.exists(out.resolve("inspect_sql").resolve("11").resolve("Query_1.clone.sql")));
        assertTrue(Files.exists(out.resolve("inspect_layout").resolve("11").resolve("Tab_A.original.xml")));

        // Every document that was opened was closed again, and every session was logged off.
        assertTrue(calls.contains("PUT /biprws/raylight/v1/documents/11 token=\"TOKEN-1\""), calls.toString());
        assertTrue(calls.contains("PUT /biprws/raylight/v1/documents/12 token=\"TOKEN-1\""), calls.toString());
        assertEquals(2, calls.stream().filter(c -> c.startsWith("POST /biprws/logoff")).count());
        // Only GETs, the closing PUTs, logon and logoff were sent: inspect changes nothing.
        assertTrue(calls.stream().allMatch(c -> c.startsWith("GET ") || c.startsWith("PUT /biprws/raylight/v1/documents/1") || c.startsWith("POST /biprws/log")), calls.toString());
    }
}
