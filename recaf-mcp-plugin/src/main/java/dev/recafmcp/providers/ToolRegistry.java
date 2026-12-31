package dev.recafmcp.providers;

import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * In-memory registry of every tool, whether listed over MCP or reachable only through {@code call-tools}.
 */
public class ToolRegistry {
	/**
	 * @param tool    Full definition, {@code null} for entries registered by description only.
	 * @param handler Error-wrapped handler, {@code null} for entries registered by description only.
	 */
	public record ToolEntry(String name, String description, String category,
	                        Tool tool, Function<Map<String, Object>, CallToolResult> handler) {
		String searchableText() {
			return (name + " " + description).toLowerCase(Locale.ROOT);
		}

		/** @return Schema of each parameter by name, sorted. */
		@SuppressWarnings("unchecked")
		Map<String, Map<String, Object>> parameters() {
			Map<String, Map<String, Object>> parameters = new TreeMap<>();
			if (tool != null && tool.inputSchema() != null && tool.inputSchema().properties() != null) {
				tool.inputSchema().properties().forEach((k, v) -> parameters.put(k, (Map<String, Object>) v));
			}
			return parameters;
		}

		List<String> requiredParameters() {
			return tool == null || tool.inputSchema() == null || tool.inputSchema().required() == null
					? List.of() : tool.inputSchema().required();
		}

		/** @return Compact form such as {@code class-list(limit?: integer, packageFilter?)}; strings are untyped. */
		String signature() {
			Map<String, Map<String, Object>> parameters = parameters();
			List<String> required = requiredParameters();
			List<String> parts = Stream.concat(
					required.stream(),
					parameters.keySet().stream().filter(name -> !required.contains(name)).map(name -> name + "?")
			).map(name -> {
				Map<String, Object> schema = parameters.get(name.replace("?", ""));
				Object type = schema == null ? null : schema.get("type");
				return type == null || "string".equals(type) ? name : name + ": " + type;
			}).toList();
			return name + "(" + String.join(", ", parts) + ")";
		}
	}

	private final List<ToolEntry> entries = new ArrayList<>();

	public synchronized void register(String name, String description, String category) {
		entries.add(new ToolEntry(name, description, category, null, null));
	}

	public synchronized void register(Tool tool, String category, Function<Map<String, Object>, CallToolResult> handler) {
		entries.add(new ToolEntry(tool.name(), tool.description(), category, tool, handler));
	}

	/** @return The entry with exactly this name, or {@code null}. */
	public synchronized ToolEntry get(String name) {
		return entries.stream().filter(entry -> entry.name().equals(name)).findFirst().orElse(null);
	}

	/** @return Entries containing every term of the query, or all entries for an empty query. */
	public List<ToolEntry> search(String query) {
		String[] terms = terms(query);
		return filter(entry -> Stream.of(terms).allMatch(entry.searchableText()::contains));
	}

	/** @return Entries containing at least one term of the query. */
	public List<ToolEntry> searchAny(String query) {
		String[] terms = terms(query);
		return filter(entry -> Stream.of(terms).anyMatch(entry.searchableText()::contains));
	}

	public synchronized int size() {
		return entries.size();
	}

	private synchronized List<ToolEntry> filter(Predicate<ToolEntry> predicate) {
		return entries.stream().filter(predicate).toList();
	}

	private static String[] terms(String query) {
		return query == null || query.isBlank()
				? new String[0] : query.toLowerCase(Locale.ROOT).strip().split("[\\s,]+");
	}
}
