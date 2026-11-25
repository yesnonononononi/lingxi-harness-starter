package com.summit.sandbox.windows;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.WinBase;
import com.sun.jna.platform.win32.WinDef;
import com.sun.jna.platform.win32.WinNT;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.PointerByReference;
import com.summit.core.runtime.CommandHandler;
import com.summit.core.runtime.ProcessCommand;
import com.summit.core.runtime.workspace.WorkspaceCommands.CommandResult;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Runs one command inside a Windows restricted-token sandbox.
 *
 * <h2>What it does</h2>
 * <p>An existing, safe {@code CreateProcessW} equivalent cannot be narrowed after launch, so a
 * command is started narrow: {@code CreateRestrictedToken} builds a token that keeps the host user's
 * primary {@code TokenUser} SID but advertises only capability restricting SIDs
 * ({@code SidsToRestrict}), and {@code CreateProcessAsUserW} launches the child with that token. The
 * child is created suspended, placed in a job object configured with
 * {@code JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE}, and only then resumed, so the whole process tree dies
 * with the job even when a grandchild tries to outlive it.</p>
 *
 * <h2>Why the primary SID is kept</h2>
 * <p>Tools that compare file ownership against the current process user SID — {@code git},
 * {@code ssh}, {@code gpg}, anything that writes a config or a lock file — only work when that SID
 * is unchanged. Restricting through capability SIDs instead of impersonation keeps those tools
 * native: there is no SID mismatch error and no reverse ownership pollution on the workspace files
 * they touch.</p>
 *
 * <h2>Where it fits</h2>
 * <p>This is the low-level primitive of the {@code windows-sandbox} workspace: production callers
 * reach it through {@link WindowsWorkspaceBridge#commands()} and its {@code WorkspaceCommands}
 * contract, never directly. Ordinary host commands must not use it — {@code LocalWorkspaceCommands}
 * starts them without token and job overhead. Call this class directly only for isolation
 * diagnostics, which is what the permission tests do.</p>
 *
 * <h2>Contract</h2>
 * <ul>
 *   <li>{@link #run(SandboxCommand)} waits for the command; {@link #start(SandboxCommand)} returns a
 *       handle that owns the job, process and pipe handles and reads the output on its own daemon
 *       threads.</li>
 *   <li>The workspace root must exist and the working directory must stay inside it; the read-only /
 *       read-write ACLs for both the workspace and the sandbox profile are (re)asserted on every
 *       start, so downgrading a workspace takes effect immediately.</li>
 *   <li>A {@code null} timeout means no deadline; a positive one is a hard deadline counted from
 *       launch, and expiry terminates the whole job.</li>
 *   <li>{@code maxOutputChars} retains at most that many characters and reports truncation, with
 *       {@link Long#MAX_VALUE} keeping everything — the same rule the host runner uses.</li>
 *   <li>stdin is not delivered: the child receives an empty, immediately closed input pipe because
 *       the sandbox is used for non-interactive commands.</li>
 * </ul>
 *
 * @see SandboxCommand
 * @see WindowsWorkspaceCommands
 */
public final class WindowsSandboxRunner {
    private static final String WORLD_SID = "S-1-1-0";
    private static final String LOCAL_SID = "S-1-2-0";
    private static final String RESTRICTED_CODE_SID = "S-1-5-12";
    private static final String BUILTIN_ADMINS_SID = "S-1-5-32-544";
    private static final String BUILTIN_USERS_SID = "S-1-5-32-545";

    private WindowsSandboxRunner() {
    }

    /**
     * Runs one command inside the sandbox and waits for it to finish.
     *
     * @param command the process to run, with the workspace and access mode that constrain it
     * @return the final result, including the child's exit code and combined output
     * @throws IOException          when the sandbox cannot be entered or the command cannot be started
     * @throws InterruptedException when the waiting thread is interrupted; the job is terminated first
     */
    public static CommandResult run(SandboxCommand command) throws IOException, InterruptedException {
        return start(command).await();
    }

    /**
     * Starts one command inside the sandbox without waiting for it.
     *
     * <p>Validation and policy preparation happen here, synchronously, so a returned handle always
     * refers to a command that is already running.</p>
     *
     * @param command the process to run, with the workspace and access mode that constrain it
     * @return a handle that owns the job object, process, thread and read pipe of the command
     * @throws IOException              when the sandbox cannot be entered or the command cannot be started
     * @throws IllegalArgumentException when the workspace is missing, or the working directory is
     *                                  empty or outside the workspace
     */
    static CommandHandler start(SandboxCommand command) throws IOException {
        Objects.requireNonNull(command, "command must not be null");

        Path workspaceRoot = command.workspaceRoot().toAbsolutePath().normalize();
        if (!Files.isDirectory(workspaceRoot)) {
            throw new IllegalArgumentException("Workspace directory does not exist: " + workspaceRoot);
        }
        Path workingDirectory = resolveWorkDir(command.command(), workspaceRoot);

        String profileKey = WindowsSandboxAccount.profileFor(command.mode());
        ensureSandboxProfileDir(profileKey, command.mode());
        WindowsWorkspaceAcl.ensureWorkspacePermission(workspaceRoot, command.mode());
        return launch(command, workspaceRoot, workingDirectory, profileKey);
    }

    /**
     * Resolves the child's working directory and requires it to stay inside the workspace.
     *
     * @param processCommand argv and the optional working directory requested by the caller
     * @param workspaceRoot normalized workspace root
     * @return the normalized working directory, the workspace root when none was requested
     */
    private static Path resolveWorkDir(ProcessCommand processCommand, Path workspaceRoot) {
        String requested = processCommand.workDir();
        Path workingDirectory = (requested == null || requested.isBlank())
                ? workspaceRoot
                : Path.of(requested).toAbsolutePath().normalize();
        if (!workingDirectory.startsWith(workspaceRoot) || !Files.isDirectory(workingDirectory)) {
            throw new IllegalArgumentException("Working directory must reside inside workspace: " + workingDirectory);
        }
        return workingDirectory;
    }

    /**
     * Creates the pipes, the restricted token and the child process, then hands every handle over to
     * the returned command handle.
     *
     * @param command          the sandboxed command being started
     * @param workspaceRoot    normalized workspace root
     * @param workingDirectory normalized working directory inside the workspace
     * @param profileKey       sandbox profile name derived from the access mode
     * @return the running command handle that now owns all native handles
     */
    private static CommandHandler launch(
            SandboxCommand command,
            Path workspaceRoot,
            Path workingDirectory,
            String profileKey
    ) {
        WinNT.HANDLE jobHandle = null;
        WinNT.HANDLE outRead = null;
        WinNT.HANDLE outWrite = null;
        WinNT.HANDLE inRead = null;
        WinNT.HANDLE inWrite = null;
        WinNT.HANDLE restrictedToken = null;
        WinBase.PROCESS_INFORMATION pi = new WinBase.PROCESS_INFORMATION();
        boolean handoff = false;

        try {
            jobHandle = createKillOnCloseJob();

            WinBase.SECURITY_ATTRIBUTES sa = new WinBase.SECURITY_ATTRIBUTES();
            sa.dwLength = new WinDef.DWORD(sa.size());
            sa.bInheritHandle = true;
            sa.lpSecurityDescriptor = null;

            WinNT.HANDLEByReference outReadRef = new WinNT.HANDLEByReference();
            WinNT.HANDLEByReference outWriteRef = new WinNT.HANDLEByReference();
            if (!Win32SandboxApi.Kernel32Ext.INSTANCE.CreatePipe(outReadRef, outWriteRef, sa, 0)) {
                throw lastError("CreatePipe(stdout)");
            }
            outRead = outReadRef.getValue();
            outWrite = outWriteRef.getValue();
            if (!Win32SandboxApi.Kernel32Ext.INSTANCE.SetHandleInformation(outRead, WinBase.HANDLE_FLAG_INHERIT, 0)) {
                throw lastError("SetHandleInformation(outRead)");
            }

            WinNT.HANDLEByReference inReadRef = new WinNT.HANDLEByReference();
            WinNT.HANDLEByReference inWriteRef = new WinNT.HANDLEByReference();
            if (!Win32SandboxApi.Kernel32Ext.INSTANCE.CreatePipe(inReadRef, inWriteRef, sa, 0)) {
                throw lastError("CreatePipe(stdin)");
            }
            inRead = inReadRef.getValue();
            inWrite = inWriteRef.getValue();
            if (!Win32SandboxApi.Kernel32Ext.INSTANCE.SetHandleInformation(inWrite, WinBase.HANDLE_FLAG_INHERIT, 0)) {
                throw lastError("SetHandleInformation(inWrite)");
            }

            WinBase.STARTUPINFO si = new WinBase.STARTUPINFO();
            si.cb = new WinDef.DWORD(si.size());
            si.dwFlags = WinBase.STARTF_USESTDHANDLES;
            si.hStdInput = inRead;
            si.hStdOutput = outWrite;
            si.hStdError = outWrite;

            restrictedToken = createRestrictedSandboxToken(workspaceRoot, command.mode());
            String commandLine = buildCommandLine(command.command().argv());
            char[] cmdChars = Arrays.copyOf(commandLine.toCharArray(), commandLine.length() + 1);
            Memory envBlock = buildEnvironmentBlock(workspaceRoot, workingDirectory, profileKey, command.extraEnv());

            int creationFlags = Win32SandboxApi.CREATE_SUSPENDED
                    | Win32SandboxApi.CREATE_UNICODE_ENVIRONMENT
                    | Win32SandboxApi.CREATE_NO_WINDOW;

            boolean started = Win32SandboxApi.Advapi32Ext.INSTANCE.CreateProcessAsUserW(
                    restrictedToken,
                    null,
                    cmdChars,
                    null,
                    null,
                    true,
                    creationFlags,
                    envBlock,
                    workingDirectory.toString(),
                    si,
                    pi
            );
            if (!started) {
                throw lastError("CreateProcessAsUserW");
            }

            closeQuietly(outWrite);
            outWrite = null;
            closeQuietly(inRead);
            inRead = null;
            closeQuietly(inWrite);
            inWrite = null;

            Memory workspaceSid = WindowsSandboxAccount.workspaceSid(workspaceRoot, command.mode());
            grantSidOnKernelObject(pi.hProcess, workspaceSid);
            grantSidOnKernelObject(pi.hThread, workspaceSid);

            if (!Win32SandboxApi.Kernel32Ext.INSTANCE.AssignProcessToJobObject(jobHandle, pi.hProcess)) {
                Win32SandboxApi.Kernel32Ext.INSTANCE.TerminateJobObject(jobHandle, 1);
                throw lastError("AssignProcessToJobObject");
            }
            if (Win32SandboxApi.Kernel32Ext.INSTANCE.ResumeThread(pi.hThread) == -1) {
                Win32SandboxApi.Kernel32Ext.INSTANCE.TerminateJobObject(jobHandle, 1);
                throw lastError("ResumeThread");
            }

            handoff = true;
            return new WindowsCommandHandle(
                    jobHandle,
                    pi.hProcess,
                    pi.hThread,
                    outRead,
                    command.command()
            );
        } finally {
            closeQuietly(restrictedToken);
            closeQuietly(outWrite);
            closeQuietly(inRead);
            closeQuietly(inWrite);
            if (!handoff) {
                closeQuietly(pi.hThread);
                closeQuietly(pi.hProcess);
                closeQuietly(outRead);
                closeQuietly(jobHandle);
            }
        }
    }

    /**
     * Creates the job object every sandboxed process is assigned to.
     *
     * @return a job handle that kills its members when the last handle is closed
     */
    private static WinNT.HANDLE createKillOnCloseJob() {
        WinNT.HANDLE jobHandle = Win32SandboxApi.Kernel32Ext.INSTANCE.CreateJobObjectW(null, null);
        if (jobHandle == null) {
            throw lastError("CreateJobObjectW");
        }
        Win32SandboxApi.JobObjectExtendedLimitInformation jobInfo =
                new Win32SandboxApi.JobObjectExtendedLimitInformation();
        jobInfo.BasicLimitInformation.LimitFlags = Win32SandboxApi.JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
        jobInfo.write();
        if (!Win32SandboxApi.Kernel32Ext.INSTANCE.SetInformationJobObject(
                jobHandle,
                Win32SandboxApi.JOB_OBJECT_EXTENDED_LIMIT_INFORMATION_CLASS,
                jobInfo.getPointer(),
                jobInfo.size())) {
            closeQuietly(jobHandle);
            throw lastError("SetInformationJobObject");
        }
        return jobHandle;
    }

    /**
     * Builds the token the sandboxed process runs with.
     *
     * <p>The host user's SID is kept as the primary {@code TokenUser}; access is narrowed by
     * restricting SIDs that only cover the workspace, the sandbox profile and the SIDs every process
     * needs. Administrator groups are disabled, and the workspace SID is granted on the token and on
     * its default DACL so grandchildren the child creates inherit usable permissions.</p>
     *
     * @param workspaceRoot normalized workspace root the sandbox must be able to reach
     * @param mode          access mode whose virtual capability SID is added
     * @return the restricted token, owned by the caller
     */
    private static WinNT.HANDLE createRestrictedSandboxToken(Path workspaceRoot, SandboxMode mode) {
        WinNT.HANDLEByReference processTokenRef = new WinNT.HANDLEByReference();
        int desiredAccess = Win32SandboxApi.TOKEN_DUPLICATE
                | Win32SandboxApi.TOKEN_ASSIGN_PRIMARY
                | Win32SandboxApi.TOKEN_QUERY
                | Win32SandboxApi.TOKEN_ADJUST_DEFAULT;
        if (!Win32SandboxApi.Advapi32Ext.INSTANCE.OpenProcessToken(
                Win32SandboxApi.Kernel32Ext.INSTANCE.GetCurrentProcess(),
                desiredAccess,
                processTokenRef)) {
            throw lastError("OpenProcessToken");
        }
        WinNT.HANDLE processToken = processTokenRef.getValue();
        try {
            Memory workspaceSid = WindowsSandboxAccount.workspaceSid(workspaceRoot, mode);
            Memory profileSid = WindowsSandboxAccount.sandboxSid(mode);
            List<Memory> restrictingSids = new ArrayList<>(7);
            restrictingSids.add(workspaceSid);
            restrictingSids.add(profileSid);
            restrictingSids.add(WindowsSandboxAccount.sidFromString(WORLD_SID));
            restrictingSids.add(WindowsSandboxAccount.sidFromString(BUILTIN_USERS_SID));
            restrictingSids.add(WindowsSandboxAccount.sidFromString(RESTRICTED_CODE_SID));
            restrictingSids.add(WindowsSandboxAccount.sidFromString(LOCAL_SID));

            List<Memory> disableSids = new ArrayList<>(1);
            Memory adminsSid = WindowsSandboxAccount.sidFromString(BUILTIN_ADMINS_SID);
            inspectTokenGroups(processToken, adminsSid, disableSids, restrictingSids);

            Win32SandboxApi.SidAndAttributes[] sidsToDisable = null;
            if (!disableSids.isEmpty()) {
                Win32SandboxApi.SidAndAttributes firstDisable = new Win32SandboxApi.SidAndAttributes();
                sidsToDisable = (Win32SandboxApi.SidAndAttributes[]) firstDisable.toArray(disableSids.size());
                for (int i = 0; i < disableSids.size(); i++) {
                    sidsToDisable[i].Sid = disableSids.get(i);
                    sidsToDisable[i].Attributes = 0;
                    sidsToDisable[i].write();
                }
            }

            Win32SandboxApi.SidAndAttributes first = new Win32SandboxApi.SidAndAttributes();
            Win32SandboxApi.SidAndAttributes[] sidsToRestrict =
                    (Win32SandboxApi.SidAndAttributes[]) first.toArray(restrictingSids.size());
            for (int i = 0; i < restrictingSids.size(); i++) {
                sidsToRestrict[i].Sid = restrictingSids.get(i);
                sidsToRestrict[i].Attributes = 0;
                sidsToRestrict[i].write();
            }

            WinNT.HANDLEByReference restrictedTokenRef = new WinNT.HANDLEByReference();
            if (!Win32SandboxApi.Advapi32Ext.INSTANCE.CreateRestrictedToken(
                    processToken,
                    Win32SandboxApi.DISABLE_MAX_PRIVILEGE,
                    sidsToDisable == null ? 0 : sidsToDisable.length,
                    sidsToDisable,
                    0,
                    null,
                    sidsToRestrict.length,
                    sidsToRestrict,
                    restrictedTokenRef)) {
                throw lastError("CreateRestrictedToken");
            }
            WinNT.HANDLE restrictedToken = restrictedTokenRef.getValue();
            boolean configured = false;
            try {
                grantSidOnTokenAndDefaultDacl(restrictedToken, workspaceSid);
                configured = true;
                return restrictedToken;
            } finally {
                if (!configured) {
                    closeQuietly(restrictedToken);
                }
            }
        } finally {
            closeQuietly(processToken);
        }
    }

    /**
     * Splits the host token's groups into the ones to disable and the ones to keep reachable.
     *
     * <p>Logon-session groups are added back as restricting SIDs so the sandboxed process can still
     * use its own logon session, and the built-in administrators group is collected for disabling.</p>
     *
     * @param token             host process token to inspect
     * @param adminsSid         SID of the built-in administrators group
     * @param disableSids       receives groups to disable in the restricted token
     * @param restrictingSids   receives logon-session groups to keep as restricting SIDs
     */
    private static void inspectTokenGroups(
            WinNT.HANDLE token,
            Pointer adminsSid,
            List<Memory> disableSids,
            List<Memory> restrictingSids
    ) {
        IntByReference needed = new IntByReference(0);
        Win32SandboxApi.Advapi32Ext.INSTANCE.GetTokenInformation(
                token, Win32SandboxApi.TOKEN_GROUPS_CLASS, null, 0, needed);
        int size = needed.getValue();
        if (size <= 0) {
            return;
        }
        Memory buffer = new Memory(size);
        if (!Win32SandboxApi.Advapi32Ext.INSTANCE.GetTokenInformation(
                token, Win32SandboxApi.TOKEN_GROUPS_CLASS, buffer, size, needed)) {
            return;
        }
        int groupCount = buffer.getInt(0);
        int offset = Native.POINTER_SIZE;
        int stride = Native.POINTER_SIZE * 2;
        for (int i = 0; i < groupCount; i++) {
            Pointer sidPtr = buffer.getPointer((long) offset + (long) i * stride);
            int attributes = buffer.getInt((long) offset + (long) i * stride + Native.POINTER_SIZE);
            if (sidPtr == null) {
                continue;
            }
            if ((attributes & Win32SandboxApi.SE_GROUP_LOGON_ID) != 0) {
                restrictingSids.add(WindowsSandboxAccount.copySidToMemory(sidPtr));
            } else if (Win32SandboxApi.Advapi32Ext.INSTANCE.EqualSid(sidPtr, adminsSid)) {
                disableSids.add(WindowsSandboxAccount.copySidToMemory(sidPtr));
            }
        }
    }

    /**
     * Grants {@code sandboxSid} full access on one kernel object by rewriting its DACL.
     *
     * @param kernelObject process, thread or token handle whose DACL is extended
     * @param sandboxSid   SID that must be able to use the object from inside the sandbox
     */
    private static void grantSidOnKernelObject(WinNT.HANDLE kernelObject, Pointer sandboxSid) {
        Win32SandboxApi.ExplicitAccess entry = new Win32SandboxApi.ExplicitAccess();
        entry.grfAccessPermissions = Win32SandboxApi.GENERIC_ALL;
        entry.grfAccessMode = Win32SandboxApi.SET_ACCESS;
        entry.grfInheritance = Win32SandboxApi.NO_INHERITANCE;
        entry.Trustee.pMultipleTrustee = null;
        entry.Trustee.MultipleTrusteeOperation = Win32SandboxApi.NO_MULTIPLE_TRUSTEE;
        entry.Trustee.TrusteeForm = Win32SandboxApi.TRUSTEE_IS_SID;
        entry.Trustee.TrusteeType = Win32SandboxApi.TRUSTEE_IS_UNKNOWN;
        entry.Trustee.ptstrName = sandboxSid;
        Win32SandboxApi.ExplicitAccess[] entries = new Win32SandboxApi.ExplicitAccess[]{entry};

        PointerByReference daclRef = new PointerByReference();
        PointerByReference sdRef = new PointerByReference();
        int getStatus = Win32SandboxApi.Advapi32Ext.INSTANCE.GetSecurityInfo(
                kernelObject,
                Win32SandboxApi.SE_KERNEL_OBJECT,
                Win32SandboxApi.DACL_SECURITY_INFORMATION,
                null,
                null,
                daclRef,
                null,
                sdRef
        );
        if (getStatus == 0) {
            Pointer sd = sdRef.getValue();
            Pointer newDacl = null;
            try {
                PointerByReference newAclRef = new PointerByReference();
                if (Win32SandboxApi.Advapi32Ext.INSTANCE.SetEntriesInAclW(1, entries, daclRef.getValue(), newAclRef) == 0
                        && newAclRef.getValue() != null) {
                    newDacl = newAclRef.getValue();
                    Win32SandboxApi.Advapi32Ext.INSTANCE.SetSecurityInfo(
                            kernelObject,
                            Win32SandboxApi.SE_KERNEL_OBJECT,
                            Win32SandboxApi.DACL_SECURITY_INFORMATION,
                            null,
                            null,
                            newDacl,
                            null
                    );
                }
            } finally {
                if (newDacl != null) {
                    Win32SandboxApi.Kernel32Ext.INSTANCE.LocalFree(newDacl);
                }
                if (sd != null) {
                    Win32SandboxApi.Kernel32Ext.INSTANCE.LocalFree(sd);
                }
            }
        }
    }

    /**
     * Grants {@code sandboxSid} on the restricted token itself and on its default DACL.
     *
     * <p>The default DACL is what the child uses for the processes, threads and pipes it creates on
     * its own. Without the grant, a grandchild created inside the sandbox fails the access check
     * on those objects.</p>
     *
     * @param restrictedToken token the sandboxed process runs with
     * @param sandboxSid      SID that must be able to use objects the child creates
     */
    private static void grantSidOnTokenAndDefaultDacl(WinNT.HANDLE restrictedToken, Pointer sandboxSid) {
        grantSidOnKernelObject(restrictedToken, sandboxSid);

        Win32SandboxApi.ExplicitAccess entry = new Win32SandboxApi.ExplicitAccess();
        entry.grfAccessPermissions = Win32SandboxApi.GENERIC_ALL;
        entry.grfAccessMode = Win32SandboxApi.SET_ACCESS;
        entry.grfInheritance = Win32SandboxApi.NO_INHERITANCE;
        entry.Trustee.pMultipleTrustee = null;
        entry.Trustee.MultipleTrusteeOperation = Win32SandboxApi.NO_MULTIPLE_TRUSTEE;
        entry.Trustee.TrusteeForm = Win32SandboxApi.TRUSTEE_IS_SID;
        entry.Trustee.TrusteeType = Win32SandboxApi.TRUSTEE_IS_UNKNOWN;
        entry.Trustee.ptstrName = sandboxSid;
        Win32SandboxApi.ExplicitAccess[] entries = new Win32SandboxApi.ExplicitAccess[]{entry};

        IntByReference needed = new IntByReference(0);
        Win32SandboxApi.Advapi32Ext.INSTANCE.GetTokenInformation(
                restrictedToken, Win32SandboxApi.TOKEN_DEFAULT_DACL_CLASS, null, 0, needed);
        if (needed.getValue() > 0) {
            Memory daclBuf = new Memory(needed.getValue());
            if (Win32SandboxApi.Advapi32Ext.INSTANCE.GetTokenInformation(
                    restrictedToken, Win32SandboxApi.TOKEN_DEFAULT_DACL_CLASS, daclBuf, (int) daclBuf.size(), needed)) {
                Pointer existingDefaultDacl = daclBuf.getPointer(0);
                PointerByReference newDefaultAclRef = new PointerByReference();
                if (Win32SandboxApi.Advapi32Ext.INSTANCE.SetEntriesInAclW(1, entries, existingDefaultDacl, newDefaultAclRef) == 0
                        && newDefaultAclRef.getValue() != null) {
                    Pointer newDefaultAcl = newDefaultAclRef.getValue();
                    try {
                        Win32SandboxApi.TokenDefaultDacl defaultDaclStruct = new Win32SandboxApi.TokenDefaultDacl();
                        defaultDaclStruct.DefaultDacl = newDefaultAcl;
                        defaultDaclStruct.write();
                        Win32SandboxApi.Advapi32Ext.INSTANCE.SetTokenInformation(
                                restrictedToken,
                                Win32SandboxApi.TOKEN_DEFAULT_DACL_CLASS,
                                defaultDaclStruct.getPointer(),
                                defaultDaclStruct.size()
                        );
                    } finally {
                        Win32SandboxApi.Kernel32Ext.INSTANCE.LocalFree(newDefaultAcl);
                    }
                }
            }
        }
    }

    /**
     * Resolves the directory that holds the sandbox profile for one access mode.
     *
     * @param profileKey profile name from {@link WindowsSandboxAccount#profileFor(SandboxMode)}
     * @return the profile directory under the host's local application data
     */
    static Path sandboxProfileDir(String profileKey) {
        String localAppData = System.getenv("LOCALAPPDATA");
        Path base = (localAppData != null && !localAppData.isBlank())
                ? Path.of(localAppData)
                : Path.of(System.getProperty("user.home"), "AppData", "Local");
        return base.resolve("LingXi").resolve("sandbox-profiles").resolve(profileKey);
    }

    /**
     * Creates the profile directories the sandboxed child needs and restricts them to the profile
     * SID, so a later downgrade to read-only applies to the existing files as well.
     *
     * @param profileKey profile name from {@link WindowsSandboxAccount#profileFor(SandboxMode)}
     * @param mode       access mode the profile is being prepared for
     * @throws IOException when a profile directory cannot be created or copied
     */
    private static void ensureSandboxProfileDir(String profileKey, SandboxMode mode) throws IOException {
        Path profileDir = sandboxProfileDir(profileKey);
        Files.createDirectories(profileDir.resolve("AppData").resolve("Roaming"));
        Files.createDirectories(profileDir.resolve("AppData").resolve("Local").resolve("Temp"));
        Path hostGitConfig = Path.of(System.getProperty("user.home"), ".gitconfig");
        Path sandboxGitConfig = profileDir.resolve(".gitconfig");
        if (Files.isRegularFile(hostGitConfig) && !Files.exists(sandboxGitConfig)) {
            Files.copy(hostGitConfig, sandboxGitConfig, StandardCopyOption.REPLACE_EXISTING);
        }
        WindowsWorkspaceAcl.ensureProfilePermission(profileDir, mode);
    }

    /**
     * Builds the UTF-16 environment block handed to {@code CreateProcessAsUserW}.
     *
     * <p>The host environment is the base, and the variables that point at a user profile are
     * redirected into the sandbox profile, so tools writing caches, temp files or user config cannot
     * reach the real profile. Caller-supplied variables are applied last and win.</p>
     *
     * @param workspaceRoot    absolute workspace root exposed to the child as {@code HARNESS_WORKSPACE}
     * @param workingDirectory working directory exposed as {@code WORKDIR}
     * @param profileKey       sandbox profile that becomes {@code HOME} and {@code USERPROFILE}
     * @param extraEnv         caller-supplied variables applied over everything else
     * @return a native memory block with the double-null-terminated environment block
     */
    private static Memory buildEnvironmentBlock(
            Path workspaceRoot,
            Path workingDirectory,
            String profileKey,
            Map<String, String> extraEnv
    ) {
        // Win32 CREATE_UNICODE_ENVIRONMENT requires case-insensitive alphabetical key ordering
        // and no duplicate case-insensitive variable names (e.g. "Path" vs "PATH").
        Map<String, String> merged = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (Map.Entry<String, String> entry : System.getenv().entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (key != null && !key.isEmpty() && key.charAt(0) != '=' && value != null) {
                merged.put(key, value);
            }
        }
        String root = workspaceRoot.toString();
        Path profilePath = sandboxProfileDir(profileKey).toAbsolutePath().normalize();
        String profile = profilePath.toString();
        Path profileRoot = profilePath.getRoot();
        String homeDrive = profileRoot != null
                ? profileRoot.toString().replace("\\", "")
                : Objects.requireNonNullElse(System.getenv("SystemDrive"), "C:");
        String homePath = profileRoot != null
                ? "\\" + profileRoot.relativize(profilePath)
                : "\\Users\\" + profileKey;
        merged.put("HARNESS_WORKSPACE", root);
        merged.put("WORKDIR", workingDirectory.toString());
        merged.put("HOME", profile);
        merged.put("USERPROFILE", profile);
        merged.put("HOMEDRIVE", homeDrive);
        merged.put("HOMEPATH", homePath);
        merged.put("APPDATA", profile + "\\AppData\\Roaming");
        merged.put("LOCALAPPDATA", profile + "\\AppData\\Local");
        merged.put("TEMP", profile + "\\AppData\\Local\\Temp");
        merged.put("TMP", profile + "\\AppData\\Local\\Temp");
        if (extraEnv != null) {
            for (Map.Entry<String, String> entry : extraEnv.entrySet()) {
                if (entry.getKey() != null && !entry.getKey().isEmpty() && entry.getValue() != null) {
                    merged.put(entry.getKey(), entry.getValue());
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : merged.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) {
                continue;
            }
            sb.append(entry.getKey()).append('=').append(entry.getValue()).append('\0');
        }
        sb.append('\0');
        char[] chars = sb.toString().toCharArray();
        Memory memory = new Memory((long) chars.length * 2L);
        memory.write(0, chars, 0, chars.length);
        return memory;
    }

    /**
     * Renders argv as one Windows command line.
     *
     * <p>Quoting follows the C runtime rules the JDK also applies, except for the last argument of a
     * {@code cmd.exe} invocation: {@code cmd /c "..."} expects the outer-quoted script verbatim and
     * must not receive C-runtime escapes.</p>
     *
     * @param command executable and its arguments
     * @return the command line handed to {@code CreateProcessAsUserW}
     */
    static String buildCommandLine(List<String> command) {
        boolean isCmd = !command.isEmpty() && isCmdExecutable(command.get(0));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < command.size(); i++) {
            if (i > 0) {
                sb.append(' ');
            }
            String arg = command.get(i);
            // Match JDK ProcessImpl: cmd.exe /c "..." expects the outer-quoted script verbatim without C-runtime \" escaping.
            if (isCmd && i == command.size() - 1 && arg.length() >= 2 && arg.startsWith("\"") && arg.endsWith("\"")) {
                sb.append(arg);
            } else {
                sb.append(quoteWindowsArg(arg));
            }
        }
        return sb.toString();
    }

    /**
     * @param executable first argv element
     * @return whether it names {@code cmd.exe}
     */
    private static boolean isCmdExecutable(String executable) {
        String name = Path.of(executable).getFileName().toString();
        return "cmd.exe".equalsIgnoreCase(name) || "cmd".equalsIgnoreCase(name);
    }

    /**
     * Quotes one argument the way the C runtime parses it back.
     *
     * @param arg argument to quote
     * @return the argument verbatim when it needs no quoting, its quoted form otherwise
     */
    private static String quoteWindowsArg(String arg) {
        if (!arg.isEmpty() && arg.indexOf(' ') < 0 && arg.indexOf('\t') < 0 && arg.indexOf('"') < 0) {
            return arg;
        }
        StringBuilder sb = new StringBuilder("\"");
        int backslashes = 0;
        for (int i = 0; i < arg.length(); i++) {
            char c = arg.charAt(i);
            if (c == '\\') {
                backslashes++;
            } else if (c == '"') {
                sb.repeat("\\", backslashes * 2 + 1).append('"');
                backslashes = 0;
            } else {
                sb.repeat("\\", backslashes).append(c);
                backslashes = 0;
            }
        }
        sb.repeat("\\", backslashes * 2).append('"');
        return sb.toString();
    }

    /**
     * @param api Win32 call that just failed
     * @return an exception carrying the last Win32 error code
     */
    private static IllegalStateException lastError(String api) {
        int err = Win32SandboxApi.Kernel32Ext.INSTANCE.GetLastError();
        return new IllegalStateException(api + " failed: win32=" + err);
    }

    /**
     * @param handle native handle to close, may be {@code null} or an invalid value
     */
    private static void closeQuietly(WinNT.HANDLE handle) {
        if (handle != null && !WinBase.INVALID_HANDLE_VALUE.equals(handle)) {
            Win32SandboxApi.Kernel32Ext.INSTANCE.CloseHandle(handle);
        }
    }
}
