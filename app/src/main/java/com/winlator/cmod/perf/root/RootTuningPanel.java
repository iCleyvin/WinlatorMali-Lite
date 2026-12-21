package com.winlator.cmod.perf.root;

import android.app.Activity;
import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Spinner;
import android.widget.TextView;

import com.winlator.cmod.R;
import com.winlator.cmod.container.Container;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The "Root only" section of a container's Advanced tab. Hidden on phones without su; the GPU and uclamp
 * rows only appear when the phone has them, and every speed offered is one the phone reports.
 */
public final class RootTuningPanel {
    private static final int[] UCLAMP_STEPS = {0, 10, 20, 30, 40, 50};

    private final List<RootTuning.CpuPolicy> policies = new ArrayList<>();
    private final List<Spinner> cpuSpinners = new ArrayList<>();
    private Spinner gpuSpinner, uclampSpinner;
    private int[] gpuFreqs = new int[0];
    private boolean gpuShown, uclampShown;
    private String savedGpu = "", savedUclamp = "";

    public void bind(View view, Container container) {
        if (!RootShell.hasSu()) return;
        Context context = view.getContext();
        view.findViewById(R.id.LLRootSection).setVisibility(View.VISIBLE);
        if (container != null) {
            savedGpu = container.getExtra(RootTuning.EXTRA_GPU_FLOOR);
            savedUclamp = container.getExtra(RootTuning.EXTRA_UCLAMP_MIN);
        }
        buildCpuRows(context, view.findViewById(R.id.LLRootCpuCaps), container);
        gpuSpinner = view.findViewById(R.id.SRootGpuFloor);
        uclampSpinner = view.findViewById(R.id.SRootUclamp);
        TextView note = view.findViewById(R.id.TVRootNote);
        if (policies.isEmpty()) {
            note.setText(context.getString(R.string.root_tuning_note) + "\n\n" + context.getString(R.string.root_no_cpu_speeds));
        }
        Activity activity = context instanceof Activity ? (Activity) context : null;
        // The fragment always lives in an Activity; without one there is no screen to show the GPU rows on.
        if (activity == null) return;
        new Thread(() -> {
            RootTuning.Extras extras = RootTuning.discoverExtras();
            activity.runOnUiThread(() -> showExtras(view, extras, note));
        }, "RootTuningPanel").start();
    }

    public void save(Container container) {
        if (container == null || !RootShell.hasSu()) return;
        Map<String, Integer> caps = new LinkedHashMap<>();
        for (int i = 0; i < policies.size(); i++) {
            int pos = cpuSpinners.get(i).getSelectedItemPosition();
            if (pos > 0) caps.put(policies.get(i).name, policies.get(i).freqs[pos - 1]);
        }
        container.putExtra(RootTuning.EXTRA_CPU_CAPS, RootTuning.formatCpuCaps(caps));
        // Rows that never appeared (root refused this time) keep what was saved before.
        if (gpuShown) {
            int pos = gpuSpinner.getSelectedItemPosition();
            container.putExtra(RootTuning.EXTRA_GPU_FLOOR, pos > 0 ? String.valueOf(gpuFreqs[pos - 1]) : "");
        }
        if (uclampShown) {
            int pos = uclampSpinner.getSelectedItemPosition();
            container.putExtra(RootTuning.EXTRA_UCLAMP_MIN, pos > 0 ? String.valueOf(UCLAMP_STEPS[pos - 1]) : "");
        }
    }

    private void buildCpuRows(Context context, ViewGroup parent, Container container) {
        Map<String, Integer> saved = RootTuning.parseCpuCaps(container != null ? container.getExtra(RootTuning.EXTRA_CPU_CAPS) : "");
        for (RootTuning.CpuPolicy policy : RootTuning.cpuPolicies()) {
            View row = LayoutInflater.from(context).inflate(R.layout.root_cpu_cap_row, parent, false);
            TextView label = row.findViewById(R.id.TVRootCpuCap);
            label.setText(context.getString(R.string.root_cpu_cap, policy.cpus.replace(' ', ','), RootTuning.formatKhz(policy.freqs[0])));

            List<String> items = new ArrayList<>();
            items.add(context.getString(R.string.root_no_limit));
            int selected = 0;
            Integer want = saved.get(policy.name);
            for (int i = 0; i < policy.freqs.length; i++) {
                items.add(RootTuning.formatKhz(policy.freqs[i]));
                if (want != null && policy.freqs[i] == want) selected = i + 1;
            }
            Spinner spinner = row.findViewById(R.id.SRootCpuCap);
            spinner.setAdapter(new ArrayAdapter<>(context, android.R.layout.simple_spinner_dropdown_item, items));
            spinner.setSelection(selected);
            parent.addView(row);

            policies.add(policy);
            cpuSpinners.add(spinner);
        }
    }

    private void showExtras(View view, RootTuning.Extras extras, TextView note) {
        Context context = view.getContext();
        if (extras.error != null) {
            note.setText(context.getString(R.string.root_tuning_note) + "\n\n" + context.getString(R.string.root_refused, extras.error));
            return;
        }
        if (extras.gpuKind != null) {
            gpuFreqs = extras.gpuFreqs;
            List<String> items = new ArrayList<>();
            items.add(context.getString(R.string.root_no_floor));
            int want = parse(savedGpu), selected = 0;
            for (int i = 0; i < gpuFreqs.length; i++) {
                items.add(RootTuning.formatKhz(gpuFreqs[i]));
                if (gpuFreqs[i] == want) selected = i + 1;
            }
            gpuSpinner.setAdapter(new ArrayAdapter<>(context, android.R.layout.simple_spinner_dropdown_item, items));
            gpuSpinner.setSelection(selected);
            view.findViewById(R.id.LLRootGpuFloor).setVisibility(View.VISIBLE);
            gpuShown = true;
        }
        if (extras.uclamp) {
            List<String> items = new ArrayList<>();
            items.add(context.getString(R.string.root_leave_as_is));
            int want = parse(savedUclamp), selected = 0;
            for (int i = 0; i < UCLAMP_STEPS.length; i++) {
                items.add(UCLAMP_STEPS[i] + " %");
                if (UCLAMP_STEPS[i] == want) selected = i + 1;
            }
            uclampSpinner.setAdapter(new ArrayAdapter<>(context, android.R.layout.simple_spinner_dropdown_item, items));
            uclampSpinner.setSelection(selected);
            view.findViewById(R.id.LLRootUclamp).setVisibility(View.VISIBLE);
            uclampShown = true;
        }
    }

    private static int parse(String value) {
        try { return value == null || value.isEmpty() ? -1 : Integer.parseInt(value); } catch (NumberFormatException e) { return -1; }
    }
}
