package ru.electroshop.monitoring.auth.service;

/** Audit action and object type codes written by auth-service. */
public final class AuditActions {
    public static final String LOGIN = "LOGIN";
    public static final String LOGIN_FAILED = "LOGIN_FAILED";
    public static final String USER_CREATE = "USER_CREATE";
    public static final String USER_UPDATE = "USER_UPDATE";
    public static final String PASSWORD_CHANGE = "PASSWORD_CHANGE";
    public static final String ROLE_CREATE = "ROLE_CREATE";
    public static final String ROLE_UPDATE = "ROLE_UPDATE";
    public static final String BACKUP = "BACKUP";
    public static final String BACKUP_DOWNLOAD = "BACKUP_DOWNLOAD";
    public static final String SQL_QUERY = "SQL_QUERY";
    public static final String SQL_QUERY_FAILED = "SQL_QUERY_FAILED";
    public static final String OBJ_DATABASE = "DATABASE";

    public static final String OBJ_USER = "USER";
    public static final String OBJ_ROLE = "ROLE";
    public static final String OBJ_BACKUP = "BACKUP";

    private AuditActions() {
    }
}
