package dev.recafmcp.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Cuts method declarations out of decompiled Java source.
 */
public final class MethodSourceExtractor {
	private static final Set<String> NON_DECLARATION_WORDS =
			Set.of("return", "new", "throw", "else", "assert", "case", "yield", "do");

	private MethodSourceExtractor() {
	}

	/**
	 * @param source     Decompiled class source.
	 * @param className  Internal name of the class, needed to find constructors.
	 * @param methodName Method name, {@code <init>} or {@code <clinit>}.
	 * @return Source of every matching declaration with its annotations and comments.
	 */
	public static List<String> extract(String source, String className, String methodName) {
		boolean constructor = "<init>".equals(methodName);
		boolean noReturnType = methodName.startsWith("<");
		Pattern pattern;
		if ("<clinit>".equals(methodName)) {
			pattern = Pattern.compile("^\\s*static\\s*\\{");
		} else {
			String name = constructor ? simpleName(className) : methodName;
			pattern = Pattern.compile("(?<![\\w$.])" + Pattern.quote(name) + "\\s*\\(");
		}

		String[] lines = source.split("\\R");
		List<String> results = new ArrayList<>();
		int i = 0;
		while (i < lines.length) {
			Matcher matcher = pattern.matcher(lines[i]);
			if (!matcher.find() || !isDeclaration(lines[i].substring(0, matcher.start()).trim(), noReturnType)) {
				i++;
				continue;
			}
			int end = findEnd(lines, i);
			// A bare "name(...)" ending in ';' is a call. Only a constructor may lack a return type.
			if (end < 0) {
				i++;
				continue;
			}
			int start = i;
			while (start > 0 && isLeadingLine(lines[start - 1].trim())) {
				start--;
			}
			results.add(String.join("\n", List.of(lines).subList(start, end + 1)));
			i = end + 1;
		}
		return results;
	}

	private static String simpleName(String className) {
		return className.substring(Math.max(className.lastIndexOf('/'), className.lastIndexOf('$')) + 1);
	}

	private static boolean isDeclaration(String prefix, boolean noReturnType) {
		if (prefix.startsWith("//") || prefix.startsWith("*") || prefix.startsWith("/*")) {
			return false;
		}
		if (prefix.isEmpty()) {
			return noReturnType;
		}
		// Annotations may carry arguments, nothing else before a method name may
		String bare = prefix.replaceAll("@[\\w.]+(\\([^)]*\\))?", "").replaceAll("/\\*.*?\\*/", "").trim();
		if (bare.isEmpty()) {
			return noReturnType;
		}
		if (bare.matches(".*[=(){};\"+!|:-].*")) {
			return false;
		}
		return !NON_DECLARATION_WORDS.contains(bare.split("\\s+")[0]);
	}

	private static boolean isLeadingLine(String line) {
		return line.startsWith("@") || line.startsWith("//") || line.startsWith("/*") || line.startsWith("*");
	}

	/**
	 * @return Index of the line that closes the declaration, or {@code -1}.
	 */
	private static int findEnd(String[] lines, int start) {
		int depth = 0;
		boolean blockComment = false;
		boolean textBlock = false;
		for (int i = start; i < lines.length; i++) {
			String line = lines[i];
			char quote = 0;
			for (int c = 0; c < line.length(); c++) {
				char ch = line.charAt(c);
				if (blockComment) {
					if (line.startsWith("*/", c)) {
						blockComment = false;
						c++;
					}
				} else if (textBlock) {
					if (ch == '\\') {
						c++;
					} else if (line.startsWith("\"\"\"", c)) {
						textBlock = false;
						c += 2;
					}
				} else if (quote != 0) {
					if (ch == '\\') {
						c++;
					} else if (ch == quote) {
						quote = 0;
					}
				} else if (line.startsWith("//", c)) {
					break;
				} else if (line.startsWith("/*", c)) {
					blockComment = true;
					c++;
				} else if (line.startsWith("\"\"\"", c)) {
					textBlock = true;
					c += 2;
				} else if (ch == '"' || ch == '\'') {
					quote = ch;
				} else if (ch == '{') {
					depth++;
				} else if (ch == '}') {
					if (--depth == 0) {
						return i;
					}
				} else if (ch == ';' && depth == 0) {
					return i;
				}
			}
		}
		return -1;
	}
}
