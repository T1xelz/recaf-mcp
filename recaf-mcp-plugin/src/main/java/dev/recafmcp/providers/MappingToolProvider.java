package dev.recafmcp.providers;

import dev.recafmcp.cache.WorkspaceRevisionTracker;
import dev.recafmcp.util.ClassResolver;
import dev.recafmcp.util.ErrorHelper;
import dev.recafmcp.util.SafeRemapper;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.LocalVariableNode;
import org.slf4j.Logger;
import software.coley.recaf.analytics.logging.Logging;
import software.coley.recaf.info.ClassInfo;
import software.coley.recaf.info.JvmClassInfo;
import software.coley.recaf.path.ClassPathNode;
import software.coley.recaf.services.inheritance.InheritanceGraphService;
import software.coley.recaf.services.mapping.IntermediateMappings;
import software.coley.recaf.services.mapping.MappingApplierService;
import software.coley.recaf.services.mapping.Mappings;
import software.coley.recaf.services.mapping.aggregate.AggregateMappingManager;
import software.coley.recaf.services.mapping.aggregate.AggregatedMappings;
import software.coley.recaf.services.mapping.format.InvalidMappingException;
import software.coley.recaf.services.mapping.format.MappingFileFormat;
import software.coley.recaf.services.mapping.format.MappingFormatManager;
import software.coley.recaf.services.workspace.WorkspaceManager;
import software.coley.recaf.workspace.model.Workspace;

import java.util.HashSet;
import software.coley.recaf.info.member.ClassMember;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * MCP tool provider for mapping and renaming operations.
 * <p>
 * Provides tools for renaming classes, methods, and fields via Recaf's
 * mapping API, as well as stub tools for mapping file import/export and
 * format listing.
 */
public class MappingToolProvider extends AbstractToolProvider {
	private static final Logger logger = Logging.get(MappingToolProvider.class);

	private final MappingApplierService mappingApplierService;
	private final InheritanceGraphService inheritanceGraphService;
	private final AggregateMappingManager aggregateMappingManager;
	private final MappingFormatManager mappingFormatManager;
	private final WorkspaceRevisionTracker revisionTracker;

	public MappingToolProvider(McpSyncServer server,
	                           WorkspaceManager workspaceManager,
	                           MappingApplierService mappingApplierService,
	                           InheritanceGraphService inheritanceGraphService,
	                           AggregateMappingManager aggregateMappingManager,
	                           MappingFormatManager mappingFormatManager,
	                           WorkspaceRevisionTracker revisionTracker) {
		super(server, workspaceManager);
		this.mappingApplierService = mappingApplierService;
		this.inheritanceGraphService = inheritanceGraphService;
		this.aggregateMappingManager = aggregateMappingManager;
		this.mappingFormatManager = mappingFormatManager;
		this.revisionTracker = revisionTracker;
	}

	@Override
	public void registerTools() {
		registerRenameClass();
		registerRenameMethod();
		registerRenameField();
		registerRenameVariable();
		registerRenameBatch();
		registerMappingApply();
		registerMappingExport();
		registerMappingListFormats();
	}

	// ---- rename-class ----

	private void registerRenameClass() {
		Tool tool = Tool.builder()
				.name("rename-class")
				.description("Rename a class by applying a mapping. The old name and new name should be in internal format (e.g. 'com/example/OldName' -> 'com/example/NewName').")
				.inputSchema(createSchema(
						Map.of(
								"oldName", stringParam("Fully qualified original class name (dot or slash notation)"),
								"newName", stringParam("Fully qualified new class name (dot or slash notation)")
						),
						List.of("oldName", "newName")
				))
				.build();
		registerTool(tool, (exchange, args) -> {
			String oldName = getString(args, "oldName");
			String newName = getString(args, "newName");
			Workspace workspace = requireWorkspace();

			String normalizedOld = ClassResolver.normalizeClassName(oldName);
			String normalizedNew = ClassResolver.normalizeClassName(newName);

			// Verify the source class exists
			ClassPathNode pathNode = ClassResolver.resolveClass(workspace, normalizedOld);
			if (pathNode == null) {
				return createErrorResult(ErrorHelper.classNotFound(normalizedOld, workspace));
			}

			// Use the actual resolved name in case the user provided a simple name
			String resolvedOldName = pathNode.getValue().getName();

			IntermediateMappings mappings = new IntermediateMappings();
			mappings.addClass(resolvedOldName, normalizedNew);

			SafeRemapper.apply(mappingApplierService, inheritanceGraphService, workspace, mappings);
			markWorkspaceMutated(workspace);

			LinkedHashMap<String, Object> result = new LinkedHashMap<>();
			result.put("status", "renamed");
			result.put("oldName", resolvedOldName);
			result.put("newName", normalizedNew);
			return createJsonResult(result);
		});
	}

	// ---- rename-method ----

	private void registerRenameMethod() {
		Tool tool = Tool.builder()
				.name("rename-method")
				.description("Rename a method by applying a mapping. Requires the owning class name, method name, and JVM method descriptor.")
				.inputSchema(createSchema(
						Map.of(
								"className", stringParam("Fully qualified class name containing the method (dot or slash notation)"),
								"methodName", stringParam("Current name of the method"),
								"methodDescriptor", stringParam("JVM method descriptor (e.g. '(Ljava/lang/String;)V')"),
								"newName", stringParam("New name for the method")
						),
						List.of("className", "methodName", "methodDescriptor", "newName")
				))
				.build();
		registerTool(tool, (exchange, args) -> {
			String className = getString(args, "className");
			String methodName = getString(args, "methodName");
			String methodDescriptor = getString(args, "methodDescriptor");
			String newName = getString(args, "newName");
			Workspace workspace = requireWorkspace();

			String normalizedClass = ClassResolver.normalizeClassName(className);

			// Verify the class exists
			ClassPathNode pathNode = ClassResolver.resolveClass(workspace, normalizedClass);
			if (pathNode == null) {
				return createErrorResult(ErrorHelper.classNotFound(normalizedClass, workspace));
			}

			String resolvedClassName = pathNode.getValue().getName();

			if (pathNode.getValue().getDeclaredMethod(methodName, methodDescriptor) == null) {
				return createErrorResult("Method '" + methodName + "' with descriptor '" + methodDescriptor +
						"' not found in class '" + resolvedClassName + "'.");
			}

			IntermediateMappings mappings = new IntermediateMappings();
			mappings.addMethod(resolvedClassName, methodDescriptor, methodName, newName);

			SafeRemapper.apply(mappingApplierService, inheritanceGraphService, workspace, mappings);
			markWorkspaceMutated(workspace);

			LinkedHashMap<String, Object> result = new LinkedHashMap<>();
			result.put("status", "renamed");
			result.put("className", resolvedClassName);
			result.put("oldMethodName", methodName);
			result.put("methodDescriptor", methodDescriptor);
			result.put("newMethodName", newName);
			return createJsonResult(result);
		});
	}

	// ---- rename-field ----

	private void registerRenameField() {
		Tool tool = Tool.builder()
				.name("rename-field")
				.description("Rename a field by applying a mapping. Requires the owning class name, field name, and JVM field descriptor.")
				.inputSchema(createSchema(
						Map.of(
								"className", stringParam("Fully qualified class name containing the field (dot or slash notation)"),
								"fieldName", stringParam("Current name of the field"),
								"fieldDescriptor", stringParam("JVM field descriptor (e.g. 'Ljava/lang/String;' or 'I')"),
								"newName", stringParam("New name for the field")
						),
						List.of("className", "fieldName", "fieldDescriptor", "newName")
				))
				.build();
		registerTool(tool, (exchange, args) -> {
			String className = getString(args, "className");
			String fieldName = getString(args, "fieldName");
			String fieldDescriptor = getString(args, "fieldDescriptor");
			String newName = getString(args, "newName");
			Workspace workspace = requireWorkspace();

			String normalizedClass = ClassResolver.normalizeClassName(className);

			// Verify the class exists
			ClassPathNode pathNode = ClassResolver.resolveClass(workspace, normalizedClass);
			if (pathNode == null) {
				return createErrorResult(ErrorHelper.classNotFound(normalizedClass, workspace));
			}

			String resolvedClassName = pathNode.getValue().getName();

			if (pathNode.getValue().getDeclaredField(fieldName, fieldDescriptor) == null) {
				return createErrorResult("Field '" + fieldName + "' with descriptor '" + fieldDescriptor +
						"' not found in class '" + resolvedClassName + "'.");
			}

			IntermediateMappings mappings = new IntermediateMappings();
			mappings.addField(resolvedClassName, fieldDescriptor, fieldName, newName);

			SafeRemapper.apply(mappingApplierService, inheritanceGraphService, workspace, mappings);
			markWorkspaceMutated(workspace);

			LinkedHashMap<String, Object> result = new LinkedHashMap<>();
			result.put("status", "renamed");
			result.put("className", resolvedClassName);
			result.put("oldFieldName", fieldName);
			result.put("fieldDescriptor", fieldDescriptor);
			result.put("newFieldName", newName);
			return createJsonResult(result);
		});
	}

	// ---- rename-variable ----

	private void registerRenameVariable() {
		Tool tool = Tool.builder()
				.name("rename-variable")
				.description("Rename a local variable in a method. Uses Recaf's mapping API to apply " +
						"variable-level renaming via the mapping applier service.")
				.inputSchema(createSchema(
						Map.of(
								"className", stringParam("Fully qualified class name containing the method (dot or slash notation)"),
								"methodName", stringParam("Name of the method containing the variable"),
								"methodDescriptor", stringParam("JVM method descriptor of the method (e.g. '(Ljava/lang/String;)V')"),
								"oldName", stringParam("Current name of the local variable"),
								"newName", stringParam("New name for the local variable")
						),
						List.of("className", "methodName", "methodDescriptor", "oldName", "newName")
				))
				.build();
		registerTool(tool, (exchange, args) -> {
			Workspace workspace = requireWorkspace();
			IntermediateMappings mappings = new IntermediateMappings();
			addRename(workspace, mappings, Map.of(
					"type", "variable",
					"className", getString(args, "className"),
					"name", getString(args, "methodName"),
					"descriptor", getString(args, "methodDescriptor"),
					"variable", getString(args, "oldName"),
					"newName", getString(args, "newName")
			), new HashSet<>(), new HashSet<>());
			SafeRemapper.apply(mappingApplierService, inheritanceGraphService, workspace, mappings);
			markWorkspaceMutated(workspace);
			return createTextResult("Renamed variable " + getString(args, "oldName") + " to " + getString(args, "newName"));
		});
	}

	// ---- rename-batch ----

	private void registerRenameBatch() {
		Tool tool = Tool.builder()
				.name("rename-batch")
				.description("Rename many classes, methods, fields and variables in one pass, much faster than single renames. " +
						"Every entry refers to names as they are before the batch, even when its class is renamed too. " +
						"For a record component rename both its field and its accessor method. " +
						"All entries are validated first and nothing is applied if any is invalid.")
				.inputSchema(createSchema(
						Map.of("renames", objectArrayParam(
								"Items {type, className, name?, descriptor?, newName, variable?}. type is class, method, field or " +
										"variable. className is the class itself or the owner. name and descriptor identify the member " +
										"(for a variable, its method); descriptor may be omitted if the name is not overloaded. " +
										"variable is the current variable name. A class newName without a package keeps the package.",
								Map.of(
										"type", stringEnumParam("Kind", List.of("class", "method", "field", "variable")),
										"className", stringParam("Class or owner"),
										"name", stringParam("Member name"),
										"descriptor", stringParam("Member descriptor"),
										"variable", stringParam("Variable name"),
										"newName", stringParam("New name")
								),
								List.of("type", "className", "newName"))),
						List.of("renames")
				))
				.build();
		registerTool(tool, (exchange, args) -> {
			Workspace workspace = requireWorkspace();
			if (!(args.get("renames") instanceof List<?> renames) || renames.isEmpty()) {
				throw new IllegalArgumentException("'renames' must be a non-empty array");
			}

			IntermediateMappings mappings = new IntermediateMappings();
			List<String> problems = new ArrayList<>();
			Set<String> sources = new HashSet<>();
			Set<String> targets = new HashSet<>();
			for (int i = 0; i < renames.size(); i++) {
				try {
					if (!(renames.get(i) instanceof Map<?, ?> raw)) {
						throw new IllegalArgumentException("must be an object");
					}
					Map<String, Object> rename = new LinkedHashMap<>();
					raw.forEach((key, value) -> rename.put(String.valueOf(key), value));
					addRename(workspace, mappings, rename, sources, targets);
				} catch (IllegalArgumentException e) {
					problems.add("renames[" + i + "]: " + e.getMessage().strip());
				}
			}
			if (!problems.isEmpty()) {
				return createErrorResult("Nothing was renamed, " + problems.size() + " invalid:\n" + String.join("\n", problems));
			}

			SafeRemapper.apply(mappingApplierService, inheritanceGraphService, workspace, mappings);
			markWorkspaceMutated(workspace);
			return createTextResult("Renamed " + mappings.getClasses().size() + " classes, " +
					countMethodMappings(mappings) + " methods, " + countFieldMappings(mappings) + " fields, " +
					countVariableMappings(mappings) + " variables");
		});
	}

	private static void addRename(Workspace workspace, IntermediateMappings mappings, Map<String, Object> rename,
	                              Set<String> sources, Set<String> targets) {
		String type = getString(rename, "type");
		String className = getString(rename, "className");
		String newName = getString(rename, "newName").strip();
		ClassPathNode path = ClassResolver.resolveClass(workspace, className);
		if (path == null) {
			throw new IllegalArgumentException(ErrorHelper.classNotFound(className, workspace));
		}
		if (newName.isEmpty()) {
			throw new IllegalArgumentException("newName is empty");
		}
		ClassInfo owner = path.getValue();
		String ownerName = owner.getName();
		String source;
		String target;
		switch (type) {
			case "class" -> {
				String newClass = ClassResolver.normalizeClassName(newName);
				if (newClass.indexOf('/') < 0 && ownerName.indexOf('/') >= 0) {
					newClass = ownerName.substring(0, ownerName.lastIndexOf('/') + 1) + newClass;
				}
				if (!newClass.equals(ownerName) && workspace.findClass(newClass) != null) {
					throw new IllegalArgumentException("class '" + newClass + "' already exists");
				}
				source = "class " + ownerName;
				target = "class " + newClass;
				mappings.addClass(ownerName, newClass);
			}
			case "method" -> {
				ClassMember method = findMember(owner, owner.getMethods(), rename);
				if (owner.getDeclaredMethod(newName, method.getDescriptor()) != null) {
					throw new IllegalArgumentException("method '" + newName + method.getDescriptor() + "' already exists");
				}
				source = "method " + ownerName + "." + method.getName() + method.getDescriptor();
				target = "method " + ownerName + "." + newName + method.getDescriptor();
				mappings.addMethod(ownerName, method.getDescriptor(), method.getName(), newName);
			}
			case "field" -> {
				ClassMember field = findMember(owner, owner.getFields(), rename);
				if (owner.getDeclaredField(newName, field.getDescriptor()) != null) {
					throw new IllegalArgumentException("field '" + newName + "' already exists");
				}
				source = "field " + ownerName + "." + field.getName() + " " + field.getDescriptor();
				target = "field " + ownerName + "." + newName + " " + field.getDescriptor();
				mappings.addField(ownerName, field.getDescriptor(), field.getName(), newName);
			}
			case "variable" -> {
				ClassMember method = findMember(owner, owner.getMethods(), rename);
				String variableName = getString(rename, "variable");
				List<LocalVariableNode> variables = readVariables(owner, method);
				List<LocalVariableNode> matches = variables.stream().filter(v -> v.name.equals(variableName)).toList();
				if (matches.isEmpty()) {
					throw new IllegalArgumentException("variable '" + variableName + "' not found. Available: " +
							(variables.isEmpty() ? "none, the class has no debug info"
									: variables.stream().map(v -> v.name).distinct().toList()));
				}
				if (variables.stream().anyMatch(v -> v.name.equals(newName))) {
					throw new IllegalArgumentException("variable '" + newName + "' already exists");
				}
				String scope = "variable " + ownerName + "." + method.getName() + method.getDescriptor() + " ";
				source = scope + variableName;
				target = scope + newName;
				// One name may cover several scopes, each with its own slot
				for (LocalVariableNode variable : matches) {
					mappings.addVariable(ownerName, method.getName(), method.getDescriptor(),
							variable.desc, variableName, variable.index, newName);
				}
			}
			default -> throw new IllegalArgumentException("unknown type '" + type + "'");
		}
		if (!sources.add(source)) {
			throw new IllegalArgumentException(source + " is renamed twice");
		}
		if (!targets.add(target)) {
			throw new IllegalArgumentException("two entries produce " + target);
		}
	}

	private static ClassMember findMember(ClassInfo owner, List<? extends ClassMember> members, Map<String, Object> rename) {
		String name = getString(rename, "name");
		String descriptor = getOptionalString(rename, "descriptor", null);
		List<? extends ClassMember> named = members.stream().filter(m -> m.getName().equals(name)).toList();
		List<? extends ClassMember> matches = named.stream()
				.filter(m -> descriptor == null || m.getDescriptor().equals(descriptor)).toList();
		if (matches.size() == 1) {
			return matches.getFirst();
		}
		List<String> descriptors = named.stream().map(ClassMember::getDescriptor).toList();
		throw new IllegalArgumentException("'" + name + "' in '" + owner.getName() + "' " +
				(matches.isEmpty() ? "not found" : "is ambiguous") +
				(descriptors.isEmpty() ? "" : ", existing descriptors: " + descriptors));
	}

	/**
	 * Read from bytecode because Recaf's class model leaves out debug info.
	 */
	private static List<LocalVariableNode> readVariables(ClassInfo owner, ClassMember method) {
		if (!owner.isJvmClass()) {
			throw new IllegalArgumentException("'" + owner.getName() + "' is not a JVM class");
		}
		ClassNode node = new ClassNode();
		new ClassReader(owner.asJvmClass().getBytecode()).accept(node, ClassReader.SKIP_FRAMES);
		return node.methods.stream()
				.filter(m -> m.name.equals(method.getName()) && m.desc.equals(method.getDescriptor()))
				.filter(m -> m.localVariables != null)
				.flatMap(m -> m.localVariables.stream())
				.toList();
	}

	// ---- mapping-apply ----

	private void registerMappingApply() {
		Tool tool = Tool.builder()
				.name("mapping-apply")
				.description("Parse and apply mapping text to the current workspace. Supports various formats " +
						"(use 'mapping-list-formats' to see available formats). The mapping text is parsed " +
						"according to the specified format and applied to all classes in the primary resource.")
				.inputSchema(createSchema(
						Map.of(
								"format", stringParam("Mapping format name (e.g. 'SRG', 'ProGuard', 'Enigma', 'Tiny-v1', 'Tiny-v2'). " +
										"Use 'mapping-list-formats' to see available formats."),
								"content", stringParam("The mapping file content as text")
						),
						List.of("format", "content")
				))
				.build();
		registerTool(tool, (exchange, args) -> {
			String format = getString(args, "format");
			String content = getString(args, "content");
			Workspace workspace = requireWorkspace();

			// Resolve the mapping format
			MappingFileFormat mappingFormat = mappingFormatManager.createFormatInstance(format);
			if (mappingFormat == null) {
				Set<String> available = mappingFormatManager.getMappingFileFormats();
				return createErrorResult("Unknown mapping format: '" + format + "'. Available formats: " + available);
			}

			// Parse the mapping text
			IntermediateMappings parsedMappings;
			try {
				parsedMappings = mappingFormat.parse(content);
			} catch (InvalidMappingException e) {
				return createErrorResult("Failed to parse mapping content as '" + format + "': " + e.getMessage());
			}
			if (parsedMappings.isEmpty()) {
				return createErrorResult("No mappings were parsed from the provided content. " +
						"Ensure the content matches the '" + format + "' format.");
			}

			// Apply the parsed mappings
			SafeRemapper.apply(mappingApplierService, inheritanceGraphService, workspace, parsedMappings);
			markWorkspaceMutated(workspace);

			// Build summary of what was mapped
			LinkedHashMap<String, Object> result = new LinkedHashMap<>();
			result.put("status", "applied");
			result.put("format", mappingFormat.implementationName());
			result.put("classMappings", parsedMappings.getClasses().size());
			result.put("fieldMappings", countFieldMappings(parsedMappings));
			result.put("methodMappings", countMethodMappings(parsedMappings));
			result.put("variableMappings", countVariableMappings(parsedMappings));
			return createJsonResult(result);
		});
	}

	private static int countFieldMappings(IntermediateMappings mappings) {
		return mappings.getFields().values().stream().mapToInt(List::size).sum();
	}

	private void markWorkspaceMutated(Workspace workspace) {
		revisionTracker.bump(workspace);
	}

	private static int countMethodMappings(IntermediateMappings mappings) {
		return mappings.getMethods().values().stream().mapToInt(List::size).sum();
	}

	private static int countVariableMappings(IntermediateMappings mappings) {
		return mappings.getVariables().values().stream().mapToInt(List::size).sum();
	}

	// ---- mapping-export ----

	private void registerMappingExport() {
		Tool tool = Tool.builder()
				.name("mapping-export")
				.description("Export the current aggregate mappings (all renames applied during this session) " +
						"as text in the specified format. Returns the mapping text content directly.")
				.inputSchema(createSchema(
						Map.of(
								"format", stringParam("Mapping format name for export (e.g. 'SRG', 'ProGuard', 'Simple'). " +
										"Use 'mapping-list-formats' to see available formats. Not all formats support export.")
						),
						List.of("format")
				))
				.build();
		registerTool(tool, (exchange, args) -> {
			String format = getString(args, "format");
			requireWorkspace();

			// Get current aggregate mappings
			AggregatedMappings aggregated = aggregateMappingManager.getAggregatedMappings();
			if (aggregated == null) {
				return createErrorResult("No aggregate mapping manager is available. " +
						"Ensure a workspace is open and mappings have been applied.");
			}

			IntermediateMappings intermediate = aggregated.exportIntermediate();
			if (intermediate.isEmpty()) {
				LinkedHashMap<String, Object> result = new LinkedHashMap<>();
				result.put("status", "empty");
				result.put("message", "No mappings have been applied in the current session. " +
						"Use rename-class, rename-method, rename-field, or mapping-apply first.");
				return createJsonResult(result);
			}

			// Resolve the export format
			MappingFileFormat mappingFormat = mappingFormatManager.createFormatInstance(format);
			if (mappingFormat == null) {
				Set<String> available = mappingFormatManager.getMappingFileFormats();
				return createErrorResult("Unknown mapping format: '" + format + "'. Available formats: " + available);
			}

			if (!mappingFormat.supportsExportText()) {
				return createErrorResult("The '" + format + "' format does not support text export. " +
						"Try a different format such as 'Simple' or 'SRG'.");
			}

			String exportedText;
			try {
				exportedText = mappingFormat.exportText(aggregated);
			} catch (InvalidMappingException e) {
				return createErrorResult("Failed to export mappings as '" + format + "': " + e.getMessage());
			}

			LinkedHashMap<String, Object> result = new LinkedHashMap<>();
			result.put("status", "exported");
			result.put("format", mappingFormat.implementationName());
			result.put("classMappings", intermediate.getClasses().size());
			result.put("fieldMappings", countFieldMappings(intermediate));
			result.put("methodMappings", countMethodMappings(intermediate));
			result.put("content", exportedText);
			return createJsonResult(result);
		});
	}

	// ---- mapping-list-formats ----

	private void registerMappingListFormats() {
		Tool tool = Tool.builder()
				.name("mapping-list-formats")
				.description("List all available mapping file formats supported by Recaf, including " +
						"their capabilities (field type differentiation, variable support, export support).")
				.inputSchema(createSchema(Map.of(), List.of()))
				.build();
		registerTool(tool, (exchange, args) -> {
			Set<String> formatNames = mappingFormatManager.getMappingFileFormats();

			List<Map<String, Object>> formats = new ArrayList<>();
			for (String name : formatNames) {
				MappingFileFormat format = mappingFormatManager.createFormatInstance(name);
				if (format == null) continue;

				LinkedHashMap<String, Object> entry = new LinkedHashMap<>();
				entry.put("name", format.implementationName());
				entry.put("supportsFieldTypeDifferentiation", format.doesSupportFieldTypeDifferentiation());
				entry.put("supportsVariableTypeDifferentiation", format.doesSupportVariableTypeDifferentiation());
				entry.put("supportsExport", format.supportsExportText());
				formats.add(entry);
			}

			LinkedHashMap<String, Object> result = new LinkedHashMap<>();
			result.put("formatCount", formats.size());
			result.put("formats", formats);
			return createJsonResult(result);
		});
	}
}
