package com.summit.core.workspace;

import com.summit.core.runtime.workspace.OsType;
import com.summit.core.runtime.workspace.Workspace;

/** Adapts a workspace specification to an execution environment. */
public interface WorkspaceProvider {
    String type();

    /**
     * Whether this provider can run on the given host operating system.
     *
     * <p>Host-bound providers (native sandboxes) override it so the resolver rejects the request
     * before the provider is entered. Failing inside a native library load would surface as an
     * {@code UnsatisfiedLinkError} far away from the actual cause (specifying that provider on a
     * host that cannot run it). The resolver owns the refusal; providers own only the declaration.</p>
     */
    default boolean supportsHost(OsType host) {
        return true;
    }

    /**
     * Returns the environment used by a request. Resource reuse, provisioning and cleanup
     * belong to the provider; the framework neither stores resources nor destroys them.
     */
    Workspace resolve(WorkspaceSpec spec);

    default Workspace resolve(WorkspaceSpec spec, WorkspaceOptions options) {
        return resolve(spec);
    }
}
