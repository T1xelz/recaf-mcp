package dev.recafmcp.server;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.net.URI;
import java.util.Set;

/**
 * Keeps web pages open in the user's browser from driving the server: rejects foreign {@code Origin}
 * headers and, on a loopback bind, foreign {@code Host} headers (DNS rebinding).
 */
public class LocalRequestFilter implements Filter {
	private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]", "::1");
	private final boolean checkHost;

	public LocalRequestFilter(String bindHost) {
		this.checkHost = isLoopback(bindHost);
	}

	@Override
	public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
			throws IOException, ServletException {
		HttpServletRequest http = (HttpServletRequest) request;
		String origin = http.getHeader("Origin");
		if ((origin != null && !isLoopback(originHost(origin))) || (checkHost && !isLoopback(http.getServerName()))) {
			((HttpServletResponse) response).sendError(HttpServletResponse.SC_FORBIDDEN, "Only local clients are allowed");
			return;
		}
		chain.doFilter(request, response);
	}

	static boolean isLoopback(String host) {
		return host != null && LOOPBACK.contains(host.toLowerCase());
	}

	static String originHost(String origin) {
		try {
			return URI.create(origin).getHost();
		} catch (IllegalArgumentException e) {
			return null;
		}
	}
}
