package com.faultlens.api.security;

/**
 * Role names and the {@code @PreAuthorize} expressions used on controllers.
 *
 * <ul>
 *   <li>{@code VIEWER}: reads everything; manages only its own profile, password and
 *       notification settings.</li>
 *   <li>{@code EDITOR}: also edits sources and alarm rules, acknowledges/resolves alarms, records
 *       deployments, triggers analyses.</li>
 *   <li>{@code ADMIN}: on a project, also deletes (sources, alarms, logs, analysis history) and
 *       manages API keys; on the platform, changes system settings and manages users.</li>
 * </ul>
 *
 * <p>Which role a request has depends on its path (P11 / 6), so {@code ADMIN} has two meanings:
 * <ul>
 *   <li>on project paths it is the role of the <b>membership</b>: every owner and admin of the
 *       workspace is ADMIN there, and {@link TenantFilter} drops the role of the token;</li>
 *   <li>on the paths listed in {@link ProjectPaths} it is the <b>global</b> role of the user, taken
 *       from the token: the administrators of the platform.</li>
 * </ul>
 * An operation on the platform must therefore live under a path listed in {@link ProjectPaths} and
 * require {@link #PLATFORM_ADMIN_ONLY}. {@link #ADMIN_ONLY} alone does not protect it: on any other
 * path it lets every workspace owner in.
 *
 * <p>{@code PLATFORM_ADMIN} is an authority of its own, given by {@link JwtAuthFilter} to accounts whose
 * global role is {@code ADMIN} (the bootstrap and every account an admin made one). The membership of a
 * project never carries it, so it cannot be mistaken for the project's ADMIN.
 */
public final class Roles {
    public static final String ADMIN = "ADMIN";
    public static final String EDITOR = "EDITOR";
    public static final String VIEWER = "VIEWER";
    /** Administrates the installation: accounts and system settings. Not a role in any workspace. */
    public static final String PLATFORM_ADMIN = "PLATFORM_ADMIN";

    public static final String CAN_EDIT = "hasAnyRole('ADMIN', 'EDITOR')";
    /** Admin of the project or of the platform, depending on the path (see above). */
    public static final String ADMIN_ONLY = "hasRole('ADMIN')";
    /** Administrator of the platform, whatever the caller's role in a workspace. */
    public static final String PLATFORM_ADMIN_ONLY = "hasRole('" + PLATFORM_ADMIN + "')";
    /** Editors, or an API key with the {@code deployments:write} scope (CI). */
    public static final String CAN_RECORD_DEPLOYMENT = CAN_EDIT + " or hasAuthority('SCOPE_deployments:write')";

    private Roles() {
    }

    public static boolean isValid(String role) {
        return ADMIN.equals(role) || EDITOR.equals(role) || VIEWER.equals(role);
    }
}
