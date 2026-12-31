package dev.recafmcp.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import software.coley.recaf.workspace.model.Workspace;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Tracks monotonically increasing workspace revisions for cache invalidation.
 */
public final class WorkspaceRevisionTracker {
	private final AtomicLong nextIdentity = new AtomicLong(1);
	/**
	 * Weak keys compare by identity. {@code BasicWorkspace.hashCode()} walks the whole workspace and
	 * changes when a class does, so it must not be used for lookups here.
	 */
	private final Cache<Workspace, WorkspaceState> states = Caffeine.newBuilder().weakKeys().build();

	public long getRevision(Workspace workspace) {
		Objects.requireNonNull(workspace, "workspace");
		return stateFor(workspace).revision().get();
	}

	public long bump(Workspace workspace) {
		Objects.requireNonNull(workspace, "workspace");
		return stateFor(workspace).revision().incrementAndGet();
	}

	public long getIdentity(Workspace workspace) {
		Objects.requireNonNull(workspace, "workspace");
		return stateFor(workspace).identity();
	}

	public void remove(Workspace workspace) {
		if (workspace == null) {
			return;
		}
		states.invalidate(workspace);
	}

	private WorkspaceState stateFor(Workspace workspace) {
		return states.get(
				workspace,
				ignored -> new WorkspaceState(nextIdentity.getAndIncrement(), new AtomicLong())
		);
	}

	private record WorkspaceState(long identity, AtomicLong revision) {
	}
}
