package dev.recafmcp.util;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import software.coley.recaf.info.JvmClassInfo;
import software.coley.recaf.services.inheritance.InheritanceGraph;
import software.coley.recaf.services.inheritance.InheritanceGraphService;
import software.coley.recaf.services.mapping.IntermediateMappings;
import software.coley.recaf.services.mapping.MappingApplierService;
import software.coley.recaf.services.mapping.MappingResults;
import software.coley.recaf.services.mapping.MappingsAdapter;
import software.coley.recaf.services.mapping.data.FieldMapping;
import software.coley.recaf.services.mapping.data.MethodMapping;
import software.coley.recaf.workspace.model.Workspace;
import software.coley.recaf.workspace.model.bundle.JvmClassBundle;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Applies mappings without losing classes.
 * <p>
 * Recaf's remapper throws on a {@code MethodParameters} entry that has no name, which javac emits for every
 * record. It then logs the error, skips the class and applies the rest, leaving the workspace half renamed.
 * Here such parameters get a placeholder name during remapping, removed again afterwards.
 */
public final class SafeRemapper {
	private static final String PLACEHOLDER = "$recafmcp$unnamed$";
	private static final byte[] PLACEHOLDER_BYTES = PLACEHOLDER.getBytes(StandardCharsets.US_ASCII);

	private SafeRemapper() {
	}

	/**
	 * @throws IllegalStateException if Recaf did not process a class the mappings change. Nothing is applied then.
	 */
	public static void apply(MappingApplierService service, InheritanceGraphService inheritance,
	                         Workspace workspace, IntermediateMappings mappings) {
		InheritanceGraph graph = Objects.requireNonNull(
				inheritance.getOrCreateInheritanceGraph(workspace), "No inheritance graph for the workspace");
		MappingResults results = service.inWorkspace(workspace)
				.applyToPrimaryResource(new NamedParameterMappings(mappings, graph));
		List<String> missed = findMissed(workspace, mappings, results);
		if (!missed.isEmpty()) {
			throw new IllegalStateException("Nothing was applied, Recaf failed to remap: " + String.join(", ", missed) +
					". See the Recaf log.");
		}
		results.apply();
		workspace.getPrimaryResource().jvmAllClassBundleStream().forEach(SafeRemapper::removePlaceholders);
	}

	private static List<String> findMissed(Workspace workspace, IntermediateMappings mappings, MappingResults results) {
		JvmClassBundle bundle = workspace.getPrimaryResource().getJvmClassBundle();
		List<String> missed = new ArrayList<>();
		for (JvmClassInfo cls : bundle.values()) {
			String name = cls.getName();
			var classMapping = mappings.getClasses().get(name);
			boolean changes = classMapping != null && !classMapping.getNewName().equals(name);
			for (FieldMapping field : mappings.getFields().getOrDefault(name, List.of())) {
				changes |= !field.getNewName().equals(field.getOldName()) && field.getDesc() != null
						&& cls.getDeclaredField(field.getOldName(), field.getDesc()) != null;
			}
			for (MethodMapping method : mappings.getMethods().getOrDefault(name, List.of())) {
				changes |= !method.getNewName().equals(method.getOldName())
						&& cls.getDeclaredMethod(method.getOldName(), method.getDesc()) != null;
			}
			if (changes && !results.wasMapped(name)) {
				missed.add(name);
			}
		}
		return missed;
	}

	private static void removePlaceholders(JvmClassBundle bundle) {
		for (JvmClassInfo cls : List.copyOf(bundle.values())) {
			if (contains(cls.getBytecode(), PLACEHOLDER_BYTES)) {
				bundle.put(cls.toJvmClassBuilder().adaptFrom(withoutPlaceholders(cls.getBytecode())).build());
			}
		}
	}

	static byte[] withoutPlaceholders(byte[] bytecode) {
		ClassWriter writer = new ClassWriter(0);
		new ClassReader(bytecode).accept(new ClassVisitor(Opcodes.ASM9, writer) {
			@Override
			public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
				return new MethodVisitor(Opcodes.ASM9, super.visitMethod(access, name, descriptor, signature, exceptions)) {
					@Override
					public void visitParameter(String name, int access) {
						super.visitParameter(PLACEHOLDER.equals(name) ? null : name, access);
					}
				};
			}
		}, 0);
		return writer.toByteArray();
	}

	private static boolean contains(byte[] data, byte[] pattern) {
		outer:
		for (int i = 0; i <= data.length - pattern.length; i++) {
			for (int j = 0; j < pattern.length; j++) {
				if (data[i + j] != pattern[j]) {
					continue outer;
				}
			}
			return true;
		}
		return false;
	}

	/**
	 * Same adapter Recaf builds from {@link IntermediateMappings}, including the renaming of overriding
	 * methods, plus the placeholder.
	 */
	private static final class NamedParameterMappings extends MappingsAdapter {
		private NamedParameterMappings(IntermediateMappings mappings, InheritanceGraph graph) {
			super(mappings.doesSupportFieldTypeDifferentiation(), mappings.doesSupportVariableTypeDifferentiation());
			importIntermediate(mappings);
			infillMethodFamilies(mappings, graph);
		}

		@Override
		public String getMappedVariableName(String owner, String method, String methodDescriptor,
		                                    String name, String descriptor, int index) {
			return name == null ? PLACEHOLDER
					: super.getMappedVariableName(owner, method, methodDescriptor, name, descriptor, index);
		}
	}
}
