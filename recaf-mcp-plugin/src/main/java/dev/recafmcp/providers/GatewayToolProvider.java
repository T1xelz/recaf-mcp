package dev.recafmcp.providers;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.recafmcp.util.ParallelUtil;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import software.coley.recaf.services.workspace.WorkspaceManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Provider for {@code call-tools}, which runs one or many registered tools in a single request.
 * <p>
 * Runs of adjacent read-only calls execute in parallel. Every other call executes alone and in order,
 * so a read placed after a rename always observes it.
 */
public class GatewayToolProvider extends AbstractToolProvider {
	static final String NAME = "call-tools";
	private static final int MAX_CALLS = 50;
	private static final int DEFAULT_MAX_CHARS = 20_000;
	private static final int MAX_MAX_CHARS = 200_000;

	/** Tools that neither change state nor depend on another call having finished. */
	private static final Set<String> READ_ONLY = Set.of(
			"workspace-get-info", "workspace-list-resources", "workspace-get-history",
			"class-list", "class-count", "class-get-info", "class-get-hierarchy", "class-search-by-name",
			"method-list", "field-list", "field-get-value", "field-get-all-constants", "package-list",
			"decompile-class", "decompile-method", "decompile-diff", "decompiler-list",
			"disassemble-class", "disassemble-method",
			"search-strings", "search-strings-count", "search-numbers", "search-references", "search-declarations",
			"search-instructions", "search-instruction-sequence", "search-files", "search-text-in-decompilation",
			"xrefs-to", "xrefs-from", "xrefs-count",
			"inheritance-subtypes", "inheritance-supertypes", "inheritance-common-parent",
			"mapping-export", "mapping-list-formats", "comment-get", "comment-search", "transform-list",
			"search-tools", "describe-recaf-api"
	);

	private final ToolRegistry registry;
	private final ObjectMapper mapper = new ObjectMapper();

	public GatewayToolProvider(McpSyncServer server, WorkspaceManager workspaceManager, ToolRegistry registry) {
		super(server, workspaceManager);
		this.registry = registry;
	}

	private record Call(int index, String tool, Map<String, Object> args) {
	}

	@Override
	public void registerTools() {
		Tool tool = Tool.builder()
				.name(NAME)
				.description("Run one or more Recaf tools in one request; batch related calls. " +
						"Calls run in order, adjacent read-only ones in parallel, and one failure does not stop the rest. " +
						"Common tools: workspace-open(path), class-list(packageFilter?), class-search-by-name(pattern), " +
						"class-get-info(className), decompile-class(className), decompile-method(className, methodName), " +
						"search-strings(query), xrefs-to(className, memberName?), rename-batch(renames). " +
						"Use search-tools for the others.")
				.inputSchema(createSchema(
						Map.of(
								"calls", objectArrayParam("Calls to run, at most " + MAX_CALLS,
										Map.of(
												"tool", stringParam("Tool name"),
												"args", Map.of("type", "object", "description", "Tool arguments")
										), List.of("tool")),
								"stopOnError", boolParam("Skip the remaining calls after a failure (default false)"),
								"maxChars", intParam("Longest output per call, the rest is cut (default " + DEFAULT_MAX_CHARS + ")")
						),
						List.of("calls")
				))
				.build();
		registerTool(tool, (exchange, args) -> runBatch(args));
	}

	private CallToolResult runBatch(Map<String, Object> args) {
		List<Call> calls = parseCalls(args.get("calls"));
		boolean stopOnError = getBoolean(args, "stopOnError", false);
		int maxChars = Math.clamp(getInt(args, "maxChars", DEFAULT_MAX_CHARS), 100, MAX_MAX_CHARS);

		List<CallToolResult> results = new ArrayList<>(calls.size());
		boolean failed = false;
		while (results.size() < calls.size() && !(failed && stopOnError)) {
			int from = results.size();
			int to = from + 1;
			if (READ_ONLY.contains(calls.get(from).tool())) {
				while (to < calls.size() && READ_ONLY.contains(calls.get(to).tool())) {
					to++;
				}
			}
			for (ParallelUtil.Outcome<CallToolResult> outcome : ParallelUtil.map(calls.subList(from, to), this::invoke)) {
				CallToolResult result = outcome.error() == null
						? outcome.value() : createErrorResult(String.valueOf(outcome.error()));
				results.add(result);
				failed |= isError(result);
				if (failed && stopOnError) {
					break;
				}
			}
		}

		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < results.size(); i++) {
			CallToolResult result = results.get(i);
			if (calls.size() > 1) {
				sb.append("=== ").append(i).append(' ').append(calls.get(i).tool())
						.append(isError(result) ? " FAILED" : "").append(" ===\n");
			}
			sb.append(truncate(text(result), maxChars)).append('\n');
		}
		if (results.size() < calls.size()) {
			sb.append("=== skipped ").append(calls.size() - results.size()).append(" calls after the failure ===\n");
		}
		return CallToolResult.builder()
				.addTextContent(sb.toString().stripTrailing())
				.isError(results.stream().allMatch(GatewayToolProvider::isError))
				.build();
	}

	private List<Call> parseCalls(Object value) {
		if (!((value instanceof String json ? parseJson(json) : value) instanceof List<?> list) || list.isEmpty()) {
			throw new IllegalArgumentException("'calls' must be a non-empty array of {tool, args}");
		}
		if (list.size() > MAX_CALLS) {
			throw new IllegalArgumentException("Too many calls: " + list.size() + ", the maximum is " + MAX_CALLS);
		}
		List<Call> calls = new ArrayList<>(list.size());
		for (Object item : list) {
			if (!(item instanceof Map<?, ?> map) || !(map.get("tool") instanceof String name)) {
				throw new IllegalArgumentException("calls[" + calls.size() + "] must be an object with a 'tool' name");
			}
			Object rawArgs = map.get("args");
			if (rawArgs instanceof String json) {
				rawArgs = parseJson(json);
			}
			if (rawArgs != null && !(rawArgs instanceof Map)) {
				throw new IllegalArgumentException("calls[" + calls.size() + "].args must be an object");
			}
			@SuppressWarnings("unchecked")
			Map<String, Object> callArgs = rawArgs == null ? Map.of() : (Map<String, Object>) rawArgs;
			calls.add(new Call(calls.size(), name, callArgs));
		}
		return calls;
	}

	private Object parseJson(String json) {
		try {
			return json.isBlank() ? null : mapper.readValue(json, Object.class);
		} catch (JsonProcessingException e) {
			throw new IllegalArgumentException("Invalid JSON: " + e.getOriginalMessage());
		}
	}

	private CallToolResult invoke(Call call) {
		ToolRegistry.ToolEntry entry = registry.get(call.tool());
		if (entry == null || entry.handler() == null) {
			String similar = registry.searchAny(call.tool().replace('-', ' ')).stream()
					.limit(8).map(ToolRegistry.ToolEntry::name).collect(Collectors.joining(", "));
			return createErrorResult("Unknown tool '" + call.tool() + "'." +
					(similar.isEmpty() ? " Use search-tools." : " Similar: " + similar));
		}
		if (NAME.equals(call.tool())) {
			return createErrorResult(NAME + " cannot be nested");
		}
		// The client never sees these schemas, so mistakes have to be reported here
		Set<String> known = entry.parameters().keySet();
		List<String> problems = new ArrayList<>();
		entry.requiredParameters().stream().filter(name -> call.args().get(name) == null)
				.forEach(name -> problems.add("missing '" + name + "'"));
		call.args().keySet().stream().filter(name -> !known.contains(name))
				.forEach(name -> problems.add("unknown '" + name + "'"));
		if (!problems.isEmpty()) {
			return createErrorResult(String.join(", ", problems) + ". Usage: " + entry.signature());
		}
		return entry.handler().apply(call.args());
	}

	private static boolean isError(CallToolResult result) {
		return Boolean.TRUE.equals(result.isError());
	}

	private static String text(CallToolResult result) {
		return result.content().stream()
				.filter(TextContent.class::isInstance)
				.map(content -> ((TextContent) content).text())
				.collect(Collectors.joining("\n"));
	}

	private static String truncate(String text, int maxChars) {
		if (text.length() <= maxChars) {
			return text;
		}
		int end = text.lastIndexOf('\n', maxChars);
		if (end < maxChars / 2) {
			end = maxChars;
		}
		return text.substring(0, end) + "\n[cut at " + end + " of " + text.length() + " chars, " +
				text.substring(0, end).lines().count() + " lines shown; narrow the call, page it " +
				"(offset/limit, startLine/maxLines) or raise maxChars]";
	}
}
