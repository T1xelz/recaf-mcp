package dev.recafmcp.cache;

import software.coley.recaf.info.JvmClassInfo;
import software.coley.recaf.services.workspace.WorkspaceManager;
import software.coley.recaf.workspace.model.Workspace;
import software.coley.recaf.workspace.model.WorkspaceModificationListener;
import software.coley.recaf.workspace.model.bundle.JvmClassBundle;
import software.coley.recaf.workspace.model.resource.ResourceJvmClassListener;
import software.coley.recaf.workspace.model.resource.WorkspaceResource;

/**
 * Bumps the workspace revision on changes made outside the MCP tools, such as edits in the Recaf UI or
 * scripts, so caches never serve results from before the edit.
 */
public final class WorkspaceChangeWatcher {
	private final WorkspaceManager workspaceManager;
	private final WorkspaceRevisionTracker revisions;

	public WorkspaceChangeWatcher(WorkspaceManager workspaceManager, WorkspaceRevisionTracker revisions) {
		this.workspaceManager = workspaceManager;
		this.revisions = revisions;
	}

	public void install() {
		workspaceManager.addWorkspaceOpenListener(this::watch);
		Workspace current = workspaceManager.getCurrent();
		if (current != null) {
			watch(current);
		}
	}

	private void watch(Workspace workspace) {
		workspace.getPrimaryResource().addResourceJvmClassListener(new ResourceJvmClassListener() {
			@Override
			public void onNewClass(WorkspaceResource resource, JvmClassBundle bundle, JvmClassInfo cls) {
				revisions.bump(workspace);
			}

			@Override
			public void onUpdateClass(WorkspaceResource resource, JvmClassBundle bundle, JvmClassInfo old, JvmClassInfo cls) {
				revisions.bump(workspace);
			}

			@Override
			public void onRemoveClass(WorkspaceResource resource, JvmClassBundle bundle, JvmClassInfo cls) {
				revisions.bump(workspace);
			}
		});
		workspace.addWorkspaceModificationListener(new WorkspaceModificationListener() {
			@Override
			public void onAddLibrary(Workspace changed, WorkspaceResource library) {
				revisions.bump(workspace);
			}

			@Override
			public void onRemoveLibrary(Workspace changed, WorkspaceResource library) {
				revisions.bump(workspace);
			}
		});
	}
}
