package ai.codexia.ui.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Drawer data only. Authentication and model discovery are owned by the official Codex process. */
public final class SettingsProviderModels {
    private SettingsProviderModels() {}
    public record ProviderEntry(String id, String label, String labelEn) {
        public String localizedLabel(boolean en) { return en && !labelEn.isEmpty() ? labelEn : label; }
    }
    public record ProvidersData(String activeId, List<ProviderEntry> providers) {
        public static final ProvidersData EMPTY = new ProvidersData("", List.of());
        public ProviderEntry find(String id) {
            for (ProviderEntry item : providers) if (item.id().equals(id)) return item;
            return null;
        }
    }
    public static ProvidersData parseProviders(String json) {
        Map<String,Object> root=MiniJson.asObj(MiniJson.parse(json));
        List<ProviderEntry> entries=new ArrayList<>();
        for (Object raw: MiniJson.asArr(root.get("providers"))) {
            Map<String,Object> item=MiniJson.asObj(raw);
            if ("codex".equals(MiniJson.str(item,"id",""))) {
                entries.add(new ProviderEntry("codex",MiniJson.str(item,"label","Codex"),MiniJson.str(item,"labelEn","")));
            }
        }
        return new ProvidersData("codex",List.copyOf(entries));
    }
}
