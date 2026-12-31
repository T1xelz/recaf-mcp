package dev.recafmcp;

import jakarta.enterprise.context.Dependent;
import jakarta.inject.Inject;
import org.slf4j.Logger;
import software.coley.recaf.analytics.logging.Logging;
import software.coley.recaf.plugin.Plugin;
import software.coley.recaf.plugin.PluginInformation;
import software.coley.recaf.services.assembler.AssemblerPipelineManager;
import software.coley.recaf.services.callgraph.CallGraphService;
import software.coley.recaf.services.comment.CommentManager;
import software.coley.recaf.services.compile.JavacCompiler;
import software.coley.recaf.services.decompile.DecompilerManager;
import software.coley.recaf.services.file.RecafDirectoriesConfig;
import software.coley.recaf.services.inheritance.InheritanceGraphService;
import software.coley.recaf.services.mapping.MappingApplierService;
import software.coley.recaf.services.mapping.aggregate.AggregateMappingManager;
import software.coley.recaf.services.mapping.format.MappingFormatManager;
import software.coley.recaf.services.phantom.PhantomGenerator;
import software.coley.recaf.services.search.SearchService;
import software.coley.recaf.services.transform.TransformationApplierService;
import software.coley.recaf.services.transform.TransformationManager;
import software.coley.recaf.services.workspace.WorkspaceManager;
import software.coley.recaf.services.workspace.io.ResourceImporter;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.zip.CRC32;

/**
 * Starts the MCP server from a JAR nested inside the plugin.
 * <p>
 * Recaf loads every class of a plugin JAR up front and hands it to its CDI container. With the server's
 * libraries that is 18 000 classes, some of which cannot load because they need absent optional
 * dependencies, and one such class makes Recaf reject the plugin. So the plugin JAR holds only this small
 * bootstrap, and the rest is loaded on demand by a separate class loader.
 */
@Dependent
@PluginInformation(id = BuildConfig.PLUGIN_ID, version = BuildConfig.PLUGIN_VERSION,
		name = BuildConfig.PLUGIN_NAME, description = BuildConfig.PLUGIN_DESC)
public class RecafMcpPlugin implements Plugin {
	private static final Logger logger = Logging.get(RecafMcpPlugin.class);
	private static final String RUNTIME_RESOURCE = "recaf-mcp-runtime.bin";
	private static final String RUNTIME_CLASS = "dev.recafmcp.McpRuntime";
	private static final String FILE_PREFIX = "recaf-mcp-runtime-";

	private final RecafDirectoriesConfig directories;
	private final RecafServices services;
	private URLClassLoader runtimeLoader;
	private PluginRuntime runtime;

	@Inject
	public RecafMcpPlugin(RecafDirectoriesConfig directories,
	                      WorkspaceManager workspaceManager,
	                      DecompilerManager decompilerManager,
	                      SearchService searchService,
	                      CallGraphService callGraphService,
	                      InheritanceGraphService inheritanceGraphService,
	                      MappingApplierService mappingApplier,
	                      AggregateMappingManager mappingManager,
	                      MappingFormatManager mappingFormatManager,
	                      ResourceImporter resourceImporter,
	                      JavacCompiler javacCompiler,
	                      PhantomGenerator phantomGenerator,
	                      AssemblerPipelineManager assemblerPipelineManager,
	                      CommentManager commentManager,
	                      TransformationManager transformationManager,
	                      TransformationApplierService transformationApplierService) {
		this.directories = directories;
		this.services = new RecafServices(workspaceManager, decompilerManager, searchService, callGraphService, inheritanceGraphService, mappingApplier, mappingManager, mappingFormatManager, resourceImporter, javacCompiler, phantomGenerator, assemblerPipelineManager, commentManager, transformationManager, transformationApplierService);
	}

	@Override
	public void onEnable() {
		try {
			URL jar = extractRuntime().toUri().toURL();
			runtimeLoader = new URLClassLoader("recaf-mcp", new URL[]{jar}, getClass().getClassLoader());
			runtime = (PluginRuntime) runtimeLoader.loadClass(RUNTIME_CLASS)
					.getConstructor(RecafServices.class).newInstance(services);
			runtime.start();
		} catch (Exception | LinkageError e) {
			logger.error("Failed to start the Recaf MCP server", e);
			onDisable();
		}
	}

	@Override
	public void onDisable() {
		if (runtime != null) {
			runtime.stop();
			runtime = null;
		}
		if (runtimeLoader != null) {
			try {
				runtimeLoader.close();
			} catch (IOException e) {
				logger.warn("Failed to close the runtime class loader", e);
			}
			runtimeLoader = null;
		}
	}

	/**
	 * Writes the nested JAR into Recaf's temp directory unless an identical copy is already there.
	 */
	private Path extractRuntime() throws IOException {
		byte[] content;
		try (InputStream in = getClass().getClassLoader().getResourceAsStream(RUNTIME_RESOURCE)) {
			if (in == null) {
				throw new IOException("Missing " + RUNTIME_RESOURCE + " in the plugin JAR");
			}
			content = in.readAllBytes();
		}
		CRC32 crc = new CRC32();
		crc.update(content);
		Path directory = Files.createDirectories(directories.getTempDirectory());
		Path target = directory.resolve(FILE_PREFIX + HexFormat.of().toHexDigits((int) crc.getValue()) + ".jar");
		if (!Files.exists(target) || !Arrays.equals(Files.readAllBytes(target), content)) {
			Files.write(target, content);
		}
		try (DirectoryStream<Path> old = Files.newDirectoryStream(directory, FILE_PREFIX + "*.jar")) {
			for (Path path : old) {
				if (!path.equals(target)) {
					try {
						Files.delete(path);
					} catch (IOException e) {
						logger.debug("Outdated runtime {} is still in use", path);
					}
				}
			}
		}
		return target;
	}
}
