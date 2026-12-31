package dev.recafmcp;

import software.coley.recaf.services.assembler.AssemblerPipelineManager;
import software.coley.recaf.services.callgraph.CallGraphService;
import software.coley.recaf.services.comment.CommentManager;
import software.coley.recaf.services.compile.JavacCompiler;
import software.coley.recaf.services.decompile.DecompilerManager;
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

/**
 * Recaf services handed from the plugin class to the isolated {@link PluginRuntime}.
 */
public record RecafServices(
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
		TransformationApplierService transformationApplierService
) {
}
