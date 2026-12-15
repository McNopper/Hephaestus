package com.opencode.ide.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.opencode.ide.client.model.ChatEntry;
import com.opencode.ide.client.model.HealthStatus;
import com.opencode.ide.client.model.McpServerInfo;
import com.opencode.ide.client.model.Model;
import com.opencode.ide.client.model.Provider;
import com.opencode.ide.client.model.ProviderList;
import com.opencode.ide.client.model.Session;
import com.opencode.ide.client.model.SessionStatus;
import com.opencode.ide.client.model.SkillInfo;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.AfterClass;
import org.junit.Assume;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Component test: exercises the real {@code HttpOpencodeClient} over real HTTP against a local stub
 * server (JDK-embedded), verifying request paths/methods/ bodies and response parsing for the chat
 * surface. No Eclipse, no opencode.
 *
 * <p>Everything here speaks <b>opencode v2</b>: every request path is prefixed {@code /api}, list
 * endpoints answer a {@code {"data":[...]}} envelope, and the chat send is the asynchronous {@code
 * POST /prompt} + poll dance rather than v1's single blocking {@code POST /message}. The stub
 * therefore registers its contexts under {@code /api/...} - a v1-shaped stub would 404 every call.
 */
public class HttpOpencodeClientComponentTest {

  /** One recorded stub hit, so the multi-request send path can be asserted in order. */
  private record Recorded(String method, String path, String body) {

    boolean is(String expectedMethod, String expectedPath) {
      return expectedMethod.equals(method) && expectedPath.equals(path);
    }
  }

  /** v2 {@code GET /api/info}: no health flag - reaching it at all is the health signal. */
  private static final String INFO_BODY =
      """
            {"version":"2.0.10","pid":4711,"urls":["http://127.0.0.1:4096"],
             "paths":{"config":"C:\\\\Users\\\\dev\\\\.config\\\\opencode"}}
            """;

  /** v2 message list: {@code {"data":[...]}}, NEWEST FIRST, with a completed assistant turn. */
  private static final String COMPLETED_TURN =
      """
            {"data":[
              {"id":"msg_a1","sessionID":"ses_new","type":"assistant",
               "time":{"created":2,"completed":9},
               "agent":"build","model":{"id":"llm-1","providerID":"opencode","variant":"high"},
               "content":[{"type":"text","text":"The answer is $4$."}],
               "cost":0.0065,
               "tokens":{"input":10,"output":3,"reasoning":0,"cache":{"read":0,"write":0}},
               "finish":"stop"},
              {"id":"msg_u1","sessionID":"ses_new","type":"user","time":{"created":1},
               "text":"What is 2+2?"}
            ]}
            """;

  /** The same turn mid-stream: the assistant message exists but has no {@code time.completed}. */
  private static final String STREAMING_TURN =
      """
            {"data":[
              {"id":"msg_a1","sessionID":"ses_new","type":"assistant","time":{"created":2},
               "agent":"build","model":{"id":"llm-1","providerID":"opencode","variant":"high"},
               "content":[{"type":"text","text":"The answer"}]},
              {"id":"msg_u1","sessionID":"ses_new","type":"user","time":{"created":1},
               "text":"What is 2+2?"}
            ]}
            """;

  /** v2's {@code POST /prompt} ack: the QUEUED user message (this turn's anchor). */
  private static final String PROMPT_ACK =
      """
            {"data":{"id":"msg_u1","sessionID":"ses_new","type":"user","time":{"created":1}}}
            """;

  /**
   * The boundary BETWEEN two tool calls (live shape from the 2026-09-29 push turn): the narration
   * step is completed with {@code finish: tool-calls} and the first tool's part is already terminal
   * - nothing is visibly in flight, yet the turn continues.
   */
  private static final String INTERSTEP_QUIET =
      """
            {"data":[
              {"id":"msg_a1","sessionID":"ses_new","type":"assistant",
               "time":{"created":2,"completed":9},
               "agent":"build","model":{"id":"llm-1","providerID":"opencode","variant":"high"},
               "content":[{"type":"text","text":"Verifying the state, then pushing:"},
                          {"type":"tool","name":"bash","state":{"status":"completed","output":"ok"}}],
               "finish":"tool-calls"},
              {"id":"msg_u1","sessionID":"ses_new","type":"user","time":{"created":1},
               "text":"push it"}
            ]}
            """;

  /** The turn's real end: the final assistant text with {@code finish: stop}. */
  private static final String FINAL_AFTER_TOOLS =
      """
            {"data":[
              {"id":"msg_a2","sessionID":"ses_new","type":"assistant",
               "time":{"created":12,"completed":19},
               "agent":"build","model":{"id":"llm-1","providerID":"opencode","variant":"high"},
               "content":[{"type":"text","text":"Pushed."}],
               "finish":"stop"},
              {"id":"msg_a1","sessionID":"ses_new","type":"assistant",
               "time":{"created":2,"completed":9},
               "agent":"build","model":{"id":"llm-1","providerID":"opencode","variant":"high"},
               "content":[{"type":"text","text":"Verifying the state, then pushing:"},
                          {"type":"tool","name":"bash","state":{"status":"completed","output":"ok"}}],
               "finish":"tool-calls"},
              {"id":"msg_u1","sessionID":"ses_new","type":"user","time":{"created":1},
               "text":"push it"}
            ]}
            """;

  /**
   * A RESUMED session's first poll: the new turn's assistant message is still empty, while the
   * history carries a COMPLETED assistant and an {@code idle} marker from a previous turn.
   * Answering from those is the bug this guards.
   */
  private static final String RESUMED_STREAMING =
      """
            {"data":[
              {"id":"msg_a2","sessionID":"ses_new","type":"assistant","time":{"created":11},
               "agent":"build","model":{"id":"llm-1","providerID":"opencode"},"content":[]},
              {"id":"msg_u2","sessionID":"ses_new","type":"user","time":{"created":10},"text":"again"},
              {"id":"msg_idle1","sessionID":"ses_new","type":"idle","time":{"created":5},
               "outcome":"succeeded"},
              {"id":"msg_a1","sessionID":"ses_new","type":"assistant",
               "time":{"created":2,"completed":3},"agent":"build",
               "model":{"id":"llm-1","providerID":"opencode"},
               "content":[{"type":"text","text":"stale answer"}],"finish":"stop"},
              {"id":"msg_u1","sessionID":"ses_new","type":"user","time":{"created":1},"text":"first"}
            ]}
            """;

  /** The resumed session's new turn, now completed. */
  private static final String RESUMED_COMPLETED =
      """
            {"data":[
              {"id":"msg_a2","sessionID":"ses_new","type":"assistant",
               "time":{"created":11,"completed":12},"agent":"build",
               "model":{"id":"llm-1","providerID":"opencode"},
               "content":[{"type":"text","text":"fresh answer"}],"finish":"stop"},
              {"id":"msg_u2","sessionID":"ses_new","type":"user","time":{"created":10},"text":"again"},
              {"id":"msg_idle1","sessionID":"ses_new","type":"idle","time":{"created":5},
               "outcome":"succeeded"},
              {"id":"msg_a1","sessionID":"ses_new","type":"assistant",
               "time":{"created":2,"completed":3},"agent":"build",
               "model":{"id":"llm-1","providerID":"opencode"},
               "content":[{"type":"text","text":"stale answer"}],"finish":"stop"},
              {"id":"msg_u1","sessionID":"ses_new","type":"user","time":{"created":1},"text":"first"}
            ]}
            """;

  private static com.sun.net.httpserver.HttpServer server;
  private static OpencodeClient client;

  private static final AtomicReference<String> lastMethod = new AtomicReference<>();
  private static final AtomicReference<String> lastPath = new AtomicReference<>();
  private static final AtomicReference<String> lastQuery = new AtomicReference<>();
  private static final AtomicReference<String> lastBody = new AtomicReference<>();
  private static final AtomicReference<String> lastAuth = new AtomicReference<>();

  /** Every stub hit since the last reset, in order. */
  private static final List<Recorded> requests = Collections.synchronizedList(new ArrayList<>());

  /** The raw query string of the latest hit per path (for location-scoping assertions). */
  private static final java.util.Map<String, String> queriesByPath =
      new java.util.concurrent.ConcurrentHashMap<>();

  /** Settable body served by the stub for {@code GET /api/info}. */
  private static final AtomicReference<String> infoBody = new AtomicReference<>(INFO_BODY);

  /** Settable body served by the stub for {@code POST /api/session/:id/prompt}. */
  private static final AtomicReference<String> promptAck = new AtomicReference<>(PROMPT_ACK);

  /**
   * Bodies served by successive {@code GET /api/session/:id/message} calls - the last entry repeats
   * forever. This is what lets a test drive the v2 reply poll through "still streaming" into
   * "completed".
   */
  private static final List<String> messageBodies = Collections.synchronizedList(new ArrayList<>());

  private static final AtomicInteger messageGets = new AtomicInteger();

  /**
   * Settable status/body the stub serves on the experimental wait route - the harness fields the
   * U-048 {@code waitForSession} test drives (204 settled, 404/503 fallbacks). Same semantics as
   * the shared {@code StubHttpComponentTest} overrides, scoped to the wait route so the other
   * experimental legs keep their fixed answers.
   */
  private static final AtomicInteger statusOverride = new AtomicInteger(200);

  private static final AtomicReference<String> bodyOverride = new AtomicReference<>();

  /**
   * Settable body served by the stub for {@code GET /api/shell} (T-300's abort-reclamation
   * enumeration surface); {@code null} answers 404 like a stub without the route.
   */
  private static final AtomicReference<String> shellListBody = new AtomicReference<>();

  /** Settable status the stub answers {@code DELETE /api/shell/:id} with (default 204). */
  private static final AtomicInteger shellDeleteStatus = new AtomicInteger(204);

  @BeforeClass
  public static void startStub() throws IOException {
    server = com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);

    server.createContext(
        "/api/experimental/mcp",
        exchange -> {
          recordExchange(exchange);
          String path = exchange.getRequestURI().getPath();
          respond(
              exchange,
              200,
              path.endsWith("/connect") || path.endsWith("/disconnect") ? "{\"data\":{}}" : "{}");
        });
    server.createContext(
        "/api/session",
        exchange -> {
          String path = recordExchange(exchange);
          lastQuery.set(exchange.getRequestURI().getRawQuery());
          lastAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));

          if (path.contains("error")) {
            respond(exchange, 500, "{\"error\":\"boom\"}");
            return;
          }
          if (path.endsWith("/interrupt")) {
            // "…idle" ids answer 404 (already idle); "denied" 403; everything else 200
            int status = path.contains("denied") ? 403 : path.contains("idle") ? 404 : 200;
            respond(
                exchange, status, status == 404 ? "{\"error\":\"session is not active\"}" : "{}");
            return;
          }
          if (path.endsWith("/background")
              || path.endsWith("/revert/stage")
              || path.endsWith("/revert/commit")
              || path.endsWith("/revert")) {
            respond(exchange, 200, "{\"data\":{}}");
            return;
          }
          if (path.endsWith("/form")) {
            respond(exchange, 200, "{\"data\":[{\"formID\":\"f_1\",\"title\":\"Deploy?\"}]}");
            return;
          }
          if (path.contains("/form/")) {
            respond(exchange, 200, "{\"data\":{}}");
            return;
          }
          if (path.endsWith("/shell")) {
            respond(exchange, 200, "{\"data\":{\"shellID\":\"sh_1\",\"status\":\"running\"}}");
            return;
          }
          if ("PATCH".equals(exchange.getRequestMethod()) && path.matches("/api/session/[^/]+")) {
            respond(exchange, 200, "{\"data\":{}}");
            return;
          }
          String response;
          if ("POST".equals(exchange.getRequestMethod()) && "/api/session".equals(path)) {
            // v2 session.create answers the resource ENVELOPE {data:{...}} -
            // the unwrap the client must do (a bare object once hid the id)
            response =
                """
                        {"data":{"id":"ses_new","projectID":"prj_1","title":"Eclipse Chat","agent":"build",
                          "model":{"id":"llm-1","providerID":"opencode","variant":"high"},
                          "time":{"created":1,"updated":1,"idle":0},
                          "location":{"directory":"C:\\\\repo"}}}
                        """;
          } else if (path.endsWith("/active")) {
            // v2 lists RUNNING sessions only; an absent session is idle
            response = "{\"data\":{\"ses_busy\":{\"type\":\"running\"}}}";
          } else if (path.endsWith("/message")) {
            response = nextMessagesBody();
          } else if (path.endsWith("/prompt")) {
            // v2 acks the QUEUED user message - the client anchors its
            // reply poll to this timestamp
            response = promptAck.get();
          } else {
            // /prompt, /agent, /model, /synthetic: v2 acks, the reply is polled
            response = "{}";
          }
          respond(exchange, 200, response);
        });

    // T-300: the shell-record surface - GET /api/shell (the location-scoped list the abort
    // reclamation enumerates) plus DELETE /api/shell/:id (terminate-and-remove)
    server.createContext(
        "/api/shell",
        exchange -> {
          recordExchange(exchange);
          lastQuery.set(exchange.getRequestURI().getRawQuery());
          if ("DELETE".equals(exchange.getRequestMethod())) {
            respond(exchange, shellDeleteStatus.get(), "{\"data\":{}}");
            return;
          }
          String body = shellListBody.get();
          if (body == null) {
            respond(exchange, 404, "{\"error\":\"no route\"}");
            return;
          }
          respond(exchange, 200, body);
        });

    // v2 GET /api/mcp: {"location":…, "data":[{"name","status"}]} (v1 was a bare map)
    server.createContext(
        "/api/mcp",
        exchange -> {
          recordExchange(exchange);
          lastQuery.set(exchange.getRequestURI().getRawQuery());
          respond(
              exchange,
              200,
              """
                    {"location":{"directory":"C:\\\\repo"},
                     "data":[{"name":"tasks","status":"connected"},
                             {"name":"graphics","status":"error"}]}
                    """);
        });

    // v2 registration moved to PUT /api/experimental/mcp/:server
    server.createContext(
        "/api/worktree",
        exchange -> {
          recordExchange(exchange);
          lastQuery.set(exchange.getRequestURI().getRawQuery());
          String path = exchange.getRequestURI().getPath();
          String body =
              path.endsWith("/refresh")
                  ? "{\"data\":{}}"
                  : "POST".equals(exchange.getRequestMethod())
                      ? "{\"data\":{\"directory\":\"C:/wt\",\"branch\":\"b\"}}"
                      : "{\"data\":[{\"directory\":\"C:/wt\",\"branch\":\"b\"}]}";
          respond(exchange, 200, body);
        });
    // Wave A (2026-09-25): the v2 adoption routes - location/project/
    // plugin/credential/websearch/reference/pty plus the experimental
    // session surface (export/log/stats/terminal) and persistent-pty.
    server.createContext(
        "/api/location",
        exchange -> {
          recordExchange(exchange);
          respond(
              exchange,
              200,
              "{\"data\":{\"directory\":\"C:/repo\",\"project\":{\"id\":\"proj_1\"}}}");
        });
    server.createContext(
        "/api/project",
        exchange -> {
          recordExchange(exchange);
          respond(exchange, 200, "{\"data\":{}}");
        });
    server.createContext(
        "/api/plugin",
        exchange -> {
          recordExchange(exchange);
          respond(exchange, 200, "{\"data\":[]}");
        });
    server.createContext(
        "/api/credential",
        exchange -> {
          recordExchange(exchange);
          // T-288: GET [credential.list] answers {data: Credential.Entry[]}; the wire entries
          // also carry a value object with LIVE secret material on a real server - the fixture
          // carries a placeholder shape only (no token strings, placeholder integration ids,
          // D-004), matching what the client is allowed to keep.
          String body =
              "GET".equals(exchange.getRequestMethod())
                  ? "{\"data\":["
                      + "{\"id\":\"cred_1\",\"integrationID\":\"integration-one\","
                      + "\"label\":\"Primary\",\"active\":true,\"value\":{\"type\":\"oauth\"}},"
                      + "{\"id\":\"cred_2\",\"integrationID\":\"integration-two\","
                      + "\"label\":\"Spare\",\"active\":false,\"value\":{\"type\":\"oauth\"}}"
                      + "]}"
                  : "{\"data\":{}}";
          respond(exchange, 200, body);
        });
    server.createContext(
        "/api/websearch",
        exchange -> {
          recordExchange(exchange);
          String path = exchange.getRequestURI().getPath();
          respond(
              exchange,
              200,
              path.endsWith("/provider")
                  ? "{\"data\":[{\"id\":\"brave\",\"name\":\"Brave\"}]}"
                  : "{\"data\":{\"providerID\":\"brave\",\"results\":[]}}");
        });
    server.createContext(
        "/api/reference",
        exchange -> {
          recordExchange(exchange);
          respond(exchange, 200, "{\"data\":[]}");
        });
    server.createContext(
        "/api/pty",
        exchange -> {
          recordExchange(exchange);
          respond(
              exchange,
              200,
              "GET".equals(exchange.getRequestMethod())
                  ? "{\"data\":[{\"id\":\"pty_1\",\"status\":\"running\"}]}"
                  : "{\"data\":{\"id\":\"pty_1\",\"status\":\"running\"}}");
        });
    server.createContext(
        "/api/experimental/session",
        exchange -> {
          recordExchange(exchange);
          String path = exchange.getRequestURI().getPath();
          if (path.contains("ses_error")) {
            // the shared failure mapping: any non-2xx -> OpencodeException
            respond(exchange, 500, "{\"error\":\"boom\"}");
            return;
          }
          if (path.endsWith("/wait")) {
            // the U-048 long-poll leg: the status/body overrides drive
            // the settled (204) and failure (404/503) answers; an empty
            // override body serves no-content, like the shared harness
            String waitBody = bodyOverride.get();
            if (waitBody == null || waitBody.isEmpty()) {
              exchange.getResponseHeaders().set("Content-Type", "application/json");
              exchange.sendResponseHeaders(statusOverride.get(), -1);
              exchange.close();
            } else {
              respond(exchange, statusOverride.get(), waitBody);
            }
            return;
          }
          if (path.endsWith("/context/usage")) {
            // T-292 live shape (2.5.1, probed 2026-12-15): {data: SessionContextUsage.Info} -
            // the SERVER's context accounting; the record is consume-only, so the payload here
            // carries the probed extra members too (throughSeq/compacted/steps) on purpose.
            respond(
                exchange,
                200,
                "{\"data\":{\"sessionID\":\"ses_123\",\"throughSeq\":133349,\"compacted\":true,"
                    + "\"compactionCount\":34,\"estimatedTotal\":783626,"
                    + "\"window\":{\"measured\":779175,\"limit\":1000000,"
                    + "\"compactionTrigger\":850000,\"reserve\":150000,"
                    + "\"lastOutput\":357,\"lastReasoning\":388,"
                    + "\"model\":{\"id\":\"m1\",\"providerID\":\"prov\",\"variant\":\"max\"}},"
                    + "\"steps\":[{\"seq\":5,\"messageID\":\"msg_1\",\"prompt\":18396,"
                    + "\"input\":17628,\"output\":148,\"reasoning\":277,\"cacheRead\":768,"
                    + "\"cacheWrite\":0,\"delta\":18396,\"label\":\"x\"}]}}");
            return;
          }
          if (path.endsWith("/export")) {
            respond(exchange, 200, "the export document");
            return;
          }
          if (path.endsWith("/log")) {
            respond(exchange, 200, "the session log");
            return;
          }
          respond(exchange, 200, "{\"data\":{\"sessions\":0,\"terminal\":\"idle\"}}");
        });
    server.createContext(
        "/api/experimental/persistent-pty",
        exchange -> {
          recordExchange(exchange);
          respond(exchange, 200, "{\"data\":{\"ptyID\":\"pty_1\",\"screen\":\"busy\"}}");
        });

    server.createContext(
        "/api/vcs",
        exchange -> {
          recordExchange(exchange);
          respond(exchange, 200, "{\"data\":{\"branch\":\"main\",\"dirty\":1}}");
        });
    server.createContext(
        "/api/skill",
        exchange -> {
          recordExchange(exchange);
          lastQuery.set(exchange.getRequestURI().getRawQuery());
          respond(
              exchange,
              200,
              """
                    {"data":[{"name":"cpp-tools","description":"C++ execution utility",
                              "location":"<built-in>","content":"…"}]}
                    """);
        });

    // v2 GET /api/config: an ARRAY of config sources, each {type, path, info}
    server.createContext(
        "/api/config",
        exchange -> {
          recordExchange(exchange);
          respond(
              exchange,
              200,
              """
                    [{"type":"document","path":"C:\\\\repo\\\\opencode.json",
                      "info":{"model":{"providerID":"acme","model":"llm-stale"}}}]
                    """);
        });

    server.createContext(
        "/api/info",
        exchange -> {
          recordExchange(exchange);
          respond(exchange, 200, infoBody.get());
        });

    // v2 GET /api/model: models are flat with a providerID (v1 nested them per provider)
    server.createContext(
        "/api/model",
        exchange -> {
          recordExchange(exchange);
          respond(
              exchange,
              200,
              """
                    {"data":[
                      {"id":"jev-1.13","modelID":"jev-1.13","providerID":"opencode","name":"Jev 1.13",
                       "capabilities":{"tools":false,"input":["text"],"output":["text"]},
                       "variants":[],"time":{"released":1789000000000},
                       "cost":[{"input":0.042,"output":0,"cache":{"read":0,"write":0}}],
                       "status":"active","enabled":true,"limit":{"context":64000,"output":0}},
                      {"id":"llama3","modelID":"llama3","providerID":"ollama","name":"Llama 3",
                       "capabilities":{"tools":true,"input":["text"],"output":["text"]},
                       "variants":[],"cost":[],"status":"active","enabled":true,
                       "limit":{"context":8192,"output":4096}}
                    ]}
                    """);
        });

    server.createContext(
        "/api/provider",
        exchange -> {
          recordExchange(exchange);
          respond(
              exchange,
              200,
              """
                    {"data":[{"id":"opencode","name":"OpenCode"},{"id":"ollama","name":"Ollama"}]}
                    """);
        });

    // deliberately answers 200 with NO body - the empty-body error path
    server.createContext(
        "/api/agent",
        exchange -> {
          recordExchange(exchange);
          exchange.getResponseHeaders().set("Content-Type", "application/json");
          exchange.sendResponseHeaders(200, -1);
          exchange.close();
        });

    server.start();
    int port = server.getAddress().getPort();
    client =
        new com.opencode.ide.client.internal.HttpOpencodeClient(
            new ConnectionConfig(URI.create("http://127.0.0.1:" + port), "opencode", "secret"));
  }

  @Before
  public void resetStub() {
    requests.clear();
    queriesByPath.clear();
    infoBody.set(INFO_BODY);
    promptAck.set(PROMPT_ACK);
    serveMessages(COMPLETED_TURN);
    statusOverride.set(200);
    bodyOverride.set(null);
    shellListBody.set(null);
    shellDeleteStatus.set(204);
  }

  @AfterClass
  public static void stopStub() {
    if (server != null) {
      server.stop(0);
    }
  }

  // ---------- stub plumbing ----------

  /** Records the exchange (method/path/body) and returns its path. */
  private static String recordExchange(com.sun.net.httpserver.HttpExchange exchange)
      throws IOException {
    String path = exchange.getRequestURI().getPath();
    String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    lastMethod.set(exchange.getRequestMethod());
    lastPath.set(path);
    lastBody.set(body);
    // ConcurrentHashMap rejects nulls: a request WITHOUT a query string
    // must clear the path's entry, not put(null)
    String query = exchange.getRequestURI().getRawQuery();
    if (query == null) {
      queriesByPath.remove(path);
    } else {
      queriesByPath.put(path, query);
    }
    requests.add(new Recorded(exchange.getRequestMethod(), path, body));
    return path;
  }

  private static void respond(com.sun.net.httpserver.HttpExchange exchange, int status, String json)
      throws IOException {
    byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().set("Content-Type", "application/json");
    exchange.sendResponseHeaders(status, bytes.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(bytes);
    }
  }

  /** Queues the bodies successive message GETs answer with; the last one repeats. */
  private static void serveMessages(String... bodies) {
    synchronized (messageBodies) {
      messageBodies.clear();
      Collections.addAll(messageBodies, bodies);
    }
    messageGets.set(0);
  }

  private static String nextMessagesBody() {
    int index = messageGets.getAndIncrement();
    synchronized (messageBodies) {
      if (messageBodies.isEmpty()) {
        return "{\"data\":[]}";
      }
      return messageBodies.get(Math.min(index, messageBodies.size() - 1));
    }
  }

  private static List<Recorded> recorded() {
    synchronized (requests) {
      return List.copyOf(requests);
    }
  }

  private static Recorded first(String method, String path) {
    for (Recorded request : recorded()) {
      if (request.is(method, path)) {
        return request;
      }
    }
    return null;
  }

  private static int count(String method, String path) {
    int n = 0;
    for (Recorded request : recorded()) {
      if (request.is(method, path)) {
        n++;
      }
    }
    return n;
  }

  // ---------- health ----------

  @Test
  public void healthIsProbedOnApiInfoAndCarriesTheVersion() throws Exception {
    HealthStatus health = client.getHealth();

    assertEquals("GET", lastMethod.get());
    assertEquals("v2 replaced /global/health with /api/info", "/api/info", lastPath.get());
    assertTrue("reaching /api/info at all IS the health signal", health.healthy());
    assertEquals("2.0.10", health.version());
  }

  @Test
  public void formsAndMcpManagementUseTheV2Verbs() throws Exception {
    assertEquals("one open form", 1, client.listForms("ses_1").size());
    assertEquals("/api/session/ses_1/form", lastPath.get());

    client.replyForm("ses_1", "f_1", Map.of("choice", "yes"));
    assertEquals("/api/session/ses_1/form/f_1/reply", lastPath.get());
    assertTrue(
        "the reply body is the declared Form.Reply shape: " + lastBody.get(),
        lastBody.get().contains("\"answer\""));
    assertTrue(
        "form values are echoed verbatim (the service owns the schema): " + lastBody.get(),
        lastBody.get().contains("\"choice\":\"yes\""));

    client.cancelForm("ses_1", "f_1");
    assertEquals("DELETE", lastMethod.get());
    assertEquals("/api/session/ses_1/form/f_1", lastPath.get());

    client.removeMcp("tools");
    assertEquals("/api/experimental/mcp/tools", lastPath.get());
    client.connectMcp("tools");
    assertEquals("/api/experimental/mcp/tools/connect", lastPath.get());
    client.disconnectMcp("tools");
    assertEquals("/api/experimental/mcp/tools/disconnect", lastPath.get());
  }

  /**
   * REGRESSION (B-023: the dialog's buttons acted on a different instance than the one shown): v2
   * resolves an UNSCOPED management call to the home location, while the dialog's list is
   * repo-scoped. Connect/ disconnect/remove must therefore emit the same {@code
   * location[directory]=…} bracket syntax the list call does.
   */
  @Test
  public void mcpManagementActionsCarryTheLocationScope() throws Exception {
    String dir = "C:\\Development\\GitHub\\Hephaestus";

    client.connectMcp("tools", dir);
    assertEquals("/api/experimental/mcp/tools/connect", lastPath.get());
    String connectQuery = queriesByPath.get("/api/experimental/mcp/tools/connect");
    assertTrue(
        "connect must scope like the list call: " + connectQuery,
        connectQuery != null
            && connectQuery.startsWith("location%5Bdirectory%5D=")
            && connectQuery.contains("Hephaestus"));

    client.disconnectMcp("tools", dir);
    String disconnectQuery = queriesByPath.get("/api/experimental/mcp/tools/disconnect");
    assertTrue(
        "disconnect must scope like the list call: " + disconnectQuery,
        disconnectQuery != null && disconnectQuery.startsWith("location%5Bdirectory%5D="));

    client.removeMcp("tools", dir);
    assertEquals("/api/experimental/mcp/tools", lastPath.get());
    String removeQuery = queriesByPath.get("/api/experimental/mcp/tools");
    assertTrue(
        "remove must scope like the list call: " + removeQuery,
        removeQuery != null && removeQuery.startsWith("location%5Bdirectory%5D="));

    // the single-arg variants stay UNSCOPED (the remote-node list is
    // unscoped; a null query REMOVES the path's queriesByPath entry)
    client.connectMcp("tools");
    assertNull(
        "unscoped variant must not emit a location param",
        queriesByPath.get("/api/experimental/mcp/tools/connect"));
  }

  @Test
  public void moveSessionPostsTheDirectory() throws Exception {
    client.moveSession("ses_123", "C:/other");

    assertEquals("POST", lastMethod.get());
    assertEquals("/api/session/ses_123/move", lastPath.get());
    assertTrue(
        "the body carries the directory: " + lastBody.get(),
        lastBody.get().contains("\"directory\":\"C:/other\""));
  }

  @Test
  public void switchAgentAndModelPostTheirSelections() throws Exception {
    client.switchSessionAgent("ses_123", "executor");
    assertEquals("POST", lastMethod.get());
    assertEquals("/api/session/ses_123/agent", lastPath.get());
    assertTrue(
        "the body carries the agent: " + lastBody.get(),
        lastBody.get().contains("\"agent\":\"executor\""));

    client.switchSessionModel("ses_123", "prov/model");
    assertEquals("/api/session/ses_123/model", lastPath.get());
    assertTrue(
        "the body carries the model: " + lastBody.get(),
        lastBody.get().contains("\"model\":\"prov/model\""));
  }

  @Test
  public void compactSessionPostsAnEmptyBody() throws Exception {
    client.compactSession("ses_123");

    assertEquals("POST", lastMethod.get());
    assertEquals("/api/session/ses_123/compact", lastPath.get());
    assertEquals("{}", lastBody.get());
  }

  @Test
  public void exportAndLogReadTheExperimentalRoutes() throws Exception {
    client.exportSession("ses_123");
    assertEquals("GET", lastMethod.get());
    assertEquals("/api/experimental/session/ses_123/export", lastPath.get());

    client.sessionLog("ses_123");
    assertEquals("/api/experimental/session/ses_123/log", lastPath.get());
  }

  @Test
  public void sessionStatsReadsTheStatsRoute() throws Exception {
    client.sessionStats();

    assertEquals("GET", lastMethod.get());
    assertEquals("/api/experimental/session/stats", lastPath.get());
  }

  @Test
  public void locationReloadAndProjectUpdateUseTheirRoutes() throws Exception {
    client.getLocation();
    assertEquals("GET", lastMethod.get());
    assertEquals("/api/location", lastPath.get());

    client.reloadLocation();
    assertEquals("POST", lastMethod.get());
    assertEquals("/api/location/reload", lastPath.get());

    client.updateProject("proj_1", "Renamed");
    assertEquals("PATCH", lastMethod.get());
    assertEquals("/api/project/proj_1", lastPath.get());
    assertTrue(
        "the body carries the name: " + lastBody.get(),
        lastBody.get().contains("\"name\":\"Renamed\""));
  }

  @Test
  public void credentialsAreRenamedActivatedAndRemoved() throws Exception {
    client.renameCredential("cred_1", "prod key");
    assertEquals("PATCH", lastMethod.get());
    assertEquals("/api/credential/cred_1", lastPath.get());
    assertTrue(
        "the body carries the label: " + lastBody.get(),
        lastBody.get().contains("\"label\":\"prod key\""));

    client.activateCredential("cred_1");
    assertEquals("POST", lastMethod.get());
    assertEquals("/api/credential/cred_1/activate", lastPath.get());

    client.removeCredential("cred_1");
    assertEquals("DELETE", lastMethod.get());
    assertEquals("/api/credential/cred_1", lastPath.get());
  }

  /**
   * T-288: the list verb reads {@code GET /api/credential} and parses the probed {@code
   * Credential.Entry} fields the manager renders; the fixture's value placeholder proves nothing
   * secret-shaped is needed to build the summaries (the parser never maps {@code value}).
   */
  @Test
  public void credentialListParsesTheLabelManagementFields() throws Exception {
    List<com.opencode.ide.client.model.CredentialSummary> credentials = client.listCredentials();

    assertEquals("GET", lastMethod.get());
    assertEquals("/api/credential", lastPath.get());
    assertEquals("both stub entries come back", 2, credentials.size());

    com.opencode.ide.client.model.CredentialSummary first = credentials.get(0);
    assertEquals("cred_1", first.id());
    assertEquals("integration-one", first.integrationID());
    assertEquals("Primary", first.label());
    assertTrue("the active flag travels", first.active());

    com.opencode.ide.client.model.CredentialSummary second = credentials.get(1);
    assertEquals("cred_2", second.id());
    assertEquals("integration-two", second.integrationID());
    assertEquals("Spare", second.label());
    assertFalse("the inactive flag travels", second.active());
  }

  @Test
  public void referencesPluginsAndProvidersAreListed() throws Exception {
    client.listReferences();
    assertEquals("GET", lastMethod.get());
    assertEquals("/api/reference", lastPath.get());

    client.listPlugins();
    assertEquals("/api/plugin", lastPath.get());

    client.listWebsearchProviders();
    assertEquals("/api/websearch/provider", lastPath.get());
  }

  @Test
  public void websearchPostsQueryAndProvider() throws Exception {
    client.websearch("opencode v2", "brave");

    assertEquals("POST", lastMethod.get());
    assertEquals("/api/websearch", lastPath.get());
    assertTrue(
        "query and provider travel: " + lastBody.get(),
        lastBody.get().contains("\"query\":\"opencode v2\"")
            && lastBody.get().contains("\"providerID\":\"brave\""));
  }

  @Test
  public void ptyLifecycleUsesThePtyRoutes() throws Exception {
    client.createPty("cmd", java.util.List.of("/c", "dir"), "C:/tmp", "build");
    assertEquals("POST", lastMethod.get());
    assertEquals("/api/pty", lastPath.get());
    assertTrue(
        "command/args/cwd/title travel: " + lastBody.get(),
        lastBody.get().contains("\"command\":\"cmd\"")
            && lastBody.get().contains("\"args\":[\"/c\",\"dir\"]")
            && lastBody.get().contains("\"cwd\":\"C:/tmp\"")
            && lastBody.get().contains("\"title\":\"build\""));

    client.listPtys();
    assertEquals("GET", lastMethod.get());
    assertEquals("/api/pty", lastPath.get());

    client.removePty("pty_1");
    assertEquals("DELETE", lastMethod.get());
    assertEquals("/api/pty/pty_1", lastPath.get());
  }

  /**
   * T-286 rework: the resize verb pins the live-probed {@code pty.update} body exactly
   * (T-287-probe-openapi.json, 2026-12-15 - the earlier "no live-probed pin" premise was false):
   * {@code {"size":{"rows":<int>,"cols":<int>}}}, no title member (the schema's {@code
   * additionalProperties:false} would 400 it), rows before cols.
   */
  @Test
  public void updatePtyPutsThePinnedResizeBody() throws Exception {
    client.updatePty("pty_1", 30, 120);

    assertEquals("the resize is the PUT route", "PUT", lastMethod.get());
    assertEquals("the pty id names the path", "/api/pty/pty_1", lastPath.get());
    assertEquals(
        "the pinned body: size only, rows then cols, no title",
        "{\"size\":{\"rows\":30,\"cols\":120}}",
        lastBody.get());
  }

  @Test
  public void terminalReadAndSnapshotUseThePersistentPtyRoutes() throws Exception {
    client.readSessionTerminal("ses_123");
    assertEquals("GET", lastMethod.get());
    assertEquals("/api/experimental/session/ses_123/terminal/read", lastPath.get());

    client.persistentPtySnapshot("pty_1");
    assertEquals("/api/experimental/persistent-pty/pty_1/snapshot", lastPath.get());
  }

  @Test
  public void pluginCheckTakesNoArgumentsAndUpdateListsTargets() throws Exception {
    client.checkPlugins();
    assertEquals("POST", lastMethod.get());
    assertEquals("/api/plugin/check", lastPath.get());
    assertEquals("the live-probed check body is empty", "{}", lastBody.get());

    client.updatePlugins(java.util.List.of("p1"));
    assertEquals("/api/plugin/update", lastPath.get());
    assertTrue(
        "targets travel: " + lastBody.get(), lastBody.get().contains("\"targets\":[\"p1\"]"));
  }

  @Test
  public void sessionTerminalInfoAndCreateUseTheExperimentalRoutes() throws Exception {
    client.sessionTerminal("ses_123");
    assertEquals("GET", lastMethod.get());
    assertEquals("/api/experimental/session/ses_123/terminal", lastPath.get());

    client.createSessionTerminal("ses_123", "cmd", java.util.List.of("/c"), "C:/tmp", "term");
    assertEquals("POST", lastMethod.get());
    assertEquals("/api/experimental/session/ses_123/terminal", lastPath.get());
    assertTrue(
        "the CreateInput fields travel: " + lastBody.get(),
        lastBody.get().contains("\"command\":\"cmd\"")
            && lastBody.get().contains("\"title\":\"term\""));
  }

  @Test
  public void renameSessionPatchesTheTitle() throws Exception {
    client.renameSession("ses_123", "New title");

    assertEquals("PATCH", lastMethod.get());
    assertEquals("/api/session/ses_123", lastPath.get());
    assertTrue(
        "the body carries the new title: " + lastBody.get(),
        lastBody.get().contains("\"title\":\"New title\""));
  }

  /** T-292: the context-usage verb reads the experimental route and parses the probed shape. */
  @Test
  public void sessionContextUsageReadsTheExperimentalRouteAndParsesTheServerNumbers()
      throws Exception {
    com.opencode.ide.client.model.SessionContextUsage usage =
        client.getSessionContextUsage("ses_123");

    assertEquals("GET", lastMethod.get());
    assertEquals("/api/experimental/session/ses_123/context/usage", lastPath.get());
    assertEquals("ses_123", usage.sessionID());
    assertEquals("estimatedTotal travels", 783_626L, usage.estimatedTotal());
    assertEquals("window.measured = the display number", 779_175L, usage.window().measured());
    assertEquals("window.limit = the percent denominator", 1_000_000L, usage.window().limit());
  }

  /** T-292: an unknown session 404s as SessionNotFoundError - the verb throws, callers hide. */
  @Test
  public void sessionContextUsageOnUnknownSessionThrows() {
    // the stub answers /api/session/.../error with 500; the usage route's own failure path is
    // the shared send() error mapping - proven by the 500 stub on the experimental handler below
    // (an OpencodeException, never a raw RuntimeException).
    try {
      client.getSessionContextUsage("ses_error");
      fail("the verb must throw on a failure status");
    } catch (Exception e) {
      assertTrue(
          "the failure maps to the client's exception type: " + e.getClass().getName(),
          e instanceof com.opencode.ide.client.OpencodeException);
    }
  }

  @Test
  public void backgroundCommitAndWorktreesUseTheV2Surface() throws Exception {
    client.backgroundSession("ses_123");
    assertEquals("POST", lastMethod.get());
    assertEquals("/api/session/ses_123/background", lastPath.get());

    client.commitSessionRevert("ses_123");
    assertEquals("/api/session/ses_123/revert/commit", lastPath.get());

    assertEquals("one worktree comes back", 1, client.listWorktrees("p1").size());
    assertEquals("/api/worktree", lastPath.get());
    assertTrue(
        "the query carries the REQUIRED project id: " + lastQuery.get(),
        lastQuery.get().contains("projectID=p1"));

    Map<String, Object> created = client.createWorktree("p1", "main", "b", "C:/wt", "n");
    assertEquals("the created worktree reports its branch", "b", created.get("branch"));

    client.refreshWorktrees("p1");
    assertEquals("/api/worktree/refresh", lastPath.get());
  }

  @Test
  public void garbage200BodyRaisesOpencodeExceptionWithEndpointStatusAndSnippet() {
    infoBody.set("<<not-json-garbage>>");
    try {
      client.getHealth();
      fail("expected OpencodeException for a 200 with a non-JSON body");
    } catch (OpencodeException expected) {
      assertTrue(
          "message should name the endpoint: " + expected.getMessage(),
          expected.getMessage().contains("/api/info"));
      assertTrue(
          "message should name the HTTP status: " + expected.getMessage(),
          expected.getMessage().contains("200"));
      assertTrue(
          "message should carry a body snippet: " + expected.getMessage(),
          expected.getMessage().contains("not-json-garbage"));
    }
  }

  @Test
  public void empty200BodyRaisesOpencodeException() {
    try {
      client.getAgents();
      fail("expected OpencodeException for a 200 with an empty body");
    } catch (OpencodeException expected) {
      assertTrue(
          "message should name the endpoint: " + expected.getMessage(),
          expected.getMessage().contains("/agent"));
      assertTrue(expected.getMessage().contains("200"));
    }
  }

  // ---------- sessions ----------

  @Test
  public void createSessionPostsTitleAndParsesResponse() throws Exception {
    Session session = client.createSession("Eclipse Chat");
    assertEquals("POST", lastMethod.get());
    assertEquals("/api/session", lastPath.get());
    assertTrue("body should contain the title", lastBody.get().contains("\"Eclipse Chat\""));
    assertNotNull(session);
    assertEquals("ses_new", session.id());
    assertEquals("Eclipse Chat", session.title());
    // v2 shape: the model triple is an object, the directory lives in location
    assertEquals("llm-1", session.modelId());
    assertEquals("opencode", session.providerId());
    assertEquals("C:\\repo", session.directory());
    assertFalse("a fresh session has no idle stamp", session.isIdle());
  }

  @Test
  public void basicAuthHeaderIsSent() throws Exception {
    client.createSession(null);
    String auth = lastAuth.get();
    assertNotNull("Authorization header expected when a password is set", auth);
    assertTrue(auth.startsWith("Basic "));
  }

  @Test
  public void createSessionWithDirectoryScopesViaLocationBody() throws Exception {
    Session session =
        client.createSession(null, java.nio.file.Path.of("C:/work/.git/opencode-fleet/t1"));
    assertEquals("POST", lastMethod.get());
    assertEquals("/api/session", lastPath.get());
    // v2 takes the directory as a location object in the BODY, not a query
    String body = lastBody.get();
    assertTrue(
        "body should carry the location object, got: " + body, body.contains("\"location\""));
    assertTrue(
        "body should carry the scoped path, got: " + body,
        body.contains("opencode-fleet") && body.contains("t1"));
    assertNotNull(session);
  }

  @Test
  public void deleteSessionUsesDeleteAndPropagatesFailure() throws Exception {
    client.deleteSession("ses_delete");
    assertEquals("DELETE", lastMethod.get());
    assertEquals("/api/session/ses_delete", lastPath.get());
    org.junit.Assert.assertThrows(OpencodeException.class, () -> client.deleteSession("ses_error"));
  }

  /**
   * v2 replaced {@code GET /session/status} (a full idle/busy map) with {@code GET
   * /session/active}, which lists ONLY the running sessions under a {@code data} object - absence
   * is what now means "idle".
   */
  @Test
  public void sessionStatusReadsTheActiveSessionMap() throws Exception {
    Map<String, SessionStatus> statuses = client.getSessionStatus();

    assertEquals("GET", lastMethod.get());
    assertEquals("/api/session/active", lastPath.get());
    assertEquals(1, statuses.size());
    assertEquals("busy", statuses.get("ses_busy").type());
    assertNull("an unlisted session is idle by absence", statuses.get("ses_new"));
  }

  // ---------- abort / interrupt ----------

  @Test
  public void abortSessionPostsToTheInterruptEndpoint() throws Exception {
    client.abortSession("ses_new");

    assertEquals("POST", lastMethod.get());
    assertEquals(
        "v2 renamed /abort to /interrupt", "/api/session/ses_new/interrupt", lastPath.get());
  }

  @Test
  public void abortSessionTolerates4xxAlreadyIdle() throws Exception {
    // the stub answers 404 "session is not active" for ids containing "idle";
    // abort racing a finished session must not surface that as an error
    client.abortSession("ses_idle");

    assertEquals("POST", lastMethod.get());
    assertEquals("/api/session/ses_idle/interrupt", lastPath.get());
  }

  @Test
  public void steerSessionPostsDeliverySteerOnThePromptRoute() throws Exception {
    client.steerSession("ses_run", "also do X");

    assertEquals("POST", lastMethod.get());
    assertEquals(
        "U-092: injection rides the prompt route", "/api/session/ses_run/prompt", lastPath.get());
    assertTrue(
        "the body carries the steer delivery: " + lastBody.get(),
        lastBody.get().contains("\"delivery\":\"steer\""));
    assertTrue(
        "the injected text travels: " + lastBody.get(), lastBody.get().contains("also do X"));
  }

  @Test
  public void steerSessionPropagatesHttpErrors() {
    // stub convention: a session id containing "error" answers 500 on every /api/session route
    org.junit.Assert.assertThrows(OpencodeException.class, () -> client.steerSession("error", "x"));
  }

  @Test
  public void abortDoesNotTreatAuthorizationFailureAsSuccess() {
    org.junit.Assert.assertThrows(OpencodeException.class, () -> client.abortSession("ses_denied"));
  }

  @Test
  public void waitForSessionSettlesOn204AndDegradesToFalseOnFailures() throws Exception {
    // 204 no content: the long-poll answered "settled"
    statusOverride.set(204);
    bodyOverride.set("");
    assertTrue(client.waitForSession("ses_wait", java.time.Duration.ofSeconds(1)));
    assertEquals("POST", lastMethod.get());
    assertEquals("/api/experimental/session/ses_wait/wait", lastPath.get());

    // 404 (older build without the experimental route) and 503 (busy)
    // both degrade to false - the watchdog falls back to its poll loop
    statusOverride.set(404);
    bodyOverride.set("{\"error\":\"no route\"}");
    assertFalse(client.waitForSession("ses_wait", java.time.Duration.ofSeconds(1)));
    statusOverride.set(503);
    assertFalse(client.waitForSession("ses_wait", java.time.Duration.ofSeconds(1)));
  }

  @Test
  public void abortSessionMaps5xxToOpencodeException() {
    try {
      client.abortSession("error");
      fail("expected OpencodeException");
    } catch (OpencodeException expected) {
      assertTrue(
          "message should name the endpoint: " + expected.getMessage(),
          expected.getMessage().contains("/api/session/error/interrupt"));
      assertTrue(
          "message should name the HTTP status: " + expected.getMessage(),
          expected.getMessage().contains("500"));
    }
  }

  // ---------- T-300: abort reclamation (shell-record surface + tree-kill) ----------

  @Test
  public void listShellTasksSendsTheLocationDirectoryQuery() throws Exception {
    shellListBody.set("{\"data\":[]}");
    client.listShellTasks("C:\\repo");

    assertEquals("GET", lastMethod.get());
    assertEquals("/api/shell", lastPath.get());
    String query = queriesByPath.get("/api/shell");
    assertNotNull("the location[directory] scoping parameter travels", query);
    assertTrue(
        "the directory travels URL-encoded: " + query,
        java.net.URLDecoder.decode(query.substring(query.indexOf('=') + 1), StandardCharsets.UTF_8)
            .equals("C:\\repo"));
  }

  @Test
  public void listShellTasksUnscopedOmitsTheQuery() throws Exception {
    shellListBody.set("{\"data\":[]}");
    client.listShellTasks();

    assertEquals("/api/shell", lastPath.get());
    assertNull("unscoped means no location parameter", queriesByPath.get("/api/shell"));
  }

  /**
   * THE AC-conjunction test (T-298 AC2+AC3+AC4, one probe run): a fake shell-record surface over
   * the stub PLUS real spawned process trees. In scope: a running record (live tree) and an
   * already-killed record (wrapper pre-killed - the live-proven T-289 transcript-3 orphan layout).
   * Out of scope: a sessionless {@code metadata:{}} record (AC3's pinned bystander) and ANOTHER
   * session's record. Everything asserts inside the ping's ~60s runtime window, so natural
   * completion cannot masquerade as the kill.
   */
  @Test
  public void reclaimSessionShellsReclaimsExactlyTheAbortedSessionsShells() throws Exception {
    Assume.assumeTrue(
        "real process trees are proven on Windows (the repo's gate platform)",
        System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win"));
    ClientLog previous = ClientLog.BACKEND.get();
    List<String> logs = Collections.synchronizedList(new ArrayList<>());
    ClientLog.install((level, message, cause) -> logs.add(message));
    Process liveWrapper = spawnPingTree();
    Process deadWrapper = spawnPingTree();
    Process bystander = spawnPingTree();
    ProcessHandle livePing = null;
    ProcessHandle orphanPing = null;
    ProcessHandle bystanderPing = null;
    try {
      livePing = awaitPingDescendant(liveWrapper);
      orphanPing = awaitPingDescendant(deadWrapper);
      bystanderPing = awaitPingDescendant(bystander);
      // the T-289 transcript-3 layout: the in-scope "killed" record's wrapper is already dead,
      // its work process survives as an orphan carrying the dead wrapper's pid
      deadWrapper.toHandle().destroyForcibly();
      deadWrapper.onExit().get(5, java.util.concurrent.TimeUnit.SECONDS);
      assertTrue(
          "precondition: the killed record's work process outlives its wrapper",
          orphanPing.isAlive());
      long livePid = liveWrapper.pid();
      long deadPid = deadWrapper.pid();
      long bystanderPid = bystander.pid();

      shellListBody.set(
          "{\"data\":["
              + "{\"id\":\"sh_scope_run\",\"status\":\"running\",\"command\":\"ping -n 60\","
              + "\"pid\":"
              + livePid
              + ",\"metadata\":{\"sessionID\":\"ses_x\",\"background\":true}},"
              + "{\"id\":\"sh_scope_dead\",\"status\":\"killed\",\"command\":\"ping -n 60\","
              + "\"pid\":"
              + deadPid
              + ",\"metadata\":{\"sessionID\":\"ses_x\"}},"
              + "{\"id\":\"sh_bystander\",\"status\":\"running\",\"command\":\"ping -n 60\","
              + "\"pid\":"
              + bystanderPid
              + ",\"metadata\":{}},"
              + "{\"id\":\"sh_other\",\"status\":\"running\",\"command\":\"ping -n 60\","
              + "\"pid\":999999999,\"metadata\":{\"sessionID\":\"ses_y\"}}"
              + "]}");

      int reclaimed = client.reclaimSessionShells("ses_x", "C:\\probe");

      // AC2: zero processes of BOTH in-scope trees (wrapper AND every descendant)
      awaitDead("the in-scope live wrapper", liveWrapper.toHandle());
      awaitDead("the in-scope live work process", livePing);
      awaitDead("the in-scope orphaned work process", orphanPing);
      // AC3: the bystanders survive - sessionless AND other-session records are out of scope
      assertTrue(
          "the sessionless bystander wrapper survives the reclaim", bystander.toHandle().isAlive());
      assertTrue(
          "the sessionless bystander work process survives the reclaim", bystanderPing.isAlive());
      // AC1: the selected set equals the sessionID filter's output - no more, no fewer
      assertEquals(2, reclaimed);
      // AC4b: no in-scope record left running - the running record was terminate-and-removed,
      // the already-killed record kept (it does not read running)
      assertEquals(
          "exactly the running in-scope record is removed",
          1,
          requests.stream()
              .filter(
                  r -> "DELETE".equals(r.method()) && r.path().equals("/api/shell/sh_scope_run"))
              .count());
      assertEquals(
          0,
          requests.stream()
              .filter(
                  r -> "DELETE".equals(r.method()) && !r.path().equals("/api/shell/sh_scope_run"))
              .count());
      // AC1: the enumeration was directory-scoped
      String query = queriesByPath.get("/api/shell");
      assertNotNull(query);
      assertTrue(
          "enumeration scoped by location[directory]", query.contains("location%5Bdirectory%5D="));
      // AC4a: one reclamation log entry per reclaimed shell (session id + shell id + wrapper pid)
      assertTrue(
          "log entry for the live tree carries session, shell id and pid",
          logs.stream()
              .anyMatch(
                  l ->
                      l.contains("sh_scope_run")
                          && l.contains("ses_x")
                          && l.contains(String.valueOf(livePid))));
      assertTrue(
          "log entry for the orphan kill carries session, shell id and pid",
          logs.stream()
              .anyMatch(
                  l ->
                      l.contains("sh_scope_dead")
                          && l.contains("ses_x")
                          && l.contains(String.valueOf(deadPid))));
      assertTrue(
          "no reclamation entry for the bystanders",
          logs.stream().noneMatch(l -> l.contains("sh_bystander") || l.contains("sh_other")));
    } finally {
      ClientLog.install(previous);
      destroyTree(liveWrapper, livePing);
      destroyTree(deadWrapper, orphanPing);
      destroyTree(bystander, bystanderPing);
    }
  }

  @Test
  public void reclaimSessionShellsKeepsGoingWhenARemoveRefuses() throws Exception {
    ClientLog previous = ClientLog.BACKEND.get();
    List<String> logs = Collections.synchronizedList(new ArrayList<>());
    ClientLog.install((level, message, cause) -> logs.add(level + ": " + message));
    try {
      // fake pids below the OS pid space (negative): the sweep must not touch the real
      // process table here - this test pins the per-record failure isolation only
      shellListBody.set(
          "{\"data\":["
              + "{\"id\":\"sh_a\",\"status\":\"running\",\"pid\":-1,"
              + "\"metadata\":{\"sessionID\":\"ses_x\"}},"
              + "{\"id\":\"sh_b\",\"status\":\"running\",\"pid\":-1,"
              + "\"metadata\":{\"sessionID\":\"ses_x\"}}"
              + "]}");
      shellDeleteStatus.set(500);

      int reclaimed = client.reclaimSessionShells("ses_x", null);

      assertEquals("a refused removal must not abandon the rest of the sweep", 2, reclaimed);
      assertTrue(
          "the refused removal is surfaced in the log",
          logs.stream().anyMatch(l -> l.contains("removal failed") && l.contains("sh_a")));
    } finally {
      ClientLog.install(previous);
    }
  }

  @Test
  public void reclaimSessionShellsPropagatesEnumerationFailure() {
    // shellListBody stays null - the stub answers 404 and the client maps it to an error
    assertThrows(OpencodeException.class, () -> client.reclaimSessionShells("ses_x", "C:\\probe"));
  }

  @Test
  public void reclaimSessionShellsRejectsBlankSessionIds() {
    assertThrows(IllegalArgumentException.class, () -> client.reclaimSessionShells(" ", null));
  }

  @Test
  public void killProcessTreeTerminatesALiveTree() throws Exception {
    Assume.assumeTrue(
        "real process trees are proven on Windows (the repo's gate platform)",
        System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win"));
    Process wrapper = spawnPingTree();
    try {
      ProcessHandle ping = awaitPingDescendant(wrapper);
      long start = System.currentTimeMillis();

      int killed = client.killProcessTree(wrapper.pid());

      awaitDead("the wrapper", wrapper.toHandle());
      awaitDead("the work process (ping)", ping);
      assertTrue("wrapper and work process reported terminated, got: " + killed, killed >= 2);
      long elapsed = System.currentTimeMillis() - start;
      assertTrue(
          "the kill landed inside the ping's ~60s runtime window (took "
              + elapsed
              + "ms) - natural completion cannot masquerade",
          elapsed < 10_000);
    } finally {
      destroyTree(wrapper, null);
    }
  }

  /**
   * The T-289 transcript-3 scenario: the wrapper is already dead (the server's wrapper-only
   * SIGTERM), its work process survives as an orphan carrying the dead wrapper's pid - the tree
   * still resolves over the process table and the orphan dies.
   */
  @Test
  public void killProcessTreeTerminatesOrphansUnderADeadWrapper() throws Exception {
    Assume.assumeTrue(
        "real process trees are proven on Windows (the repo's gate platform)",
        System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win"));
    Process wrapper = spawnPingTree();
    ProcessHandle ping = null;
    try {
      ping = awaitPingDescendant(wrapper);
      wrapper.toHandle().destroyForcibly();
      wrapper.onExit().get(5, java.util.concurrent.TimeUnit.SECONDS);
      assertTrue("precondition: the work process outlives its dead wrapper", ping.isAlive());

      int killed = client.killProcessTree(wrapper.pid());

      awaitDead("the orphaned work process (ping)", ping);
      assertTrue("the orphan kill was reported, got: " + killed, killed >= 1);
    } finally {
      destroyTree(wrapper, ping);
    }
  }

  @Test
  public void killProcessTreeToleratesUnknownAndRefusesTheOwnPid() {
    assertEquals(0, client.killProcessTree(999_999_999));
    assertEquals(
        "the harness never terminates itself",
        0,
        client.killProcessTree(ProcessHandle.current().pid()));
  }

  /** Spawns a real two-level tree: cmd.exe (wrapper) -> ping.exe (work, ~60s runtime). */
  private static Process spawnPingTree() throws IOException {
    return new ProcessBuilder("cmd.exe", "/c", "ping", "-n", "60", "127.0.0.1").start();
  }

  /** The tree's work process (a ping descendant), polled for up to ~5s. */
  private static ProcessHandle awaitPingDescendant(Process wrapper) throws Exception {
    long deadline = System.currentTimeMillis() + 5_000;
    while (System.currentTimeMillis() < deadline) {
      List<ProcessHandle> hit =
          wrapper
              .toHandle()
              .descendants()
              .filter(
                  h -> {
                    var command = h.info().command();
                    return command.isPresent()
                        && command.get().toLowerCase(java.util.Locale.ROOT).contains("ping");
                  })
              .toList();
      if (!hit.isEmpty()) {
        return hit.get(0);
      }
      Thread.sleep(100);
    }
    fail("the spawned tree never formed a ping work process");
    return null; // unreachable
  }

  /**
   * Polls until the handle is dead - the AC2 zero-processes assertion, bounded. The budget exceeds
   * the orphan scan's internal 10s process-enumeration bound (with margin), so a pathologically
   * slow machine cannot false-red an orphan test after a successful kill.
   */
  private static void awaitDead(String what, ProcessHandle handle) throws InterruptedException {
    long deadline = System.currentTimeMillis() + 15_000;
    while (handle.isAlive() && System.currentTimeMillis() < deadline) {
      Thread.sleep(50);
    }
    assertFalse(what + " survived the reclaim (still in the OS process table)", handle.isAlive());
  }

  /** Best-effort probe cleanup: no ping of any test may outlive the test. */
  private static void destroyTree(Process wrapper, ProcessHandle extra) {
    try {
      if (wrapper != null) {
        wrapper.toHandle().descendants().forEach(h -> h.destroyForcibly());
        wrapper.toHandle().destroyForcibly();
      }
      if (extra != null) {
        extra.destroyForcibly();
      }
    } catch (Exception ignored) {
      // best-effort cleanup of probe processes
    }
  }

  // ---------- messages ----------

  @Test
  public void getMessagesNormalizesTheNewestFirstEnvelopeToChronological() throws Exception {
    List<ChatEntry> entries = client.getMessages("ses_new");

    assertEquals("GET", lastMethod.get());
    assertEquals("/api/session/ses_new/message", lastPath.get());
    assertEquals("the {\"data\":[…]} envelope must be unwrapped", 2, entries.size());
    // the v2 WIRE is newest-first (the assistant reply leads in the fixture),
    // but getMessages normalizes to CHRONOLOGICAL for its consumers (B-008 /
    // rubberduck F-1: "later in the list = newer" is the client contract -
    // the fleet, the chat transcript and the fakes all work chronologically)
    assertTrue(entries.get(0).isUser());
    assertEquals(
        "a v2 user message carries a flat text, not parts", "What is 2+2?", entries.get(0).text());
    assertEquals("assistant", entries.get(1).info().role());
    assertEquals("The answer is $4$.", entries.get(1).text());
  }

  /** The observer's raw read: same endpoint, but the unwrapped {@code data} array, unparsed. */
  @Test
  public void getMessagesJsonReturnsTheRawDataArray() throws Exception {
    com.google.gson.JsonArray raw = client.getMessagesJson("ses_new");

    assertEquals("GET", lastMethod.get());
    assertEquals("/api/session/ses_new/message", lastPath.get());
    assertFalse(raw.isEmpty());
    assertTrue(raw.get(0).isJsonObject());
  }

  // ---------- the asynchronous v2 send path ----------

  /**
   * v2 split v1's single blocking {@code POST /message}: agent, model and the per-request system
   * prompt become session state set beforehand, then {@code POST /prompt} only QUEUES the turn. The
   * client restores the synchronous contract by polling the message list.
   */
  @Test
  public void sendMessageSetsAgentModelAndSystemThenPostsThePrompt() throws Exception {
    ChatEntry reply =
        client.sendMessage(
            new ChatRequest(
                "ses_new", "build", "opencode", "llm-1", "high", "SYSTEM-PROMPT", "What is 2+2?"));

    Recorded agent = first("POST", "/api/session/ses_new/agent");
    assertNotNull("the agent must be set as session state first", agent);
    assertTrue(agent.body().contains("\"agent\":\"build\""));

    Recorded model = first("POST", "/api/session/ses_new/model");
    assertNotNull("the model must be set as session state", model);
    assertTrue("v2 Model.Ref names the model 'id'", model.body().contains("\"id\":\"llm-1\""));
    assertTrue(model.body().contains("\"providerID\":\"opencode\""));
    assertTrue("variant folds into the model ref", model.body().contains("\"variant\":\"high\""));

    Recorded synthetic = first("POST", "/api/session/ses_new/synthetic");
    assertNotNull("the per-request system prompt becomes a synthetic message", synthetic);
    assertTrue(synthetic.body().contains("SYSTEM-PROMPT"));

    Recorded prompt = first("POST", "/api/session/ses_new/prompt");
    assertNotNull(prompt);
    assertTrue(prompt.body().contains("What is 2+2?"));

    assertNotNull(reply);
    assertEquals("assistant", reply.info().role());
    assertEquals("The answer is $4$.", reply.text());
    assertEquals("opencode/llm-1 (high)", reply.info().modelLabel());
    assertEquals("stop", reply.info().finish());
    assertTrue("the returned turn must be the completed one", reply.info().isComplete());
  }

  /** Only the prompt is posted when the request carries no agent/model/system. */
  @Test
  public void sendMessageOmitsTheStateCallsWhenNothingIsRequested() throws Exception {
    client.sendMessage(ChatRequest.of("ses_new", "hi"));

    assertNull(first("POST", "/api/session/ses_new/agent"));
    assertNull(first("POST", "/api/session/ses_new/model"));
    assertNull(first("POST", "/api/session/ses_new/synthetic"));
    assertNotNull(first("POST", "/api/session/ses_new/prompt"));
  }

  /**
   * The reply poll is the whole point of the v2 send: the first message list still shows the turn
   * streaming (no {@code time.completed}), so the client must fetch again and only return once the
   * assistant message is stamped.
   */
  @Test
  public void sendMessagePollsTheMessageListUntilTheReplyIsComplete() throws Exception {
    serveMessages(STREAMING_TURN, COMPLETED_TURN);

    ChatEntry reply = client.sendMessage(ChatRequest.of("ses_new", "What is 2+2?"));

    assertTrue(
        "the poll must have fetched the list more than once",
        count("GET", "/api/session/ses_new/message") >= 2);
    assertTrue("only a time.completed stamp ends the turn", reply.info().isComplete());
    assertEquals("The answer is $4$.", reply.text());
  }

  /**
   * REGRESSION (live 2026-09-29: the Eclipse chat settled a push turn mid-flight, rendering only
   * the 68-char narration): a completed inter-step assistant message whose own finish reason is
   * tool-calls is NEVER the turn's end - the step ended by CALLING a tool and the turn continues
   * after the result lands. Between two tool calls the message list is quiet and no part is in
   * flight, so only the finish reason sees the boundary; the quiet window alone settles early.
   */
  @Test
  public void interStepToolCallsMessageNeverSettlesTheTurn() throws Exception {
    promptAck.set(
        """
                {"data":{"id":"msg_u1","sessionID":"ses_new","type":"user","time":{"created":1}}}
                """);
    // the inter-step shape must outlive the quiet window (2s, 750ms polls)
    serveMessages(
        INTERSTEP_QUIET, INTERSTEP_QUIET, INTERSTEP_QUIET, INTERSTEP_QUIET, FINAL_AFTER_TOOLS);

    ChatEntry reply = client.sendMessage(ChatRequest.of("ses_new", "push it"));

    assertEquals("the final answer, not the inter-step narration", "Pushed.", reply.text());
    assertTrue(
        "the poll kept going past the quiet inter-step boundary",
        count("GET", "/api/session/ses_new/message") >= 5);
  }

  /**
   * B-024: the reply wait fails fast when the message list stops changing - the no-progress window
   * trips long before the absolute budget, as the marker subtype the chat recovers from instead of
   * failing the send.
   */
  @Test
  public void stalledReplyWaitThrowsReplyTimeoutQuickly() {
    promptAck.set(
        """
                {"data":{"id":"msg_u1","sessionID":"ses_new","type":"user","time":{"created":1}}}
                """);
    serveMessages(STREAMING_TURN); // never completes, never changes

    long started = System.currentTimeMillis();
    OpencodeException failure =
        assertThrows(
            OpencodeException.ReplyTimeout.class,
            () ->
                client.sendMessage(
                    ChatRequest.of("ses_new", "go"),
                    Duration.ofSeconds(30),
                    Duration.ofMillis(300),
                    null));
    assertTrue(failure.getMessage(), failure.getMessage().contains("no reply progress"));
    assertTrue(
        "the 300ms stall window beats the 30s budget (took "
            + (System.currentTimeMillis() - started)
            + "ms)",
        System.currentTimeMillis() - started < 15000);
  }

  /**
   * B-024: progress resets the stall window - a turn whose transcript keeps growing outlives the
   * window several times over and settles normally (the deliberate quiet-confirm wait on the final
   * evidence is not a stall).
   */
  @Test
  public void progressResetsTheStallWindow() throws Exception {
    promptAck.set(
        """
                {"data":{"id":"msg_u1","sessionID":"ses_new","type":"user","time":{"created":1}}}
                """);
    serveMessages(GROWING_1, GROWING_2, GROWING_3, COMPLETED_TURN);

    ChatEntry reply =
        client.sendMessage(
            ChatRequest.of("ses_new", "What is 2+2?"),
            Duration.ofSeconds(30),
            Duration.ofMillis(300),
            null);

    assertEquals("The answer is $4$.", reply.text());
    assertTrue(
        "the turn lived through several stall windows",
        count("GET", "/api/session/ses_new/message") >= 4);
  }

  /** Mid-stream variants of {@link #STREAMING_TURN} with growing text. */
  private static final String GROWING_1 = STREAMING_TURN;

  private static final String GROWING_2 =
      STREAMING_TURN.replace("\"The answer\"", "\"The answer is\"");
  private static final String GROWING_3 =
      STREAMING_TURN.replace("\"The answer\"", "\"The answer is $4$\"");

  /**
   * REGRESSION (the Eclipse chat returned an empty bubble ~200ms after every send): a RESUMED
   * session carries previous turns - a completed assistant message AND an {@code idle} marker.
   * Scanning the whole history for those ends the wait on the first poll and hands back the new,
   * still-empty assistant message. The wait must be anchored to THIS turn's prompt.
   */
  @Test
  public void resumedSessionIgnoresPreviousTurnsWhenWaitingForTheReply() throws Exception {
    promptAck.set(
        """
                {"data":{"id":"msg_u2","sessionID":"ses_new","type":"user","time":{"created":10}}}
                """);
    serveMessages(RESUMED_STREAMING, RESUMED_COMPLETED);

    ChatEntry reply = client.sendMessage(ChatRequest.of("ses_new", "again"));

    assertEquals("the NEW turn's reply, not the stale one", "msg_a2", reply.info().id());
    assertEquals("fresh answer", reply.text());
    assertTrue(reply.info().isComplete());
    assertTrue(
        "the old idle marker must not end the wait",
        count("GET", "/api/session/ses_new/message") >= 2);
  }

  /**
   * REGRESSION (the chat spun forever on a failing model): a turn that FAILS ends with an {@code
   * idle} marker (outcome=failed) and NO assistant message. The wait must surface the outcome, not
   * poll until the budget.
   */
  @Test
  public void failedTurnSurfacesTheOutcomeInsteadOfSpinning() {
    promptAck.set(
        """
                {"data":{"id":"msg_u2","sessionID":"ses_new","type":"user","time":{"created":10}}}
                """);
    serveMessages(
        """
                {"data":[
                  {"id":"msg_idle2","sessionID":"ses_new","type":"idle","time":{"created":11},
                   "outcome":"failed"},
                  {"id":"msg_u2","sessionID":"ses_new","type":"user","time":{"created":10},"text":"again"}
                ]}
                """);

    OpencodeException e =
        org.junit.Assert.assertThrows(
            OpencodeException.class, () -> client.sendMessage(ChatRequest.of("ses_new", "again")));
    assertTrue(
        "the outcome must be named: " + e.getMessage(),
        e.getMessage().contains("failed") && e.getMessage().contains("without a reply"));
  }

  /**
   * A turn can also end on the terminal {@code idle} message even when the assistant message never
   * gets a completion stamp - otherwise the client would poll until the budget expired.
   */
  @Test
  public void sendMessageAlsoStopsOnTheTerminalIdleMessage() throws Exception {
    serveMessages(
        STREAMING_TURN,
        """
                {"data":[
                  {"id":"msg_idle","sessionID":"ses_new","type":"idle","outcome":"succeeded",
                   "time":{"created":10}},
                  {"id":"msg_a1","sessionID":"ses_new","type":"assistant","time":{"created":2},
                   "content":[{"type":"text","text":"The answer"}]},
                  {"id":"msg_u1","sessionID":"ses_new","type":"user","time":{"created":1},
                   "text":"What is 2+2?"}
                ]}
                """);

    ChatEntry reply = client.sendMessage(ChatRequest.of("ses_new", "What is 2+2?"));

    assertNotNull(reply);
    assertEquals("assistant", reply.info().role());
    assertEquals("The answer", reply.text());
  }

  // ---------- MCP / skills / config ----------

  @Test
  public void registerMcpPutsTheServerNameInThePath() throws Exception {
    client.registerMcp("eclipse-build", McpServerConfig.enabled("http://127.0.0.1:12345/mcp"));

    assertEquals("v2 registers with PUT, not POST", "PUT", lastMethod.get());
    assertEquals(
        "v2 names the server in the path", "/api/experimental/mcp/eclipse-build", lastPath.get());
    String body = lastBody.get();
    assertFalse("v2 carries the name in the PUT path, not the body", body.contains("\"name\""));
    assertTrue(body.contains("\"config\":{"));
    assertTrue(body.contains("\"type\":\"remote\""));
    assertTrue(body.contains("\"url\":\"http://127.0.0.1:12345/mcp\""));
    assertTrue("oauth must be explicitly off", body.contains("\"oauth\":false"));
  }

  /**
   * Regression, re-pointed at v2: {@code GET /mcp} used to be a bare {@code
   * {"<name>":{"status":…}}} map, which array parsing choked on and killed the Server view. v2
   * answers {@code {"location":…,"data":[…]}} - the client must read the entries out of the
   * envelope, not the envelope itself.
   */
  @Test
  public void getMcpServersParsesTheDataEnvelope() throws Exception {
    List<McpServerInfo> servers = client.getMcpServers();

    assertEquals(2, servers.size());
    assertEquals("tasks", servers.get(0).id());
    assertEquals("connected", servers.get(0).status());
    assertEquals("graphics", servers.get(1).id());
    assertEquals("error", servers.get(1).status());
  }

  @Test
  public void getSkillsParsesTheListShape() throws Exception {
    List<SkillInfo> skills = client.getSkills();

    assertEquals(1, skills.size());
    assertEquals("cpp-tools", skills.get(0).name());
    assertTrue(skills.get(0).description().startsWith("C++ execution"));
  }

  /**
   * REGRESSION (Eclipse showed 0 MCP servers): the auxiliary lists resolve per LOCATION in v2 - an
   * unscoped call on the shared background service answers for the user's home directory. The
   * scoped variant must emit the nested object in bracket syntax ({@code location[directory]=…}); a
   * plain {@code location=<path>} string is rejected with HTTP 400.
   */
  @Test
  public void scopedAuxiliaryListsEmitLocationBracketSyntax() throws Exception {
    lastQuery.set(null);
    client.getMcpServers("C:\\Development\\GitHub\\Hephaestus");
    String mcpQuery = lastQuery.get();
    assertTrue(
        "mcp scope must use bracket syntax, got: " + mcpQuery,
        mcpQuery != null
            && mcpQuery.startsWith("location%5Bdirectory%5D=")
            && mcpQuery.contains("Hephaestus"));

    lastQuery.set(null);
    client.getSkills("C:\\Development\\GitHub\\Hephaestus");
    String skillQuery = lastQuery.get();
    assertTrue(
        "skill scope must use bracket syntax, got: " + skillQuery,
        skillQuery != null && skillQuery.startsWith("location%5Bdirectory%5D="));

    lastQuery.set(null);
    client.getMcpServers(); // unscoped stays unscoped (remote/dedicated servers)
    assertNull("unscoped calls must not emit a location param", lastQuery.get());

    // the same scoping on every other location-resolving auxiliary GET
    String dir = "C:\\Development\\GitHub\\Hephaestus";
    try {
      client.getAgents(dir);
    } catch (OpencodeException expected) {
      // this stub deliberately serves an empty body on /api/agent (the
      // empty-body error-path test) - the QUERY is the assertion target
    }
    assertTrue(
        "agent scope", queriesByPath.get("/api/agent").startsWith("location%5Bdirectory%5D="));
    client.getConfig(dir);
    assertTrue(
        "config scope", queriesByPath.get("/api/config").startsWith("location%5Bdirectory%5D="));
    client.getProviders(dir);
    assertTrue(
        "model catalog scope",
        queriesByPath.get("/api/model").startsWith("location%5Bdirectory%5D="));
    assertTrue(
        "provider catalog scope",
        queriesByPath.get("/api/provider").startsWith("location%5Bdirectory%5D="));
  }

  /**
   * v2 serves {@code GET /config} as an ARRAY of config sources; the default model is a {@code
   * {providerID, model}} object inside one source's {@code info}, not v1's flat {@code
   * "provider/model"} string.
   */
  @Test
  public void getConfigParsesDefaultModelFromTheSourceArray() throws Exception {
    com.opencode.ide.client.model.ConfigInfo config = client.getConfig();
    assertEquals("acme/llm-stale", config.model());
    String[] parts = config.defaultModelParts();
    assertEquals("acme", parts[0]);
    assertEquals("llm-stale", parts[1]);
  }

  /**
   * v2 deleted {@code GET /config/providers}. The client rebuilds the same {@link ProviderList}
   * from {@code GET /api/model} (flat models carrying a {@code providerID}) plus {@code GET
   * /api/provider}, so the Providers view keeps its provider-to-models structure.
   */
  @Test
  public void providersAreRebuiltFromTheModelAndProviderEndpoints() throws Exception {
    ProviderList list = client.getProviders();

    assertNotNull(first("GET", "/api/model"));
    assertNotNull(first("GET", "/api/provider"));
    assertEquals(2, list.providers().size());

    Provider opencode = list.providers().get(0);
    assertEquals("opencode", opencode.id());
    assertEquals("OpenCode", opencode.name());
    assertEquals("models must be grouped by providerID", 1, opencode.models().size());

    Model jev = opencode.models().get("jev-1.13");
    assertNotNull("the model map is keyed by model id", jev);
    assertEquals("Jev 1.13", jev.name());
    assertEquals(64000L, jev.limit().context());
    assertEquals("v2 cost is a LIST of price tiers", 0.042, jev.baseCost().input(), 0.0001);

    Provider ollama = list.providers().get(1);
    assertEquals("ollama", ollama.id());
    assertEquals(1, ollama.models().size());
    assertNotNull(ollama.models().get("llama3"));
  }

  // ---------- endpoints v2 removed ----------

  /**
   * v2 has no {@code POST /tui/:action} control endpoint any more. Driving an attached TUI would
   * mean publishing {@code tui.*} events, which this client does not do - so the call reports
   * "nothing driven" WITHOUT any HTTP.
   */
  @Test
  public void tuiActionIsANoOpWithoutAnyHttpCall() throws Exception {
    assertFalse(client.tuiAction("append-prompt", Map.of("text", "hello")));
    assertTrue("v2 must not issue a /tui request at all", recorded().isEmpty());
  }

  /** v2 removed {@code POST /log}; logging stays client-side and issues no request. */
  @Test
  public void logWritesClientSideWithoutAnyHttpCall() throws Exception {
    client.log("opencode-eclipse", "INFO", "hello", null);
    assertTrue("v2 must not issue a /log request at all", recorded().isEmpty());
  }

  // ---------- transport errors ----------

  @Test
  public void non2xxRaisesOpencodeException() throws Exception {
    // route the client at the /error endpoint via a bespoke client instance
    OpencodeClient failing =
        new com.opencode.ide.client.internal.HttpOpencodeClient(
            new ConnectionConfig(
                URI.create("http://127.0.0.1:" + server.getAddress().getPort()), null, null));
    try {
      failing.getMessages("error");
      fail("expected OpencodeException");
    } catch (OpencodeException expected) {
      assertTrue(expected.getMessage().contains("500"));
    }
  }
}
