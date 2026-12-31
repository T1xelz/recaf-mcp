package dev.recafmcp;

import dev.recafmcp.cache.*;
import dev.recafmcp.providers.*;
import dev.recafmcp.server.JsonResponseSerializer;
import dev.recafmcp.server.McpServerManager;
import dev.recafmcp.server.ResponseSerializer;
import dev.recafmcp.server.ToonResponseSerializer;
import dev.recafmcp.ssvm.SsvmManager;
import io.modelcontextprotocol.server.McpSyncServer;
import org.slf4j.Logger;
import software.coley.recaf.analytics.logging.Logging;
import software.coley.recaf.services.callgraph.CallGraphService;
import software.coley.recaf.services.decompile.DecompilerManager;
import software.coley.recaf.services.inheritance.InheritanceGraphService;
import software.coley.recaf.services.comment.CommentManager;
import software.coley.recaf.services.compile.JavacCompiler;
import software.coley.recaf.services.mapping.aggregate.AggregateMappingManager;
import software.coley.recaf.services.mapping.format.MappingFormatManager;
import software.coley.recaf.services.mapping.MappingApplierService;
import software.coley.recaf.services.assembler.AssemblerPipelineManager;
import software.coley.recaf.services.phantom.PhantomGenerator;
import software.coley.recaf.services.search.SearchService;
import software.coley.recaf.services.transform.TransformationApplierService;
import software.coley.recaf.services.transform.TransformationManager;
import software.coley.recaf.services.workspace.WorkspaceManager;
import software.coley.recaf.services.workspace.io.ResourceImporter;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * The MCP server with all tools. Loaded from the nested runtime JAR by {@link RecafMcpPlugin}.
 */
public class McpRuntime implements PluginRuntime {
	private static final Logger logger = Logging.get(McpRuntime.class);

	private final WorkspaceManager workspaceManager;
	private final DecompilerManager decompilerManager;
	private final SearchService searchService;
	private final CallGraphService callGraphService;
	private final InheritanceGraphService inheritanceGraphService;
	private final MappingApplierService mappingApplier;
	private final AggregateMappingManager mappingManager;
	private final MappingFormatManager mappingFormatManager;
	private final ResourceImporter resourceImporter;
	private final JavacCompiler javacCompiler;
	private final PhantomGenerator phantomGenerator;
	private final AssemblerPipelineManager assemblerPipelineManager;
	private final CommentManager commentManager;
	private final TransformationManager transformationManager;
	private final TransformationApplierService transformationApplierService;
	private McpServerManager serverManager;

	public McpRuntime(RecafServices services) {
		this.workspaceManager = services.workspaceManager();
		this.decompilerManager = services.decompilerManager();
		this.searchService = services.searchService();
		this.callGraphService = services.callGraphService();
		this.inheritanceGraphService = services.inheritanceGraphService();
		this.mappingApplier = services.mappingApplier();
		this.mappingManager = services.mappingManager();
		this.mappingFormatManager = services.mappingFormatManager();
		this.resourceImporter = services.resourceImporter();
		this.javacCompiler = services.javacCompiler();
		this.phantomGenerator = services.phantomGenerator();
		this.assemblerPipelineManager = services.assemblerPipelineManager();
		this.commentManager = services.commentManager();
		this.transformationManager = services.transformationManager();
		this.transformationApplierService = services.transformationApplierService();
	}

	@Override
	public void start() {
		// MCP SDK uses ServiceLoader internally. Recaf's plugin classloader is not the
		// thread context classloader, so ServiceLoader won't find our shaded service
		// entries unless we temporarily set it.
		ClassLoader originalCl = Thread.currentThread().getContextClassLoader();
		try {
			Thread.currentThread().setContextClassLoader(getClass().getClassLoader());

			serverManager = new McpServerManager();
			McpSyncServer mcp = serverManager.start(McpServerManager.resolveHost(), McpServerManager.resolvePort());
			ToolRegistry toolRegistry = new ToolRegistry();

			// Resolve response format: -Drecaf.mcp.format=toon to enable TOON serialization
			ResponseSerializer serializer = resolveResponseSerializer();
			logger.info("Using response format: {}", serializer.formatName());
			registerProviders(mcp, toolRegistry, serializer);

			logger.info("Recaf MCP Server plugin enabled, {} tools", toolRegistry.size());
		} catch (Exception e) {
			stop();
			throw new IllegalStateException("Failed to start MCP server", e);
		} finally {
			Thread.currentThread().setContextClassLoader(originalCl);
		}
	}

	@Override
	public void stop() {
		if (serverManager != null) {
			serverManager.stop();
			serverManager = null;
		}
	}

	/**
	 * Resolves the response serializer from the {@code recaf.mcp.format} system property.
	 * Supported values: "json" (default), "toon".
	 *
	 * @return The configured {@link ResponseSerializer}.
	 */
	private static ResponseSerializer resolveResponseSerializer() {
		String format = System.getProperty("recaf.mcp.format", "toon");
		if ("json".equalsIgnoreCase(format)) {
			return new JsonResponseSerializer();
		}
		return new ToonResponseSerializer();
	}

	/**
	 * Registers every tool. Only the discovery, batch and scripting tools are listed over MCP, which keeps
	 * the client's context small. The rest are reachable through {@code call-tools}, or listed too with
	 * {@code -Drecaf.mcp.tools=all}.
	 */
	void registerProviders(McpSyncServer mcp, ToolRegistry registry, ResponseSerializer serializer) {
		boolean exposeAll = "all".equalsIgnoreCase(System.getProperty("recaf.mcp.tools", "gateway"));
		WorkspaceRevisionTracker revisions = new WorkspaceRevisionTracker();
		CacheConfig cacheConfig = CacheConfig.fromSystemProperties();
		DecompileCache decompileCache = new DecompileCache(cacheConfig);
		SearchQueryCache searchCache = new SearchQueryCache(cacheConfig);
		InstructionAnalysisCache instructionCache = new InstructionAnalysisCache(cacheConfig);
		ClassInventoryCache inventoryCache = new ClassInventoryCache(cacheConfig);
		new WorkspaceChangeWatcher(workspaceManager, revisions).install();

		// SsvmManager is lazy: bootstrap (~2-10s, requires JDK 11-17 boot classes) only happens on first use.
		SsvmManager ssvmManager = null;
		try {
			ssvmManager = new SsvmManager(workspaceManager, findCompatibleJdk());
		} catch (RuntimeException e) {
			logger.warn("Failed to construct SsvmManager; VM tools and the vmService binding will be unavailable", e);
		}

		List<AbstractToolProvider> listed = List.of(
				new SearchToolsProvider(mcp, workspaceManager, registry),
				new GatewayToolProvider(mcp, workspaceManager, registry),
				new GroovyScriptingProvider(mcp, workspaceManager, decompilerManager, searchService,
						callGraphService, inheritanceGraphService, ssvmManager)
		);
		List<AbstractToolProvider> gatewayOnly = new ArrayList<>(List.of(
				new WorkspaceToolProvider(mcp, workspaceManager, resourceImporter, mappingManager, revisions),
				new NavigationToolProvider(mcp, workspaceManager, inventoryCache, revisions),
				new DecompilerToolProvider(mcp, workspaceManager, decompilerManager, decompileCache, revisions),
				new SearchToolProvider(mcp, workspaceManager, searchService, decompilerManager,
						decompileCache, instructionCache, searchCache, revisions),
				new XRefToolProvider(mcp, workspaceManager, searchService, instructionCache, searchCache, revisions),
				new CallGraphToolProvider(mcp, workspaceManager, callGraphService),
				new InheritanceToolProvider(mcp, workspaceManager, inheritanceGraphService),
				new MappingToolProvider(mcp, workspaceManager, mappingApplier, inheritanceGraphService,
						mappingManager, mappingFormatManager, revisions),
				new CommentToolProvider(mcp, workspaceManager, commentManager),
				new CompilerToolProvider(mcp, workspaceManager, javacCompiler, phantomGenerator, revisions),
				new AssemblerToolProvider(mcp, workspaceManager, assemblerPipelineManager, revisions),
				new TransformToolProvider(mcp, workspaceManager, transformationManager, transformationApplierService, revisions)
		));
		if (ssvmManager != null) {
			gatewayOnly.add(new SsvmExecutionProvider(mcp, workspaceManager, ssvmManager));
		}

		listed.forEach(provider -> register(provider, registry, serializer, true));
		gatewayOnly.forEach(provider -> register(provider, registry, serializer, exposeAll));
	}

	private static void register(AbstractToolProvider provider, ToolRegistry registry,
	                             ResponseSerializer serializer, boolean exposed) {
		provider.setResponseSerializer(serializer);
		provider.setToolRegistry(registry);
		provider.setExposed(exposed);
		provider.registerTools();
	}

	/**
	 * Find a JDK 11-17 installation for SSVM boot classes.
	 * <p>
	 * SSVM requires JDK 11-17 class layouts (Thread.priority field, etc.) which are absent
	 * in JDK 19+ (Project Loom restructured Thread). This method auto-detects a compatible JDK.
	 * <p>
	 * Search order:
	 * <ol>
	 *     <li>{@code SSVM_BOOT_JDK} environment variable</li>
	 *     <li>{@code ssvm.boot.jdk} system property</li>
	 *     <li>Running JVM if version is 11-18</li>
	 *     <li>Well-known JDK paths for Linux/macOS/Windows</li>
	 * </ol>
	 *
	 * @return Path to a compatible JDK, or {@code null} if the running JVM is compatible.
	 */
	private static String findCompatibleJdk() {
		// Check explicit configuration
		String explicit = System.getenv("SSVM_BOOT_JDK");
		if (explicit == null) {
			explicit = System.getProperty("ssvm.boot.jdk");
		}
		if (explicit != null) {
			logger.info("Using configured SSVM boot JDK: {}", explicit);
			return explicit;
		}

		// Check if running JVM is compatible (JDK 11-18)
		int version = Runtime.version().feature();
		if (version >= 11 && version <= 18) {
			logger.debug("Running JVM (JDK {}) is compatible with SSVM, no boot JDK override needed", version);
			return null;
		}

		logger.info("Running JVM is JDK {} (SSVM needs 11-17 boot classes), searching for compatible JDK...", version);

		// Search well-known paths
		List<String> candidates = new ArrayList<>(windowsJdks());
		candidates.addAll(List.of(
				// Linux (Debian/Ubuntu)
				"/usr/lib/jvm/java-17-openjdk-amd64",
				"/usr/lib/jvm/java-11-openjdk-amd64",
				// Linux (RHEL/Fedora)
				"/usr/lib/jvm/java-17-openjdk",
				"/usr/lib/jvm/java-11-openjdk",
				// Linux (generic)
				"/usr/lib/jvm/java-17",
				"/usr/lib/jvm/java-11",
				// macOS (Homebrew)
				"/opt/homebrew/opt/openjdk@17/libexec",
				"/opt/homebrew/opt/openjdk@11/libexec",
				"/usr/local/opt/openjdk@17/libexec",
				"/usr/local/opt/openjdk@11/libexec",
				// macOS (Temurin via sdkman/jabba)
				System.getProperty("user.home") + "/.sdkman/candidates/java/17-tem",
				System.getProperty("user.home") + "/.sdkman/candidates/java/11-tem"
		));

		for (String candidate : candidates) {
			java.io.File jrtFs = new java.io.File(candidate, "lib/jrt-fs.jar");
			if (jrtFs.exists()) {
				logger.info("Found compatible JDK for SSVM boot classes: {}", candidate);
				return candidate;
			}
		}

		logger.warn("No compatible JDK 11-17 found for SSVM boot classes. " +
				"Set SSVM_BOOT_JDK environment variable to a JDK 11-17 installation path. " +
				"VM tools will fail until this is resolved.");
		return null;
	}

	/**
	 * @return JDK 17 and 11 directories installed by the common Windows vendors, 17 first.
	 */
	private static List<String> windowsJdks() {
		String programFiles = System.getenv("ProgramFiles");
		if (programFiles == null) {
			return List.of();
		}
		List<String> found = new ArrayList<>();
		for (String version : new String[]{"17", "11"}) {
			for (String vendor : new String[]{"Eclipse Adoptium", "Java", "Microsoft", "Zulu", "Amazon Corretto", "BellSoft"}) {
				File[] homes = new File(programFiles, vendor).listFiles(dir ->
						dir.isDirectory() && dir.getName().matches("(?i)(jdk|zulu|libericajdk)-?" + version + "(\\D.*)?"));
				if (homes != null) {
					for (File home : homes) {
						found.add(home.getAbsolutePath());
					}
				}
			}
		}
		return found;
	}
}
