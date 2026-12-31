package dev.recafmcp.server;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class LocalRequestFilterTest {
	private static boolean allowed(String bind, String host, String origin) throws Exception {
		HttpServletRequest request = mock(HttpServletRequest.class);
		when(request.getServerName()).thenReturn(host);
		when(request.getHeader("Origin")).thenReturn(origin);
		FilterChain chain = mock(FilterChain.class);
		new LocalRequestFilter(bind).doFilter(request, mock(HttpServletResponse.class), chain);
		return mockingDetails(chain).getInvocations().size() == 1;
	}

	@Test
	void onlyLocalCallersPass() throws Exception {
		assertEquals(true, allowed("127.0.0.1", "localhost", null));
		assertEquals(true, allowed("127.0.0.1", "127.0.0.1", "http://localhost:6274"));
		assertEquals(false, allowed("127.0.0.1", "127.0.0.1", "https://evil.example"));
		assertEquals(false, allowed("127.0.0.1", "127.0.0.1", "null"));
		assertEquals(false, allowed("127.0.0.1", "evil.example", null));
		assertEquals(true, allowed("0.0.0.0", "192.168.1.5", null));
	}
}
