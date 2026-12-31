package dev.recafmcp.util;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;

/**
 * Bounded, order-preserving parallel mapping.
 */
public final class ParallelUtil {
	private static final int MAX_THREADS = Math.clamp(Runtime.getRuntime().availableProcessors() / 2, 1, 6);

	private ParallelUtil() {
	}

	/** Result of one item, either a value or the error it failed with. */
	public record Outcome<T>(T value, Throwable error) {
		public T getOrThrow() {
			if (error != null) {
				throw new IllegalStateException(error.getMessage(), error);
			}
			return value;
		}
	}

	/**
	 * Apply the function to every item. A failing item does not affect the others.
	 *
	 * @return One outcome per item, in input order.
	 */
	public static <T, R> List<Outcome<R>> map(List<T> items, Function<T, R> function) {
		if (items.size() < 2) {
			return items.stream().map(item -> run(item, function)).toList();
		}
		ClassLoader loader = ParallelUtil.class.getClassLoader();
		ExecutorService executor = Executors.newFixedThreadPool(Math.min(MAX_THREADS, items.size()), r -> {
			Thread thread = new Thread(r, "recaf-mcp-worker");
			thread.setDaemon(true);
			thread.setContextClassLoader(loader);
			return thread;
		});
		try {
			List<Future<Outcome<R>>> futures = new ArrayList<>(items.size());
			for (T item : items) {
				futures.add(executor.submit(() -> run(item, function)));
			}
			List<Outcome<R>> outcomes = new ArrayList<>(items.size());
			for (Future<Outcome<R>> future : futures) {
				outcomes.add(future.get());
			}
			return outcomes;
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("Interrupted while waiting for parallel work", e);
		} catch (ExecutionException e) {
			throw new IllegalStateException(e.getCause());
		} finally {
			executor.shutdownNow();
		}
	}

	private static <T, R> Outcome<R> run(T item, Function<T, R> function) {
		try {
			return new Outcome<>(function.apply(item), null);
		} catch (Exception | StackOverflowError | LinkageError e) {
			return new Outcome<>(null, e);
		}
	}
}
