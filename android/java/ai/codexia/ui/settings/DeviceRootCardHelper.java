package ai.codexia.ui.settings;

import android.content.Context;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.AsyncListDiffer;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;

import ai.codexia.ui.model.SettingsDeviceModels.PrivAuditEntry;
import ai.codexia.ui.model.SettingsDeviceModels.PrivStatus;
import ai.codexia.ui.net.SettingsCoreClient.PrivActionResult;
import ai.codexia.ui.theme.NativeTheme;
import ai.codexia.ui.widgets.FormControlsKit;
import ai.codexia.ui.widgets.PageShellKit;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/** 设备卡片内的 KernelSU Root 直连开关与 Root/Shell（uid 0 / uid 2000）身份切换控件组。 */
final class DeviceRootCardHelper {
    interface Host {
        boolean postRootSet(Map<String, Object> body, Consumer<PrivActionResult> onDone);
        void onRootStatusUpdated(PrivActionResult res);
        void onRootError(String msg);
    }

    private final Host host;
    private final FormControlsKit.ToggleSwitch rootSwitch;
    private final FormControlsKit.SettingRow rootRow;
    private final View rootDivider;
    private final FormControlsKit.SegmentedBar rootIdSeg;
    private final FormControlsKit.SettingRow rootIdRow;
    private final View rootIdDivider;

    private PrivStatus curStatus;
    private boolean busy;

    DeviceRootCardHelper(Context ctx, NativeTheme theme, LinearLayout container, Host host) {
        this.host = host;
        int mp = ViewGroup.LayoutParams.MATCH_PARENT, wc = ViewGroup.LayoutParams.WRAP_CONTENT;

        rootSwitch = new FormControlsKit.ToggleSwitch(ctx, theme);
        rootSwitch.setOnCheckedChange(this::onToggle);
        rootRow = new FormControlsKit.SettingRow(ctx, theme, "", "", rootSwitch).asPreference();
        rootRow.setClampDescription(true);
        rootDivider = DeviceShizukuCard.makeDivider(ctx, theme);
        container.addView(rootRow, new LinearLayout.LayoutParams(mp, wc));
        container.addView(rootDivider, new LinearLayout.LayoutParams(mp, theme.borderPx(1f)));

        rootIdSeg = new FormControlsKit.SegmentedBar(ctx, theme);
        rootIdSeg.setOnSelect(this::onIdentitySelected);
        rootIdRow = new FormControlsKit.SettingRow(ctx, theme, "", "", rootIdSeg).asPreference();
        rootIdRow.setClampDescription(true);
        rootIdDivider = DeviceShizukuCard.makeDivider(ctx, theme);
        rootIdRow.setVisibility(View.GONE);
        rootIdDivider.setVisibility(View.GONE);
        container.addView(rootIdRow, new LinearLayout.LayoutParams(mp, wc));
        container.addView(rootIdDivider, new LinearLayout.LayoutParams(mp, theme.borderPx(1f)));
    }

    void refreshTexts() {
        rootRow.setTitle("KernelSU Root 直连");
        rootRow.setDescription("启用后直接通过 KernelSU（及分支）su 提权，无需安装或激活 Shizuku，重启自动生效；关闭可随时切回 Shizuku。");
        rootIdRow.setTitle("Root 执行身份");
        rootIdRow.setDescription("日常调试可切到 Shell（uid 2000）降低风险，需要完整系统权限时再切回 Root（uid 0）。");
        rootIdSeg.setOptions(new String[] { "root", "shell" }, new String[] { "Root（uid 0）", "Shell（uid 2000）" });
        rootIdSeg.setSelected(curStatus != null ? curStatus.rootIdentity() : "root");
    }

    void applyTheme(NativeTheme theme) {
        rootRow.applyTheme(theme);
        rootSwitch.applyTheme(theme);
        rootIdRow.applyTheme(theme);
        rootIdSeg.applyTheme(theme);
        for (View d : new View[] { rootDivider, rootIdDivider }) {
            d.setBackgroundColor(theme.divider);
            ViewGroup.LayoutParams p = d.getLayoutParams();
            if (p != null) p.height = theme.borderPx(1f);
        }
    }

    void bindStatus(PrivStatus st) {
        curStatus = st;
        boolean on = st != null && st.rootEnabled();
        rootSwitch.setChecked(on, false);
        rootSwitch.setEnabled(!busy);
        rootIdRow.setVisibility(on ? View.VISIBLE : View.GONE);
        rootIdDivider.setVisibility(on ? View.VISIBLE : View.GONE);
        rootIdSeg.setSelected(st != null ? st.rootIdentity() : "root");
        DeviceShizukuCard.setSegEnabled(rootIdSeg, on && !busy);
    }

    private void onToggle(boolean checked) {
        if (busy) return;
        busy = true;
        rootSwitch.setEnabled(false);
        DeviceShizukuCard.setSegEnabled(rootIdSeg, false);
        if (!host.postRootSet(Map.of("enable", checked), r -> {
            busy = false;
            rootSwitch.setEnabled(true);
            if (!r.ok()) {
                rootSwitch.setChecked(!checked, false);
                host.onRootError(r.message());
            }
            host.onRootStatusUpdated(r);
        })) {
            busy = false;
            rootSwitch.setEnabled(true);
        }
    }

    private void onIdentitySelected(String id) {
        if (busy || curStatus == null || !curStatus.rootEnabled()) {
            rootIdSeg.setSelected(curStatus != null ? curStatus.rootIdentity() : "root");
            return;
        }
        String want = "shell".equals(id) ? "shell" : "root";
        if (want.equals(curStatus.rootIdentity())) return;
        busy = true;
        rootSwitch.setEnabled(false);
        DeviceShizukuCard.setSegEnabled(rootIdSeg, false);
        if (!host.postRootSet(Map.of("identity", want), r -> {
            busy = false;
            rootSwitch.setEnabled(true);
            if (!r.ok()) host.onRootError(r.message());
            host.onRootStatusUpdated(r);
        })) {
            busy = false;
            rootSwitch.setEnabled(true);
        }
    }

    static final class AuditAdapter extends RecyclerView.Adapter<AuditVH> {
        private static final DiffUtil.ItemCallback<PrivAuditEntry> DIFF = new DiffUtil.ItemCallback<>() {
            @Override public boolean areItemsTheSame(@NonNull PrivAuditEntry a, @NonNull PrivAuditEntry b) {
                return a.timeMs() == b.timeMs() && a.by().equals(b.by()) && a.cmd().equals(b.cmd());
            }
            @Override public boolean areContentsTheSame(@NonNull PrivAuditEntry a, @NonNull PrivAuditEntry b) {
                return a.equals(b);
            }
        };
        private final AsyncListDiffer<PrivAuditEntry> differ = new AsyncListDiffer<>(this, DIFF);
        private NativeTheme theme;
        private SimpleDateFormat fmt;
        private Locale fmtLoc;

        AuditAdapter(NativeTheme t) { this.theme = t; }
        void submitList(List<PrivAuditEntry> items) { differ.submitList(items == null || items.isEmpty() ? null : items); }
        void refreshStyle(NativeTheme t) {
            if (t != null) theme = t;
            fmt = null;
            int n = getItemCount();
            if (n > 0) notifyItemRangeChanged(0, n);
        }
        @Override public int getItemCount() { return differ.getCurrentList().size(); }
        @NonNull @Override public AuditVH onCreateViewHolder(@NonNull ViewGroup parent, int vt) { return new AuditVH(parent.getContext(), theme); }
        @Override public void onBindViewHolder(@NonNull AuditVH h, int pos) {
            Locale loc = DeviceShizukuCard.appLocale();
            if (fmt == null || !loc.equals(fmtLoc)) { fmtLoc = loc; fmt = new SimpleDateFormat("MM-dd HH:mm:ss", loc); }
            h.bind(differ.getCurrentList().get(pos), pos, theme, fmt, loc);
        }
    }

    static final class AuditVH extends RecyclerView.ViewHolder {
        private final View divider;
        private final TextView metaTv, cmdTv;
        private final PageShellKit.StatusPill rcPill;

        AuditVH(Context ctx, NativeTheme t) {
            super(DeviceShizukuCard.vBox(ctx));
            int mp = ViewGroup.LayoutParams.MATCH_PARENT, wc = ViewGroup.LayoutParams.WRAP_CONTENT;
            LinearLayout root = (LinearLayout) itemView;
            root.setLayoutParams(new RecyclerView.LayoutParams(mp, wc));
            divider = DeviceShizukuCard.makeDivider(ctx, t);
            root.addView(divider, DeviceShizukuCard.lp(mp, t.borderPx(1f), 0, t.dp(6), 0, t.dp(6)));
            LinearLayout meta = DeviceShizukuCard.hRow(ctx);
            metaTv = DeviceShizukuCard.makeTv(ctx, t, 11.5f, false, t.fgMuted);
            rcPill = new PageShellKit.StatusPill(ctx, t, "ok", "", false);
            meta.addView(metaTv, new LinearLayout.LayoutParams(0, wc, 1f));
            meta.addView(rcPill, DeviceShizukuCard.lp(wc, wc, t.dp(6), 0, 0, 0));
            cmdTv = DeviceShizukuCard.makeTv(ctx, t, 12f, false, t.fg);
            cmdTv.setTypeface(t.monoTypeface);
            root.addView(meta, new LinearLayout.LayoutParams(mp, wc));
            root.addView(cmdTv, DeviceShizukuCard.lp(mp, wc, 0, t.dp(2), 0, 0));
        }

        void bind(PrivAuditEntry e, int pos, NativeTheme t, SimpleDateFormat fmt, Locale loc) {
            divider.setVisibility(pos > 0 ? View.VISIBLE : View.GONE);
            divider.setBackgroundColor(t.divider);
            ViewGroup.LayoutParams dp = divider.getLayoutParams();
            if (dp != null) dp.height = t.borderPx(1f);
            DeviceShizukuCard.styleTv(metaTv, t, 11.5f, false, t.fgMuted);
            String dur = e.durationMs() >= 1000L ? String.format(loc, " · %.1fs", e.durationMs() / 1000.0) : "";
            metaTv.setText((e.timeMs() > 0L ? fmt.format(new Date(e.timeMs())) : "--") + " · " + NativeTheme.t(e.callerLabelZh()) + dur);
            rcPill.applyTheme(t);
            rcPill.setStatus(e.rc() == 0 ? "ok" : "err", "rc=" + e.rc());
            cmdTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.uiSp(12f));
            cmdTv.setTypeface(t.monoTypeface);
            cmdTv.setTextColor(e.rc() == 0 ? t.fg : t.errColor);
            cmdTv.setText(e.cmd());
        }
    }
}
