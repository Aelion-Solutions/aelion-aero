package com.aelion.aero.common.api;

/**
 * HTTPS client for Aelion Cloud panel (Aero-facing REST).
 */
public interface PanelClient {

    PanelHealthResponse ping() throws PanelNotConfiguredException, PanelApiException;

    ServerInfoResponse getServerInfo() throws PanelNotConfiguredException, PanelApiException;

    java.util.List<ServerInfoResponse> listServers() throws PanelNotConfiguredException, PanelApiException;

    java.util.List<GroupInfoResponse> listGroups() throws PanelNotConfiguredException, PanelApiException;

    /**
     * Conditional {@code GET /servers} with optional {@code If-None-Match} header.
     * Implementations returning HTTP 304 return {@link ConditionalListResult#notModified(String)}
     * without parsing JSON.
     */
    default ConditionalListResult<ServerInfoResponse> listServersConditional(String ifNoneMatch)
            throws PanelNotConfiguredException, PanelApiException {
        return ConditionalListResult.modified(listServers(), null);
    }

    /**
     * Conditional {@code GET /groups} with optional {@code If-None-Match} header.
     * Implementations returning HTTP 304 return {@link ConditionalListResult#notModified(String)}
     * without parsing JSON.
     */
    default ConditionalListResult<GroupInfoResponse> listGroupsConditional(String ifNoneMatch)
            throws PanelNotConfiguredException, PanelApiException {
        return ConditionalListResult.modified(listGroups(), null);
    }

    CreateServerResponse createServer(CreateServerRequest request)
            throws PanelNotConfiguredException, PanelApiException;

    CreateGroupResponse createGroup(CreateGroupRequest request)
            throws PanelNotConfiguredException, PanelApiException;

    /**
     * Push live MOTD / player counts for the calling Aero server.
     */
    void postSelfStatus(SelfStatusRequest request) throws PanelNotConfiguredException, PanelApiException;
}
