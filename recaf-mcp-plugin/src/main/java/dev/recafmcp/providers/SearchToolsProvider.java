package dev.recafmcp.providers;

import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import software.coley.recaf.services.workspace.WorkspaceManager;

import java.util.List;
import java.util.Map;

/**
 * Provider for the search-tools meta-tool, allowing dynamic discovery of tools.
 */
public class SearchToolsProvider extends AbstractToolProvider {
	/** Parameter descriptions are included only when at most this many tools match. */
	private static final int MAX_DETAILED = 5;

	private final ToolRegistry registry;

	public SearchToolsProvider(McpSyncServer server, WorkspaceManager workspaceManager, ToolRegistry registry) {
		super(server, workspaceManager);
		this.registry = registry;
	}

	@Override
	public void registerTools() {
		Tool tool = Tool.builder()
				.name("search-tools")
				.description("Find Recaf tools and their parameters by keyword, then run them with call-tools. " +
						"An empty query lists the signatures of all tools.")
				.inputSchema(createSchema(
						Map.of("query", stringParam(
								"Space-separated terms matched against name and description, e.g. 'rename method'"
						)),
						List.of()
				))
				.build();

		registerTool(tool, (exchange, args) -> {
			String query = getOptionalString(args, "query", "");
			List<ToolRegistry.ToolEntry> matches = registry.search(query);
			if (matches.isEmpty()) {
				matches = registry.searchAny(query);
			}
			if (matches.isEmpty()) {
				return createTextResult("No tools found matching: \"" + query + "\". " +
						"Try broader terms or an empty query to list all tools.");
			}

			boolean listing = query.isBlank();
			boolean detailed = matches.size() <= MAX_DETAILED;
			StringBuilder sb = new StringBuilder("Parameters are strings unless typed, '?' marks optional ones.\n");
			String currentCategory = null;
			for (ToolRegistry.ToolEntry entry : matches) {
				if (!entry.category().equals(currentCategory)) {
					currentCategory = entry.category();
					sb.append("## ").append(currentCategory).append('\n');
				}
				sb.append(entry.signature());
				if (!listing) {
					sb.append(": ").append(entry.description());
				}
				sb.append('\n');
				if (!listing && detailed) {
					entry.parameters().forEach((name, schema) ->
							sb.append("  ").append(name).append(": ").append(schema.get("description")).append('\n'));
				}
			}
			return createTextResult(sb.toString().stripTrailing());
		});
	}
}
