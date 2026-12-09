package com.reveila.server.api;

/**
 * Framework-agnostic DTO for unified {@code POST /api/components/{componentName}/invoke} calls.
 */
public class InvocationPayload {

    private String version;
    private String methodName;
    private Object[] args;

    public InvocationPayload() {
    }

    public InvocationPayload(String version, String methodName, Object[] args) {
        this.version = version;
        this.methodName = methodName;
        this.args = args;
    }

    public String getVersion() { return version; }
    public void setVersion(String version) { this.version = version; }
    public String getMethodName() { return methodName; }
    public void setMethodName(String methodName) { this.methodName = methodName; }
    public Object[] getArgs() { return args; }
    public void setArgs(Object[] args) { this.args = args; }
}
