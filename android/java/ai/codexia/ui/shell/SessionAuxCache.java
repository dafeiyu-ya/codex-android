package ai.codexia.ui.shell;

import ai.codexia.ui.model.DrawerLogic;
import ai.codexia.ui.model.DrawerModels;
import ai.codexia.ui.model.UiBlock;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 会话级附属缓存（子代理联络簿与书签索引，支持 live 消息认领绑定与同正文不串号取消）。
 */
public final class SessionAuxCache {
    private final List<DrawerModels.AgentRecord> allAgents = new ArrayList<>();
    public void clear(){allAgents.clear();}
    public void replaceAgents(List<DrawerModels.AgentRecord> list) {
        allAgents.clear();
        if (list != null) allAgents.addAll(list);
    }

    public List<DrawerModels.AgentRecord> agentsForToolIds(List<String> toolIds) {
        if (toolIds == null || toolIds.isEmpty() || allAgents.isEmpty()) return List.of();
        Set<String> tset = new HashSet<>(toolIds);
        List<DrawerModels.AgentRecord> out = new ArrayList<>();
        Set<String> rootIds = new HashSet<>();
        for (DrawerModels.AgentRecord a : allAgents) {
            if (tset.contains(a.tool())) { out.add(a); rootIds.add(a.id()); }
        }
        if (out.isEmpty()) return List.of();
        for (DrawerModels.AgentRecord a : allAgents) {
            if (!a.parent().isEmpty() && rootIds.contains(a.parent()) && !out.contains(a)) out.add(a);
        }
        return out;
    }

}
