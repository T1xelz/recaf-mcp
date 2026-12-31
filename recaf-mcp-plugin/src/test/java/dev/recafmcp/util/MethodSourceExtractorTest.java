package dev.recafmcp.util;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MethodSourceExtractorTest {
	private static final String SOURCE = """
			package a;

			public class Foo {
			    static {
			        run(1);
			    }

			    Foo(int x) {
			        this.x = x;
			    }

			    @Deprecated
			    public static int run(int a) {
			        String s = "}";
			        char c = '{';
			        return run(a, 2); // }
			    }

			    private int run(int a, int b) {
			        int z = run(a);
			        run(z);
			        return z;
			    }

			    abstract void none();
			}
			""";

	@Test
	void findsOverloadsAndIgnoresCalls() {
		List<String> found = MethodSourceExtractor.extract(SOURCE, "a/Foo", "run");
		assertEquals(2, found.size());
		assertTrue(found.get(0).startsWith("    @Deprecated"));
		assertTrue(found.get(0).endsWith("// }\n    }"));
		assertTrue(found.get(1).contains("return z;"));
	}

	@Test
	void findsConstructorStaticInitializerAndAbstract() {
		assertTrue(MethodSourceExtractor.extract(SOURCE, "a/Foo", "<init>").getFirst().contains("this.x = x;"));
		assertEquals(1, MethodSourceExtractor.extract(SOURCE, "a/Foo", "<init>").size());
		assertTrue(MethodSourceExtractor.extract(SOURCE, "a/Foo", "<clinit>").getFirst().contains("run(1);"));
		assertEquals(List.of("    abstract void none();"), MethodSourceExtractor.extract(SOURCE, "a/Foo", "none"));
	}
}
