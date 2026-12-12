import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Test double MCP server spoken over stdio (line-delimited JSON-RPC).
 *
 * <p>Launched by StdioMcpClientTest via the single-file source launcher
 * ({@code java FakeMcpServer.java}). Behaviour is keyed off the tool
 * arguments so tests can drive success, tool-error, protocol-error,
 * slow-response and server-death paths deterministically:</p>
 * <ul>
 *   <li>{@code run} + {@code cmd} containing {@code boom} -&gt; isError text result</li>
 *   <li>{@code run} + {@code cmd} containing {@code slow} -&gt; sleeps 3s, then succeeds</li>
 *   <li>{@code run} otherwise -&gt; echoes {@code echo:<cmd>}</li>
 *   <li>{@code die} -&gt; replies, then exits the process</li>
 *   <li>any other tool name -&gt; JSON-RPC error -32602</li>
 * </ul>
 *
 * <p>Parsing is intentionally crude (regex over the raw line); this is a
 * test double, not a product parser.</p>
 */
public class FakeMcpServer {

    private static final Pattern ID_RE = Pattern.compile("\"id\"\\s*:\\s*(-?\\d+)");
    private static final Pattern METHOD_RE = Pattern.compile("\"method\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern NAME_RE = Pattern.compile("\"name\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern CMD_RE = Pattern.compile("\"cmd\"\\s*:\\s*\"([^\"]*)\"");

    public static void main(String[] args) throws Exception {
        BufferedReader in = new BufferedReader(
                new InputStreamReader(System.in, StandardCharsets.UTF_8));
        BufferedWriter out = new BufferedWriter(
                new OutputStreamWriter(System.out, StandardCharsets.UTF_8));
        Object writeLock = new Object();
        String line;
        while ((line = in.readLine()) != null) {
            String requestLine = line;
            // One thread per request: a slow tool must not block later fast ones,
            // matching real async MCP servers (fastsh included).
            Thread worker = new Thread(() -> {
                try {
                    handle(requestLine, out, writeLock);
                } catch (Exception ignored) {
                    // Test double: a broken worker must not hang the read loop.
                }
            }, "fake-mcp-worker");
            worker.setDaemon(true);
            worker.start();
        }
    }

    private static void handle(String line, BufferedWriter out, Object writeLock) throws Exception {
        String method = group(METHOD_RE, line);
        if (method == null) {
            return;
        }
        long id = idOf(line);
        String response = switch (method) {
            case "initialize" -> "{\"jsonrpc\":\"2.0\",\"id\":" + id
                    + ",\"result\":{\"protocolVersion\":\"2025-06-18\","
                    + "\"capabilities\":{\"tools\":{}},"
                    + "\"serverInfo\":{\"name\":\"fake-mcp\",\"version\":\"0.1\"}}}";
            case "notifications/initialized" -> null;
            case "ping" -> "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":{}}";
            case "tools/list" -> "{\"jsonrpc\":\"2.0\",\"id\":" + id
                    + ",\"result\":{\"tools\":[" + toolList() + "]}}";
            case "tools/call" -> callTool(id, line);
            default -> "{\"jsonrpc\":\"2.0\",\"id\":" + id
                    + ",\"error\":{\"code\":-32601,\"message\":\"unknown method: " + method + "\"}}";
        };
        if (response != null) {
            synchronized (writeLock) {
                out.write(response);
                out.newLine();
                out.flush();
            }
        }
        if ("tools/call".equals(method) && "die".equals(group(NAME_RE, line))) {
            System.exit(7);
        }
    }

    private static String callTool(long id, String line) throws Exception {
        String name = group(NAME_RE, line);
        String cmd = group(CMD_RE, line);
        if ("die".equals(name)) {
            return textResult(id, "dying", false);
        }
        if (!"run".equals(name)) {
            return "{\"jsonrpc\":\"2.0\",\"id\":" + id
                    + ",\"error\":{\"code\":-32602,\"message\":\"unknown tool: " + name + "\"}}";
        }
        String command = cmd == null ? "" : cmd;
        if (command.contains("slow")) {
            Thread.sleep(3000L);
        }
        if (command.contains("boom")) {
            return textResult(id, "fake boom failure", true);
        }
        return textResult(id, "echo:" + command, false);
    }

    private static String textResult(long id, String text, boolean isError) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id
                + ",\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"" + text + "\"}],"
                + "\"isError\":" + isError + "}}";
    }

    private static String toolList() {
        String run = "{\"name\":\"run\",\"description\":\"fake run\","
                + "\"inputSchema\":{\"type\":\"object\",\"properties\":{"
                + "\"cmd\":{\"type\":\"string\",\"description\":\"command\"}},"
                + "\"required\":[\"cmd\"]}}";
        String runBatch = "{\"name\":\"run_batch\",\"description\":\"fake batch\","
                + "\"inputSchema\":{\"type\":\"object\",\"properties\":{"
                + "\"cmds\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}}}}}";
        String session = "{\"name\":\"session\",\"description\":\"fake session\","
                + "\"inputSchema\":{\"type\":\"object\",\"properties\":{"
                + "\"action\":{\"type\":\"string\",\"enum\":[\"start\",\"read\",\"write\",\"kill\",\"list\"]}}}}";
        return run + "," + runBatch + "," + session;
    }

    private static long idOf(String line) {
        String raw = group(ID_RE, line);
        return raw == null ? -1L : Long.parseLong(raw);
    }

    private static String group(Pattern pattern, String line) {
        Matcher matcher = pattern.matcher(line);
        return matcher.find() ? matcher.group(1) : null;
    }
}
