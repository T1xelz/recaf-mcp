package dev.recafmcp.providers;

import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.coley.recaf.services.workspace.WorkspaceManager;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class GatewayToolProviderTest {
	private final ToolRegistry registry = new ToolRegistry();
	private final AtomicInteger state = new AtomicInteger();
	private final CountDownLatch bothRunning = new CountDownLatch(2);

	@BeforeEach
	void setUp() {
		McpSyncServer server = mock(McpSyncServer.class);
		WorkspaceManager manager = mock(WorkspaceManager.class);
		AbstractToolProvider tools = new AbstractToolProvider(server, manager) {
			@Override
			public void registerTools() {
				registerTool(tool("class-count"), (e, a) -> createTextResult("count " + state.get()));
				registerTool(tool("rename-class"), (e, a) -> createTextResult("now " + state.incrementAndGet()));
				registerTool(tool("class-get-info"), (e, a) -> createTextResult("info " + getString(a, "name")));
				registerTool(tool("package-list"), (e, a) -> {
					bothRunning.countDown();
					try {
						return createTextResult("parallel " + bothRunning.await(5, TimeUnit.SECONDS));
					} catch (InterruptedException ex) {
						throw new IllegalStateException(ex);
					}
				});
			}

			private Tool tool(String name) {
				return Tool.builder().name(name).description("d").inputSchema(createSchema(
						Map.of("name", stringParam("n")),
						name.equals("class-get-info") ? List.of("name") : List.of())).build();
			}
		};
		tools.setToolRegistry(registry);
		tools.setExposed(false);
		tools.registerTools();
		GatewayToolProvider gateway = new GatewayToolProvider(server, manager, registry);
		gateway.setToolRegistry(registry);
		gateway.registerTools();
	}

	private CallToolResult run(Map<String, Object> args) {
		return registry.get("call-tools").handler().apply(args);
	}

	private static String text(CallToolResult result) {
		return ((TextContent) result.content().getFirst()).text();
	}

	private static Map<String, Object> call(String tool) {
		return Map.of("tool", tool);
	}

	@Test
	void readsObserveEarlierWrites() {
		String text = text(run(Map.of("calls", List.of(
				call("class-count"), call("rename-class"), call("class-count")))));
		assertTrue(text.contains("=== 0 class-count ===\ncount 0"), text);
		assertTrue(text.contains("=== 2 class-count ===\ncount 1"), text);
	}

	@Test
	void adjacentReadsRunInParallel() {
		org.junit.jupiter.api.Assumptions.assumeTrue(Runtime.getRuntime().availableProcessors() >= 4);
		String text = text(run(Map.of("calls", List.of(call("package-list"), call("package-list")))));
		assertFalse(text.contains("parallel false"), text);
	}

	@Test
	void failuresAreIsolatedAndExplained() {
		CallToolResult result = run(Map.of("calls", List.of(
				call("class-get-info"), call("class-inof"), call("call-tools"),
				Map.of("tool", "class-get-info", "args", "{\"name\":\"A\"}"))));
		String text = text(result);
		assertNotEquals(Boolean.TRUE, result.isError());
		assertTrue(text.contains("missing 'name'. Usage: class-get-info(name)"), text);
		assertTrue(text.contains("Unknown tool 'class-inof'. Similar: "), text);
		assertTrue(text.contains("cannot be nested"), text);
		assertTrue(text.contains("info A"), text);
	}

	@Test
	void stopOnErrorSkipsTheRest() {
		CallToolResult result = run(Map.of("stopOnError", true, "calls", List.of(
				call("nope"), call("rename-class"))));
		assertEquals(0, state.get());
		assertTrue(text(result).contains("skipped 1 calls"));
		assertEquals(Boolean.TRUE, result.isError());
	}

	@Test
	void longOutputIsCut() {
		String text = text(run(Map.of("maxChars", 100, "calls", List.of(
				Map.of("tool", "class-get-info", "args", Map.of("name", "x".repeat(500)))))));
		assertTrue(text.contains("[cut at 100 of 505 chars"), text);
	}
}
