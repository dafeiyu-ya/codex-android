package ai.codexia.ui.net;

import android.content.Context;
import ai.codexia.ui.model.SettingsProviderModels;
import ai.codexia.ui.model.SettingsProviderModels.ProvidersData;

/** Read-only bridge to the workspace account badge. Never accepts keys or login responses. */
public final class SettingsProviderClient {
    private SettingsProviderClient() {}
    public record ProvidersResult(boolean ok, ProvidersData data, String error) {}
    public static ProvidersResult fetchProviders(Context ctx) {
        DevBridgeClient.FetchResult res = DevBridgeClient.getJsonWithAutoRefresh(ctx, "/api/providers", 12000);
        if (!res.ok()) return new ProvidersResult(false,ProvidersData.EMPTY,res.error());
        try { return new ProvidersResult(true,SettingsProviderModels.parseProviders(res.body()),""); }
        catch (RuntimeException ex) { return new ProvidersResult(false,ProvidersData.EMPTY,"账号状态解析失败"); }
    }
}
